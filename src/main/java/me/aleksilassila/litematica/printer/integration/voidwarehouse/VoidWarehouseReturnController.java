package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.integration.inventory.WorldIdentity;
import neko.voidwarehouse.restock.PrinterReturnResultPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 记录仓库实际发放的材料，用背包实存量约束可返还的件数。每次只允许一批在途。
 * 停用返还时继续核账，换世界前保存已结算的余额，重连后按背包实存量恢复。
 */
public final class VoidWarehouseReturnController implements RuntimeComponent {
    private static final int FREE_SLOTS_TRIGGER = 3;
    private static final int FREE_SLOTS_TARGET = 8;
    private static final long HOT_TICKS = 100L;
    private static final long REQUEST_COOLDOWN_TICKS = 20L;
    private static final long SNAPSHOT_INTERVAL_TICKS = 600L;
    private static final long ACK_TIMEOUT_TICKS = 60L;
    private static final long REJECT_BACKOFF_TICKS = 200L;
    private static final long STUCK_WARN_COOLDOWN_TICKS = 600L;

    private final Minecraft client;
    private final BooleanSupplier printing;
    private final BooleanSupplier inventoryBusy;
    private final Supplier<List<Item>> requestedItems;

    private final Map<Item, Integer> injected = new LinkedHashMap<>();
    private final Map<Item, Long> hotUntil = new LinkedHashMap<>();
    private final Map<Item, Long> lastTouched = new LinkedHashMap<>();
    private final Map<Item, Integer> lastHeld = new HashMap<>();
    private Boolean lastEnabled;
    private boolean restorePending = true;

    private long lastSnapshotTick = Long.MIN_VALUE;
    private Map<Item, Integer> lastSnapshotItems = Map.of();
    private String lastSnapshotWorld;
    private String lastSnapshotDimension;

    private int activeNonce;
    private long activeSince;
    private long lastRequestTick = Long.MIN_VALUE;
    private long rejectedUntilTick = Long.MIN_VALUE;
    private long stuckWarnedUntilTick = Long.MIN_VALUE;
    private Map<Item, Integer> inFlight;

    public VoidWarehouseReturnController(
            Minecraft client,
            BooleanSupplier printing,
            BooleanSupplier inventoryBusy,
            Supplier<List<Item>> requestedItems
    ) {
        this.client = client;
        this.printing = printing;
        this.inventoryBusy = inventoryBusy;
        this.requestedItems = requestedItems;
    }

    private static boolean isEnabled() {
        return Configs.Special.VOID_WAREHOUSE_RETURN.getBooleanValue();
    }

    public void recordTaken(Item item, int count) {
        if (item == null || count <= 0) {
            return;
        }
        this.injected.merge(item, count, Integer::sum);
    }

    public int pendingCount() {
        int total = 0;
        for (int count : this.injected.values()) {
            total += count;
        }
        return total;
    }

    public int pendingKinds() {
        return this.injected.size();
    }

    private static final Set<String> DROP_LEDGER_REASONS = Set.of("disconnect");

    static boolean dropsLedger(String reason) {
        return reason == null || DROP_LEDGER_REASONS.contains(reason);
    }

    @Override
    public void onEpochChanged(RuntimeEvent.EpochChanged event) {
        String reason = event.reason();
        if (dropsLedger(reason)) {
            long now = this.client.level == null ? this.lastSnapshotTick : this.client.level.getGameTime();
            pollAck(now);
            abandonInFlight();
            // 换世界前先保存。背包里的余料需要在重连后重新核对。
            saveSnapshot();
            clear();
            this.restorePending = true;
        } else {
            // 同一会话暂停时保留回执，避免把已退额度转给玩家库存。
            this.rejectedUntilTick = Long.MIN_VALUE;
        }
        this.lastEnabled = null;
    }

    private void saveSnapshot() {
        if (this.restorePending) {
            return;
        }
        Minecraft client = this.client;
        long gameTime = this.lastSnapshotTick;
        if (client.player != null && client.level != null) {
            this.lastSnapshotWorld = WorldIdentity.worldId(client);
            this.lastSnapshotDimension = WorldIdentity.dimensionId(client);
            gameTime = client.level.getGameTime();
        }
        if (this.lastSnapshotWorld == null) {
            return;
        }
        VoidWarehouseLedgerStore.save(
                this.lastSnapshotWorld,
                this.lastSnapshotDimension,
                gameTime,
                new LinkedHashMap<>(this.injected));
        this.lastSnapshotItems = Map.copyOf(this.injected);
        this.lastSnapshotTick = gameTime;
    }

    private void maybeSaveSnapshot(long now) {
        if (this.restorePending) {
            return;
        }
        if (this.injected.isEmpty() && !this.lastSnapshotItems.isEmpty()) {
            // 结算后立即废弃旧快照。
            saveSnapshot();
            return;
        }
        if (this.lastSnapshotTick != Long.MIN_VALUE && now - this.lastSnapshotTick < SNAPSHOT_INTERVAL_TICKS) {
            return;
        }
        if (this.injected.equals(this.lastSnapshotItems)) {
            this.lastSnapshotTick = now;
            return;
        }
        saveSnapshot();
    }

    private void restoreIfPending() {
        this.restorePending = false;
        if (!this.injected.isEmpty()) {
            return;
        }
        LocalPlayer player = this.client.player;
        if (player == null || this.client.level == null) {
            return;
        }
        VoidWarehouseLedgerStore.Snapshot snapshot = VoidWarehouseLedgerStore.load(
                WorldIdentity.worldId(this.client),
                WorldIdentity.dimensionId(this.client),
                this.client.level.getGameTime());
        if (snapshot == null) {
            return;
        }
        Inventory inventory = player.getInventory();
        int adoptedKinds = 0;
        int adoptedCount = 0;
        int dropped = 0;
        for (Map.Entry<String, Integer> entry : snapshot.items().entrySet()) {
            if (entry.getValue() < VoidWarehouseLedgerStore.MIN_ADOPT_COUNT) {
                dropped++;
                continue;
            }
            Item item = VoidWarehouseLedgerStore.itemOf(entry.getKey());
            if (item == null) {
                dropped++;
                continue;
            }
            if (countHeld(inventory, item) < entry.getValue()) {
            // 实存不足时不把玩家私有材料计入账本。
                dropped++;
                continue;
            }
            this.injected.merge(item, entry.getValue(), Integer::sum);
            adoptedKinds++;
            adoptedCount += entry.getValue();
        }
        if (PrinterDebug.ENABLED && adoptedKinds > 0) {
            PrinterDebug.log("[虚空仓库] 接着上次的账：认回 {} 种 / {} 件余料（丢弃 {} 条对不上的）",
                    adoptedKinds, adoptedCount, dropped);
        }
        if (dropped > 0) {
            // 阻止玩家后续补入同类物品时恢复旧额度。
            saveSnapshot();
        }
    }

    public void clear() {
        this.injected.clear();
        this.hotUntil.clear();
        this.lastTouched.clear();
        this.lastHeld.clear();
        cancelInFlight();
        this.lastRequestTick = Long.MIN_VALUE;
        this.rejectedUntilTick = Long.MIN_VALUE;
        this.stuckWarnedUntilTick = Long.MIN_VALUE;
        this.lastSnapshotWorld = null;
        this.lastSnapshotDimension = null;
        this.lastSnapshotTick = Long.MIN_VALUE;
        this.lastSnapshotItems = Map.of();
    }

    // 未确认的批次也可能已由服务端扣除，禁止再次使用这笔额度。
    private void abandonInFlight() {
        boolean hadBatch = this.inFlight != null;
        if (hadBatch) {
            int count = 0;
            for (int amount : this.inFlight.values()) {
                count += amount;
            }
            deduct(count);
        }
        cancelInFlight();
        if (hadBatch) {
            saveSnapshot();
        }
    }

    private void cancelInFlight() {
        this.activeNonce = 0;
        this.activeSince = 0L;
        this.inFlight = null;
        VoidWarehouseReturnNetwork.forget();
    }

    public void tick() {
        if (this.client.player == null || this.client.level == null) {
            // 退出世界可能早于断线。仅核销在途批次，保留其余材料。
            abandonInFlight();
            this.lastEnabled = null;
            return;
        }
        if (this.restorePending) {
            // 等玩家和世界就绪后才能按背包核对快照。
            restoreIfPending();
        }

        boolean enabled = isEnabled();
        if (!enabled) {
            if (!Boolean.FALSE.equals(this.lastEnabled)) {
                logSwitch(false);
            }
            this.lastEnabled = false;
            long now = this.client.level.getGameTime();
            // 停止新请求后仍须先结算回执，再核对库存。
            if (pollAck(now)) {
                return;
            }
            reconcile(now);
            maybeSaveSnapshot(now);
            return;
        }
        if (!Boolean.TRUE.equals(this.lastEnabled)) {
            logSwitch(true);
        }
        this.lastEnabled = true;

        if (!VoidWarehouseReturnNetwork.isSupported()) {
            // 旧服务端可能只允许取货。持续核账，避免升级后重复使用已消耗的额度。
            abandonInFlight();
            long now = this.client.level.getGameTime();
            reconcile(now);
            maybeSaveSnapshot(now);
            return;
        }

        long now = this.client.level.getGameTime();
        if (pollAck(now)) {
            return;
        }
        reconcile(now);
        maybeSaveSnapshot(now);
        LocalPlayer player = this.client.player;
        if (this.injected.isEmpty()) {
            warnIfLedgerLostAndFull(player, now);
            return;
        }
        if (!player.containerMenu.equals(player.inventoryMenu)) {
            // 用户打开容器期间不改动背包。
            return;
        }
        if (this.inventoryBusy.getAsBoolean()) {
            return;
        }

        List<Integer> slots;
        if (!this.printing.getAsBoolean()) {
            // 停工后也允许退回刚收到的材料。
            slots = chooseSlots(Integer.MAX_VALUE, false, Set.of());
        } else {
            Inventory inventory = player.getInventory();
            int free = WarehouseReturnSlots.countFreeSlots(inventory);
            int warehouseSlots = WarehouseReturnSlots.countWarehouseSlots(inventory, this.injected);
            if (!shouldReturnWhilePrinting(free, warehouseSlots)) {
                return;
            }
            int wanted = slotsWanted(free);
            slots = chooseSlots(wanted, true, hotItems(now));
            // 等待热集过期。退回正在请求的材料会造成反复取还，阻塞打印。
        }
        if (slots.isEmpty()) {
            return;
        }
        if (now < this.rejectedUntilTick) {
            return;
        }
        if (this.lastRequestTick != Long.MIN_VALUE && now - this.lastRequestTick < REQUEST_COOLDOWN_TICKS) {
            return;
        }

        Map<Item, Integer> batch = WarehouseReturnSlots.measure(this.client.player, slots);
        int nonce = VoidWarehouseReturnNetwork.requestReturn(slots);
        if (nonce == 0) {
            return;
        }
        this.activeNonce = nonce;
        this.activeSince = now;
        this.inFlight = batch;
        this.lastRequestTick = now;
    }

    private static void announce(List<VoidWarehouseReturnNetwork.Returned> returnedItems) {
        try {
            VoidWarehouseReturnNotice.announce(returnedItems);
        } catch (RuntimeException ignored) {
            // 提示失败不影响返还
        }
    }

    private void logSwitch(boolean enabled) {
        if (!PrinterDebug.ENABLED) return;
        PrinterDebug.log("[虚空仓库] 余料返还已{}（账上 {} 件 / {} 种，背包 {} 个空槽）",
                enabled ? "启用" : "关闭",
                pendingCount(),
                pendingKinds(),
                this.client.player == null ? -1 : WarehouseReturnSlots.countFreeSlots(this.client.player.getInventory()));
    }

    private void warnIfLedgerLostAndFull(LocalPlayer player, long now) {
        if (player == null || !this.printing.getAsBoolean()) {
            return;
        }
        int free = WarehouseReturnSlots.countFreeSlots(player.getInventory());
        if (free > FREE_SLOTS_TRIGGER) {
            return;
        }
        if (now < this.stuckWarnedUntilTick) {
            return;
        }
        this.stuckWarnedUntilTick = now + STUCK_WARN_COOLDOWN_TICKS;
        Reference.LOGGER.warn("[虚空仓库] 余料返还的账本是空的，而背包只剩 {} 个空槽 —— "
                + "这种状态自己解不开：认不出哪些是仓库货所以退不了，"
                + "背包满了服务端又会回 INVENTORY_FULL 所以也拿不到。"
                + "手动腾出 1~2 格后账本会自动重建。", free);
    }

    private boolean pollAck(long now) {
        if (this.activeNonce == 0) {
            return false;
        }
        if (now - this.activeSince > ACK_TIMEOUT_TICKS) {
            // 超时后也按已退处理，避免重复返还。
            abandonInFlight();
            return false;
        }
        int status = VoidWarehouseReturnNetwork.statusOf(this.activeNonce);
        if (status == PrinterReturnResultPayload.NONE) {
            return true;
        }
        if (status == PrinterReturnResultPayload.OK) {
            // cancelInFlight 会清除明细，须先读取。
            List<VoidWarehouseReturnNetwork.Returned> returnedItems =
                    VoidWarehouseReturnNetwork.returnedItemsOf(this.activeNonce);
            deduct(VoidWarehouseReturnNetwork.returnedOf(this.activeNonce));
            announce(returnedItems);
        } else if (status == PrinterReturnResultPayload.RULE_OFF) {
            this.rejectedUntilTick = now + REJECT_BACKOFF_TICKS;
        } else if (status == PrinterReturnResultPayload.THROTTLED) {
            this.lastRequestTick = now;
        }
        cancelInFlight();
        return false;
    }

    private void deduct(int returned) {
        if (returned <= 0 || this.inFlight == null || this.inFlight.isEmpty()) {
            return;
        }
        int left = returned;
        for (Map.Entry<Item, Integer> entry : this.inFlight.entrySet()) {
            if (left <= 0) {
                break;
            }
            int fromBatch = entry.getValue();
            int take = Math.min(fromBatch, left);
            Integer pending = this.injected.get(entry.getKey());
            if (pending == null) {
                continue;
            }
            int remaining = pending - take;
            if (remaining <= 0) {
                this.injected.remove(entry.getKey());
            } else {
                this.injected.put(entry.getKey(), remaining);
            }
            // 返还也会造成数量下降。让下一次 reconcile 重建基线，避免误记成打印消耗。
            this.lastHeld.remove(entry.getKey());
            left -= take;
        }
    }

    private void reconcile(long now) {
        if (this.injected.isEmpty()) {
            // 清除旧的时间戳，避免影响下一批材料。
            this.lastHeld.clear();
            this.lastTouched.clear();
            return;
        }
        LocalPlayer player = this.client.player;
        if (player == null) {
            this.injected.clear();
            this.lastHeld.clear();
            return;
        }
        Inventory inventory = player.getInventory();
        Iterator<Map.Entry<Item, Integer>> iterator = this.injected.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Item, Integer> entry = iterator.next();
            Item item = entry.getKey();
            int held = countHeld(inventory, item);
            Integer previous = this.lastHeld.put(item, held);
            if (isUsage(previous, held, inFlightReturn(item))) {
                this.lastTouched.put(item, now);
            }
            int pending = Math.min(entry.getValue(), held);
            if (pending <= 0) {
                iterator.remove();
                this.lastHeld.remove(item);
                this.lastTouched.remove(item);
            } else if (pending != entry.getValue()) {
                entry.setValue(pending);
            }
        }
    }

    private boolean inFlightReturn(Item item) {
        return this.inFlight != null && this.inFlight.containsKey(item);
    }

    static boolean isUsage(Integer previous, int held, boolean returning) {
        return previous != null && held < previous && !returning;
    }

    private List<Integer> chooseSlots(int wanted, boolean skipRequested, Set<Item> blocked) {
        return WarehouseReturnSlots.chooseSlots(this.client.player, wanted, skipRequested, blocked,
                this.requestedItems, this.injected, this.lastTouched);
    }

    static int[] evictionOrder(long[] lastTouched) {
        return WarehouseReturnSlots.evictionOrder(lastTouched);
    }

    static int countHeld(Inventory inventory, Item item) {
        return WarehouseReturnSlots.countHeld(inventory, item);
    }

    public void markDelivered(Item item) {
        if (item == null) {
            return;
        }
        long now = this.client.level == null ? 0L : this.client.level.getGameTime();
        this.hotUntil.put(item, now + HOT_TICKS);
        // 新到材料也参与 LRU 排序，避免立即被退回。
        this.lastTouched.put(item, now);
    }

    private Set<Item> hotItems(long now) {
        sweepHot(now);
        return this.hotUntil.isEmpty() ? Set.of() : new HashSet<>(this.hotUntil.keySet());
    }

    private void sweepHot(long now) {
        if (this.hotUntil.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Item, Long>> iterator = this.hotUntil.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue() <= now) {
                iterator.remove();
            }
        }
    }

    // 只看实际剩余空间。按材料种类触发会让大型投影反复清空背包。
    static boolean shouldReturnWhilePrinting(int freeSlots, int warehouseSlots) {
        if (warehouseSlots <= 0) {
            return false;
        }
        return freeSlots <= FREE_SLOTS_TRIGGER;
    }

    static int slotsWanted(int freeSlots) {
        return Math.max(1, FREE_SLOTS_TARGET - freeSlots);
    }
}
