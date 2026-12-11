package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.ShulkerUtils;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

public final class QuickShulkerRequestController {
    final Minecraft client;
    final OrderedStorageController orderedStorage;
    final QuickShulkerContainerSession containerSession = new QuickShulkerContainerSession();
    final CarriedShulkerStock carriedStock = new CarriedShulkerStock();
    int shulkerCooldown = 0;
    int openHandlerTimeout = 0;
    static final int OPEN_HANDLER_MAX_TIMEOUT_TICKS = 40;
    final LongSupplier nanoTime = System::nanoTime;
    PendingOpen pendingOpen;

    record PendingOpen(LocalPlayer player, ClientLevel level, ClientPacketListener connection,
                               long sentAt, long waitNanos, MaterialRequest.Source source, boolean closeOnly) {
        static PendingOpen sent(Minecraft client, long now, MaterialRequest.Source source) {
            var player = client.player;
            var connection = client.getConnection();
            var id = player.getUUID();
            var info = id != null && connection != null ? connection.getPlayerInfo(id) : null;
            int latency = info == null ? 0 : info.getLatency();
            // Allow server scheduling and jitter even on a fast link. Sample RTT once per OPEN.
            long waitMillis = latency <= 0 ? 3000L : Math.clamp(1000L + 3L * latency, 2000L, 6000L);
            return new PendingOpen(player, client.level, connection, now, TimeUnit.MILLISECONDS.toNanos(waitMillis), source, false);
        }
    }

    final HashSet<Item> lastNeedItemList = new LinkedHashSet<>();
    final Set<Item> printSpaceWaits = new HashSet<>();
    boolean isOpenHandler;
    boolean waitingForOpenCooldown;
    boolean recheckAfterReturn;
    boolean emptyShulkerOnly;
    MaterialRequest materialRequest;
    java.util.function.BooleanSupplier deferredPrintTarget;
    long expiredPrintToken;
    long supplyReturnToken;
    boolean ordinaryPrint;
    PrintShulkerBatch printBatch;
    boolean stoppingPrintBatch;
    boolean openingForSupplyReturn;
    boolean useSeparateReturn;
    boolean externalRequestAllowed;
    int shulkerInventoryMenuSlot = -1;
    int reservedSourceSlots;
    int firstSourceSlot;
    int automatedContainerId = -1;
    final ConfirmedInventorySwap transfer = new ConfirmedInventorySwap();
    final InventorySyncDrain cancellation = new InventorySyncDrain();
    AbstractContainerMenu transferMenu;
    Object transferConnection;
    MaterialRequest.Source transferSource;
    boolean clearingHotbar;
    int targetHotbarSlot = -1;
    int movedInventorySlot = -1;
    int extractionSlot = -1;
    ItemStack extractedStack = ItemStack.EMPTY;
    OrderedStorageEntry storedCounterpart;

    public QuickShulkerRequestController(Minecraft client) {
        this.client = client;
        this.orderedStorage = new OrderedStorageController(client, () -> this.lastNeedItemList, () -> this.materialRequest, this.containerSession);
    }

    OrderedStorageController orderedStorage() {
        return this.orderedStorage;
    }

    Set<Item> takePrintSpaceWaits() {
        if (this.printSpaceWaits.isEmpty()) return Set.of();
        Set<Item> waiting = Set.copyOf(this.printSpaceWaits);
        this.printSpaceWaits.clear();
        return waiting;
    }

    public void requestItem(Item item) {
        if (item != null) {
            lastNeedItemList.add(item);
        }
    }

    public void requestItems(MaterialRequest request) {
        if (this.materialRequest == null || this.materialRequest.token() != request.token()) {
            this.deferredPrintTarget = null;
            this.ordinaryPrint = false;
            this.supplyReturnToken = 0L;
            this.recheckAfterReturn = false;
        }
        requestItems(request.acceptedItems(), request.emptyShulkerOnly());
        this.materialRequest = request;
    }

    public boolean guardUnopenedPrint(MaterialRequest request, java.util.function.BooleanSupplier stillReachable) {
        if (this.materialRequest != request || request.source() != MaterialRequest.Source.PRINT) return false;
        this.ordinaryPrint = true;
        if ((!this.isOpenHandler || this.openingForSupplyReturn) && this.deferredPrintTarget == null) {
            this.deferredPrintTarget = stillReachable;
            return this.waitingForOpenCooldown;
        }
        return false;
    }

    public boolean expiredPrint(long token) {
        return this.expiredPrintToken == token;
    }

    boolean waitingForPrintBatch() { return this.printBatch != null; }

    public void requestItems(Collection<Item> items, boolean emptyShulkerOnly) {
        this.materialRequest = null;
        this.emptyShulkerOnly = emptyShulkerOnly;
        if (items == null) return;
        for (Item item : items) {
            this.requestItem(item);
        }
    }

    public boolean isOpenHandler() {
        return this.isOpenHandler;
    }

    public boolean switchItem() {
        return QuickShulkerOpening.switchItem(this);
    }

    public boolean hasPendingSwitchRequest() {
        return this.cancellation.active() || ShulkerUtils.isRecovering() || this.isOpenHandler || !this.lastNeedItemList.isEmpty() || this.orderedStorage.hasPendingRestore();
    }

    boolean waitingForOpenCooldown() {
        return this.waitingForOpenCooldown && !this.isCancelling() && !this.isOpenHandler
                && !this.orderedStorage.hasPendingRestore() && !ShulkerUtils.isRecovering();
    }

    boolean awaitingPrintSpace() {
        return this.materialRequest != null && this.materialRequest.source() == MaterialRequest.Source.PRINT
                && !this.isOpenHandler && !this.lastNeedItemList.isEmpty();
    }

    public boolean shouldPauseForSwitchRequest() {
        return (Configs.Core.WORK_SWITCH.getBooleanValue() || this.externalRequestAllowed)
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && hasPendingSwitchRequest() && !this.waitingForOpenCooldown();
    }

    public void onContainerOpen(int containerId, net.minecraft.world.inventory.MenuType<?> type) {
        QuickShulkerOpening.onContainerOpen(this, containerId, type);
    }

    public boolean confirmContainer(int containerId, java.util.List<ItemStack> items, ItemStack carried) {
        return QuickShulkerOpening.confirmContainer(this, containerId, items, carried);
    }

    public boolean shouldSuppressContainerScreen(Screen screen) {
        return QuickShulkerOpening.shouldSuppressContainerScreen(this, screen);
    }

    public boolean shouldSuppressContainerScreen(int containerId) {
        return QuickShulkerOpening.shouldSuppressContainerScreen(this, containerId);
    }

    public void setExternalRequestAllowed(boolean allowed) {
        this.externalRequestAllowed = allowed;
    }

    MaterialRequest.Source requestSource() {
        if (this.materialRequest != null) return this.materialRequest.source();
        // Old item-only callers have no typed request. Capture their permission at dispatch.
        return this.externalRequestAllowed ? MaterialRequest.Source.PICK_BLOCK : MaterialRequest.Source.OTHER;
    }

    boolean hasUnsettledWithdrawal() {
        return this.printBatch != null || this.transfer.active() && QuickShulkerWithdrawal.isTransferScopeCurrent(this)
                && this.transferSource != MaterialRequest.Source.PICK_BLOCK;
    }

    ItemStack playerStackBeforeWithdrawal(int slot) {
        if (this.printBatch != null) return this.printBatch.transaction.playerStackBeforeSentSwap(slot);
        return this.clearingHotbar && slot == this.targetHotbarSlot ? this.transfer.targetBefore() : null;
    }

    void cancelPendingWorkOpen() {
        var open = this.pendingOpen;
        if (open == null || open.closeOnly() || open.source() == MaterialRequest.Source.PICK_BLOCK) return;
        // The server can still open the box after WORK stops. Keep its identity until the reply.
        this.pendingOpen = new PendingOpen(open.player(), open.level(), open.connection(), open.sentAt(), open.waitNanos(), open.source(), true);
    }

    boolean closingPendingOpen() { return this.pendingOpen != null && this.pendingOpen.closeOnly(); }

    void stopProductionForReturns() {
        this.printSpaceWaits.clear();
        this.lastNeedItemList.clear();
        this.recheckAfterReturn = false;
        if (this.printBatch != null) {
            this.stoppingPrintBatch = true;
            this.printBatch.transaction.cancelRemaining();
            return;
        }
        if (this.orderedStorage.hasPendingRestore()) {
            // The current open/click belongs to a return. Keep its menu identity and cursor recovery.
            this.externalRequestAllowed = false;
        } else if (hasUnsettledWithdrawal()) {
            // A SWAP already on the wire may have succeeded. Wait for the authoritative snapshot
            // before registering it, without selecting a tool or sending another extraction.
            this.cancellation.begin(this.transferMenu, this.transferConnection);
            this.isOpenHandler = false;
            tickCancellation();
        } else {
            resetRuntime();
        }
    }

    public void resetRuntime() {
        this.printSpaceWaits.clear();
        if (closingPendingOpen()) {
            this.lastNeedItemList.clear();
            this.externalRequestAllowed = false;
            return;
        }
        if (this.printBatch != null) {
            this.stoppingPrintBatch = true;
            this.printBatch.transaction.cancelRemaining();
            return;
        }
        if (this.transfer.active() && client != null && client.player != null) {
            this.cancellation.begin(this.transferMenu, this.transferConnection);
        }
        if (!this.cancellation.active() && !this.orderedStorage.isDraining()) closeAutomatedContainer();
        ShulkerUtils.recoverFailedOpen();
        clearSwitchRequest();
        this.externalRequestAllowed = false;
        shulkerCooldown = 0;
        ModLoadUtils.closeScreen = 0;
        tickCancellation();
    }

    public boolean isCancelling() { return this.cancellation.active() || this.stoppingPrintBatch || closingPendingOpen(); }

    /** A new world/connection cannot inherit either a menu ID or a queued cleanup click. */
    public void discardForClientScopeChange() {
        this.containerSession.discard();
        this.cancellation.reset();
        clearSwitchRequest();
    }

    public void tickCancellation() {
        if (closingPendingOpen()) {
            QuickShulkerOpening.expirePendingOpen(this);
            return;
        }
        if (this.stoppingPrintBatch) {
            QuickShulkerWithdrawal.completePrintBatch(this);
            return;
        }
        if (!this.cancellation.active()) return;
        var menu = client == null || client.player == null ? null : client.player.containerMenu;
        var connection = client == null ? null : client.getConnection();
        if (this.cancellation.needsRequest(menu, connection)) {
            this.cancellation.requested(menu);
            if (PrinterDebug.INVENTORY_RECOVERY.sample()) PrinterDebug.log("box cancel requested sync menu={}", menu.containerId);
            QuickShulkerClicks.requestFullSync(menu);
        }
    }

    public boolean finishCancellation(int containerId, List<ItemStack> items, ItemStack carried) {
        if (closingPendingOpen()) {
            if (!confirmContainer(containerId, items, carried)) return false;
            closeAutomatedContainer();
            clearSwitchRequest();
            return true;
        }
        if (!this.cancellation.active() || client == null || client.player == null) return false;
        var menu = client.player.containerMenu;
        if (!this.cancellation.accepts(menu, client.getConnection(), containerId, items.size())) return false;
        boolean close = this.cancellation.owns(menu) && menu != client.player.inventoryMenu;
        if (this.transfer.active()) {
            if (close && this.orderedStorage.returnsEnabled() && QuickShulkerWithdrawal.isTransferScopeCurrent(this)
                    && this.transfer.confirmed() && menu.getCarried().isEmpty()
                    && this.containerSession.ownsCurrentMenu()) {
                if (this.clearingHotbar) this.orderedStorage.moveTrackedItem(targetHotbarSlot, movedInventorySlot);
                else QuickShulkerWithdrawal.finishWithdrawal(this, true);
            }
            clearSwitchRequest();
            this.orderedStorage.finishStoppedWithdrawal();
        }
        this.cancellation.reset();
        if (close) client.player.closeContainer();
        return true;
    }

    public void switchInv() {
        QuickShulkerWithdrawal.switchInv(this);
    }

    private void beginSwap(AbstractContainerMenu menu, int source, int target, int hotbar) {
        QuickShulkerWithdrawal.beginSwap(this, menu, source, target, hotbar);
    }

    public void onSlotUpdate(int containerId, int slot, ItemStack stack) {
        QuickShulkerWithdrawal.onSlotUpdate(this, containerId, slot, stack);
    }

    void observePlayerInventorySnapshot(int containerId, int size) {
        QuickShulkerWithdrawal.observePlayerInventorySnapshot(this, containerId, size);
    }

    void completeTransfer() {
        QuickShulkerWithdrawal.completeTransfer(this);
    }

    void observeTransferSnapshot(int id, List<ItemStack> items, ItemStack cursor) {
        QuickShulkerWithdrawal.observeTransferSnapshot(this, id, items, cursor);
    }

    boolean isPrintWithdrawal() {
        return this.materialRequest == null ? me.aleksilassila.litematica.printer.utils.ConfigUtils.isPrintMode()
                : this.materialRequest.source() == MaterialRequest.Source.PRINT;
    }

    private boolean openShulker(HashSet<Item> items) {
        return QuickShulkerOpening.openShulker(this, items);
    }

    public void tick() {
        if (this.cancellation.active()) {
            tickCancellation();
            return;
        }
        if (!Configs.Placement.STORE_ORDERLY.getBooleanValue() && this.orderedStorage.hasPendingRestore()) {
            if (!this.isOpenHandler) closeAutomatedContainer();
            this.orderedStorage.reset();
            ModLoadUtils.closeScreen = 0;
            ShulkerUtils.recoverFailedOpen();
        }
        this.orderedStorage.tick();
        completeTransfer();
        if (!this.isOpenHandler && !this.orderedStorage.isWaitingForRestoreContainer()) {
            this.automatedContainerId = -1;
            this.containerSession.reset();
        }
        if (QuickShulkerOpening.expirePendingOpen(this)) return;
        if (this.isOpenHandler && this.printBatch == null && this.openHandlerTimeout > 0 && --this.openHandlerTimeout <= 0) {
            if (PrinterDebug.BOX_TIMEOUT.sample()) PrinterDebug.log("box timeout menu={} transfer={}", automatedContainerId, transfer.active());
            resetRuntime();
            return;
        }
        if (shulkerCooldown > 0) {
            shulkerCooldown--;
        }
        if (Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && !this.externalRequestAllowed
                && !this.isOpenHandler
                && !RuntimeAccess.get().inventorySwitchGuard().isWaiting()
                && !TakeItOutUtils.isAwaitingStack()) {
            this.orderedStorage.maintainOrderlyStorage();
        }
    }

    void clearSwitchRequest() {
        this.pendingOpen = null;
        this.waitingForOpenCooldown = false;
        this.recheckAfterReturn = false;
        this.ordinaryPrint = false;
        this.supplyReturnToken = 0L;
        this.openingForSupplyReturn = false;
        this.useSeparateReturn = false;
        this.stoppingPrintBatch = false;
        this.printBatch = null;
        this.deferredPrintTarget = null;
        this.transfer.reset();
        this.transferMenu = null;
        this.transferConnection = null;
        this.transferSource = null;
        this.extractedStack = ItemStack.EMPTY;
        this.storedCounterpart = null;
        this.shulkerInventoryMenuSlot = -1;
        this.reservedSourceSlots = 0;
        this.firstSourceSlot = 0;
        this.lastNeedItemList.clear();
        this.emptyShulkerOnly = false;
        this.materialRequest = null;
        this.isOpenHandler = false;
        this.openHandlerTimeout = 0;
        if (!this.orderedStorage.isWaitingForRestoreContainer()) {
            ModLoadUtils.closeScreen = 0;
            this.automatedContainerId = -1;
            this.containerSession.reset();
        }
    }

    void closeAutomatedContainer() {
        LocalPlayer player = this.client == null ? null : this.client.player;
        if (player != null
                && !player.containerMenu.equals(player.inventoryMenu)
                && player.containerMenu.getCarried().isEmpty()
                && this.containerSession.ownsCurrentMenu()) {
            player.closeContainer();
        }
    }
}
