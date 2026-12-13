package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import neko.voidwarehouse.restock.PrinterTakePayload;
import neko.voidwarehouse.restock.PrinterTakeResultPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 虚空仓库补货。收到成功回执后仍要等背包同步才能交付，期间保持库存租约。
 * 等待其他组件释放租约的时间不计入响应超时。
 */
public final class VoidWarehouseRestockAdapter implements InventoryProvider {
    // 协调器会清除失败请求，短暂记住缺料结果以免每 tick 重发。
    private static final long FAILED_COOLDOWN_TICKS = 100L;
    private static final long INVENTORY_SYNC_GRACE_TICKS = 5L;
    private static final String LEASE_OWNER = "void_warehouse";

    private final Minecraft client = Minecraft.getInstance();
    private final ActionPort actionBroker;
    private final VoidWarehouseRestockPort network;

    private MaterialRequest activeRequest;
    private MaterialRequest sentRequirement;
    private int activeNonce;
    private Object requestPlayer;
    private Object requestLevel;
    private Object requestConnection;
    private long firstSuccessfulReceiptTick = Long.MIN_VALUE;
    private boolean inventorySyncRequested;
    private boolean observingCancelledTake;
    private int takeSentAtPlayerTick;

    private final Map<FailedRequirement, Long> failedAt = new HashMap<>();

    private VoidWarehouseReturnController returnController;

    // 服务端可能把材料并入不同槽位，按物品总数差额登记实际到货量。
    private final Map<Item, Integer> heldBefore = new HashMap<>();

    public VoidWarehouseRestockAdapter(ActionPort actionBroker) {
        this(actionBroker, new VoidWarehouseRestockPort() {
            @Override public boolean isSupported() { return VoidWarehouseRestockNetwork.isSupported(); }
            @Override public int requestTake(List<String> candidates) { return VoidWarehouseRestockNetwork.requestTake(candidates); }
            @Override public int statusOf(int nonce) { return VoidWarehouseRestockNetwork.statusOf(nonce); }
            @Override public void requestInventorySync() { VoidWarehouseRestockNetwork.requestInventorySync(); }
            @Override public void forget() { VoidWarehouseRestockNetwork.forget(); }
        });
    }

    public VoidWarehouseRestockAdapter(ActionPort actionBroker, VoidWarehouseRestockPort network) {
        this.actionBroker = actionBroker;
        this.network = network;
    }

    /**
     * 挂上返还控制器（{@code PrinterRuntime} 装配时调一次）。
     *
     * <p>用 setter 而不是加构造参数，是为了不破坏上游已有的两参构造与
     * {@link VoidWarehouseRestockPort} 这层间接 —— 那个构造是给单测用的。</p>
     */
    public void attachReturnController(VoidWarehouseReturnController controller) {
        this.returnController = controller;
    }

    @Override
    public String id() {
        return "void_warehouse";
    }

    @Override
    public MaterialReservation request(MaterialRequest request) {
        return request(request, false);
    }

    @Override
    public MaterialReservation request(MaterialRequest request, boolean inventoryChecked) {
        if (unsettledDelivery() != null) return unavailable(request);
        if (!enabled(request)) {
            finish();
            return unavailable(request);
        }
        this.activeRequest = request;
        if (!acquireResources()) {
            return pending(request);
        }
        Item availableItem = inventoryChecked ? null : request.findAvailableItem(this.client.player);
        if (availableItem != null) {
            selectCompletedPickBlockItem(request, availableItem);
            finish();
            return MaterialReservation.available(request, availableItem);
        }
        List<String> candidates = candidatesOf(request);
        if (candidates.isEmpty()) {
            finish();
            return unavailable(request);
        }
        var sent = restrictToSentItems(request, candidates);
        // 发货前的件数快照：到货后靠它算净增量（服务端塞不下的部分会回滚）
        rememberHeldBefore(sent);
        this.requestPlayer = this.client.player;
        this.requestLevel = this.client.level;
        this.requestConnection = this.client.getConnection();
        this.firstSuccessfulReceiptTick = Long.MIN_VALUE;
        this.inventorySyncRequested = false;
        int nonce = this.network.requestTake(candidates);
        if (nonce == 0) {
            finish();
            return unavailable(request);
        }
        this.activeRequest = request;
        this.sentRequirement = sent;
        this.activeNonce = nonce;
        this.takeSentAtPlayerTick = this.client.player.tickCount;
        return pending(request);
    }

    @Override
    public MaterialReservation status(MaterialRequest request) {
        if (this.observingCancelledTake || this.activeRequest == null || this.activeRequest.token() != request.token()) {
            return unavailable(request);
        }
        if (!Configs.Special.VOID_WAREHOUSE_RESTOCK.getBooleanValue()
                || this.client.player == null || this.client.level == null) {
            if (observeCancelledTake()) {
                return new MaterialReservation(request.token(), MaterialReservation.State.CANCELLED);
            }
            finish();
            return unavailable(request);
        }
        if (this.activeNonce == 0) {
            return request(request);
        }
        if (!acquireResources()) {
            return pending(request);
        }
        int status = this.network.statusOf(this.activeNonce);
        if (status == PrinterTakeResultPayload.NONE && this.returnController != null) {
            // Inventory arrival alone cannot identify its source while the receipt is pending.
            return pending(request);
        }
        var requirement = status == PrinterTakeResultPayload.OK ? this.sentRequirement : request;
        Item availableItem = requirement.findAvailableItem(this.client.player);
        if (status == PrinterTakeResultPayload.OK) {
            if (availableItem != null) {
                recordDelivery(request, availableItem);
            } else if (!hasReceivedSentMaterial()) {
                // Consume and refill can match the last server snapshot and suppress the normal delta.
                recoverMissingInventory();
                return pending(request);
            } else if (requirement != request) {
                // An unsent alternative can still be available from the player's own inventory.
                availableItem = request.findAvailableItem(this.client.player);
            }
        }
        if (availableItem != null) {
            selectCompletedPickBlockItem(request, availableItem);
            finish();
            return MaterialReservation.available(request, availableItem);
        }
        if (status == PrinterTakeResultPayload.NONE) {
            // 还没等到回执，继续等；真超时由 coordinator 负责
            return pending(request);
        }
        // A confirmed partial delivery is done. The next provider receives the same requirement.
        // The receipt has no item or amount, so partial delivery does not create return credit.
        rememberFailure(request);
        finish();
        return unavailable(request);
    }

    @Override
    public long pendingTimeoutTicks() {
        return 100L;
    }

    @Override
    public boolean blocksPrinterWhilePending() {
        return true;
    }

    @Override
    public boolean isWaitingToStart() {
        return this.activeRequest != null && this.activeNonce == 0;
    }

    @Override
    public MaterialRequest unsettledDelivery() {
        if (!this.observingCancelledTake) return null;
        if (!isCurrentTake() || this.client.player.tickCount - this.takeSentAtPlayerTick > pendingTimeoutTicks()) {
            finish();
            return null;
        }
        int status = this.network.statusOf(this.activeNonce);
        if (status == PrinterTakeResultPayload.NONE) return this.sentRequirement;
        if (status != PrinterTakeResultPayload.OK || this.sentRequirement.findAvailableItem(this.client.player) == null) {
            if (status == PrinterTakeResultPayload.OK && !hasReceivedSentMaterial()) return this.sentRequirement;
            rememberFailure(this.activeRequest);
        }
        finish();
        return null;
    }

    @Override
    public void cancelWork() {
        if (!observeCancelledTake()) finish();
        this.failedAt.clear();
    }

    private boolean observeCancelledTake() {
        if (this.activeNonce == 0 || !isCurrentTake()) return false;
        // Stop producing immediately. The server may still deliver the take already sent.
        if (!this.observingCancelledTake) this.actionBroker.releaseOwner(LEASE_OWNER);
        this.observingCancelledTake = true;
        return true;
    }

    @Override
    public void reset() {
        finish();
        this.failedAt.clear();
    }

    /**
     * 双开关：服务端那边要开 Carpet 规则（不知道开没开也无所谓，服务端会回 RULE_OFF），
     * 本地这边要有配置项。
     */
    private boolean enabled(MaterialRequest request) {
        if (!Configs.Special.VOID_WAREHOUSE_RESTOCK.getBooleanValue()) {
            return false;
        }
        if (this.client.player == null || this.client.level == null) {
            return false;
        }
        if (failedRecently(request)) {
            return false;
        }
        return this.network.isSupported();
    }

    private boolean failedRecently(MaterialRequest request) {
        // Tokens and callers may change while the material requirement stays the same.
        // A different candidate list or stack constraint must be allowed to query the warehouse.
        long now = gameTick();
        this.failedAt.values().removeIf(tick -> now - tick >= FAILED_COOLDOWN_TICKS);
        return this.failedAt.containsKey(FailedRequirement.of(request));
    }

    private void rememberFailure(MaterialRequest request) {
        // Alternating missing materials must not evict each other's failure cooldown.
        this.failedAt.put(FailedRequirement.of(request), gameTick());
    }

    private record FailedRequirement(Item preferredItem, List<Item> acceptedItems, boolean emptyShulkerOnly) {
        static FailedRequirement of(MaterialRequest request) {
            return new FailedRequirement(request.preferredItem(), request.acceptedItems(), request.emptyShulkerOnly());
        }
    }

    private void finish() {
        this.actionBroker.releaseOwner(LEASE_OWNER);
        this.activeRequest = null;
        this.sentRequirement = null;
        this.activeNonce = 0;
        this.requestPlayer = null;
        this.requestLevel = null;
        this.requestConnection = null;
        this.firstSuccessfulReceiptTick = Long.MIN_VALUE;
        this.inventorySyncRequested = false;
        this.observingCancelledTake = false;
        this.heldBefore.clear();
        this.network.forget();
    }

    private boolean isCurrentTake() {
        return this.client.player == this.requestPlayer && this.client.level == this.requestLevel
                && this.client.getConnection() == this.requestConnection;
    }

    private void recoverMissingInventory() {
        if (this.inventorySyncRequested || !isCurrentTake()) {
            return;
        }
        long now = gameTick();
        if (this.firstSuccessfulReceiptTick == Long.MIN_VALUE || now < this.firstSuccessfulReceiptTick) {
            this.firstSuccessfulReceiptTick = now;
            return;
        }
        if (now - this.firstSuccessfulReceiptTick < INVENTORY_SYNC_GRACE_TICKS
                || this.client.player.containerMenu != this.client.player.inventoryMenu
                || !this.client.player.inventoryMenu.getCarried().isEmpty()) {
            return;
        }
        // status() already owns INVENTORY/CONTAINER/MAIN_HAND. Never retry the take or predict its slot.
        this.inventorySyncRequested = true;
        this.network.requestInventorySync();
    }

    private boolean acquireResources() {
        return this.client.player != null
                && this.client.player.containerMenu == this.client.player.inventoryMenu
                && this.actionBroker.tryAcquire(LEASE_OWNER,
                        EnumSet.of(ResourceLease.INVENTORY, ResourceLease.CONTAINER, ResourceLease.MAIN_HAND), 0L);
    }

    private static void selectCompletedPickBlockItem(MaterialRequest request, Item item) {
        Minecraft client = Minecraft.getInstance();
        if (request.source() == MaterialRequest.Source.PICK_BLOCK
                && client.player != null
                && client.player.containerMenu == client.player.inventoryMenu) {
            InventoryUtils.setPickedItemToHand(new ItemStack(item), client);
        }
    }

    /**
     * 把请求里的候选物品翻译成服务端能解析的注册表 id，首选物品排在最前。
     *
     * <p>为什么不是只发首选：打印机常常接受一组「可以互相替代」的方块
     * （比如同一个投影位允许若干种台阶）。让服务端按优先级依次挑一个真有货的，
     * 一次往返就能解决问题。</p>
     */
    private static List<String> candidatesOf(MaterialRequest request) {
        List<String> candidates = new ArrayList<>();
        addCandidate(candidates, request.preferredItem());
        for (Item item : request.acceptedItems()) {
            addCandidate(candidates, item);
        }
        return List.copyOf(candidates);
    }

    private static MaterialRequest restrictToSentItems(MaterialRequest request, List<String> candidates) {
        if (candidates.size() == request.acceptedItems().size()) return request;
        var sent = request.acceptedItems().stream().filter(item -> {
            Identifier key = BuiltInRegistries.ITEM.getKey(item);
            return key != null && candidates.contains(key.toString());
        }).toList();
        Item preferred = sent.contains(request.preferredItem()) ? request.preferredItem() : sent.getFirst();
        int minimum = request.isReservedPrint() && preferred != request.preferredItem()
                ? request.otherReserveMinimums().getOrDefault(preferred, 1) : request.minimumCount();
        return new MaterialRequest(request.token(), sent, preferred, minimum, request.source(),
                request.emptyShulkerOnly(), request.requiredComponents(), request.otherReserveMinimums(), request.stackReserve());
    }

    private static void addCandidate(List<String> candidates, Item item) {
        if (item == null || candidates.size() >= PrinterTakePayload.MAX_CANDIDATES) {
            return;
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        if (key == null) {
            return;
        }
        String id = key.toString();
        if (id.isEmpty() || id.equals("minecraft:air") || candidates.contains(id)) {
            return;
        }
        candidates.add(id);
    }

    /**
     * 发货前把候选物品的件数记下来（见 {@link #heldBefore}）。
     */
    private void rememberHeldBefore(MaterialRequest request) {
        this.heldBefore.clear();
        if (!request.isReservedPrint() && request.minimumCount() == 1
                && (this.returnController == null || !booksAsLeftover(request.source()))) {
            return;
        }
        for (Item item : request.acceptedItems()) {
            this.heldBefore.put(item, countHeld(item));
        }
    }

    private boolean hasReceivedSentMaterial() {
        for (var entry : this.heldBefore.entrySet()) {
            if (countHeld(entry.getKey()) > entry.getValue()) return true;
        }
        return false;
    }

    /**
     * 到货了：把「实际增加的件数」记进返还账，并把这件物品标成「刚到手」。
     *
     * <p>取净增量而不是「请求里写的一组」：背包只塞得下一部分时服务端会回滚剩下的，
     * 那时实际到手的可能只有十几个 —— 按 64 记账会让返还时把背包里原本就有的同种物品
     * 也算成仓库给的，等于把玩家的存货退回仓库。</p>
     *
     * <p>🔴 {@code markDelivered} 不能省：它是整条链上唯一知道「这批材料是刚发给打印机的」
     * 的地方。打印机拿到整组后往往只放掉三五个就换下一种，那段「请求已完成、材料还没用完」
     * 的窗口里 {@code activeItems()} 是空的，控制器自己分不清「余料」与「马上要用的料」，
     * 于是刚发到手就退回、下一 tick 再要，形成「退 → 要 → 退」的空转。</p>
     */
    private void recordDelivery(MaterialRequest request, Item item) {
        if (this.returnController == null || !booksAsLeftover(request.source())) {
            return;
        }
        int before = this.heldBefore.getOrDefault(item, 0);
        int now = countHeld(item);
        int delivered = now - before;
        if (delivered > 0) {
            this.returnController.recordTaken(item, delivered);
            this.returnController.markDelivered(item);
        }
    }

    /**
     * 这一笔到货要不要记进<b>余料返还</b>的账本。
     *
     * <p>🔴 中键 pick block 要的是<b>玩家自己要用的</b>东西，不是打印耗材。记进账本的表现是
     * 「玩家刚拿到手，关掉界面那一刻立刻被收回仓库」—— 因为
     * {@code VoidWarehouseReturnController#tick()} 在 {@code containerMenu != inventoryMenu}
     * （有界面开着）时直接 {@code return} 不发货，所以界面一开就不退、一关就退，
     * 看起来像「东西凭空没了」。</p>
     *
     * <p>抽成静态方法是为了让这条边界在单测里咬死（{@code VoidWarehouseReturnLedgerTest}）——
     * 玩家取物来源不属于打印耗材。</p>
     */
    static boolean booksAsLeftover(MaterialRequest.Source source) {
        return source != MaterialRequest.Source.PICK_BLOCK;
    }

    /** 主背包 + 快捷栏里某种物品的件数（与服务端的 36 格口径一致）。 */
    private int countHeld(Item item) {
        if (this.client.player == null) {
            return 0;
        }
        return VoidWarehouseReturnController.countHeld(this.client.player.getInventory(), item);
    }

    private long gameTick() {
        return this.client.level == null ? 0L : this.client.level.getGameTime();
    }

    private static MaterialReservation pending(MaterialRequest request) {
        return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
    }

    private static MaterialReservation unavailable(MaterialRequest request) {
        return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
    }
}
