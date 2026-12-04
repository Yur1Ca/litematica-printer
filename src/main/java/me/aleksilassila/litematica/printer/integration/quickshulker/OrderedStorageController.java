package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.minecraft.MessageUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Supplier;

final class OrderedStorageController {
    private int automatedContainerId = -1;
    private static final int RESTORE_TIMEOUT_TICKS = 40;
    private static final int IDLE_RESTORE_DELAY_TICKS = 100;
    private final Minecraft client;
    private final QuickShulkerContainerSession containerSession;
    private final OrderedStoragePolicy policy;
    private final List<OrderedStorageEntry> trackedItems = new ArrayList<>();
    private final RestoreSession<OrderedStorageEntry> restoreSession = new RestoreSession<>();
    private final OrderedStorageDrain drain = new OrderedStorageDrain(this::returnsEnabled);
    private final StoppedWorkReturns stopped = new StoppedWorkReturns();
    private OrderedStorageOrigin openOrigin;
    private boolean idleBatch;
    private boolean blockedPrintWithdrawal;
    private boolean playerSlotsPredicted;
    private boolean stoppedOpening;
    private final OrderedOffhandReturn offhand = new OrderedOffhandReturn();

    OrderedStorageController(Minecraft client, Supplier<Set<Item>> neededItems, Supplier<MaterialRequest> currentRequest,
                             QuickShulkerContainerSession containerSession) {
        this.client = client;
        this.containerSession = containerSession;
        this.policy = new OrderedStoragePolicy(restoreSession, neededItems, currentRequest);
    }

    public void newItem(ItemStack itemStack, ItemStack sourceShulker, int sourceContainerSlot,
                        int shulkerInventoryMenuSlot, int playerInventorySlot) {
        recordWithdrawal(itemStack, sourceShulker, sourceContainerSlot, shulkerInventoryMenuSlot, playerInventorySlot, null);
    }

    OrderedStorageOrigin recordWithdrawal(ItemStack itemStack, ItemStack sourceShulker, int sourceContainerSlot,
                                          int shulkerInventoryMenuSlot, int playerInventorySlot, OrderedStorageOrigin sharedOrigin) {
        var entry = OrderedStorageTracking.record(trackedItems,
                containerSession.ownsCurrentMenu() ? client.player.containerMenu : null,
                itemStack, sourceShulker, sourceContainerSlot, shulkerInventoryMenuSlot, playerInventorySlot, currentGameTick(), sharedOrigin);
        if (entry == null) return sharedOrigin;
        stopped.noteWithdrawal(client, entry);
        restoreSession.markActivity(currentGameTick());
        restoreSession.yieldToWork(currentGameTick());
        return entry.origin;
    }

    public void moveTrackedItem(int oldPlayerSlot, int newPlayerSlot) {
        if (returnsAfterStop()) trackedItems.stream().filter(entry -> entry.playerInventorySlot == oldPlayerSlot)
                .findFirst().ifPresent(entry -> stopped.moved(entry, newPlayerSlot, client.player));
        OrderedStorageTracking.move(trackedItems, restoreSession, oldPlayerSlot, newPlayerSlot);
    }

    boolean tracksStack(int playerSlot, ItemStack stack) {
        return OrderedStorageTracking.tracks(trackedItems, client.player, playerSlotsPredicted, playerSlot, stack);
    }

    int reservedSourceSlots(int boxSlot, ItemStack box, List<ItemStack> contents) {
        if (!Configs.Placement.STORE_ORDERLY.getBooleanValue()) return 0;
        return OrderedStorageOrigin.reservedSourceSlots(trackedItems, boxSlot, box, contents);
    }

    List<OrderedStorageEntry> pressureReturnsInSource(LocalPlayer player, int boxSlot, ItemStack box,
                                                       List<ItemStack> contents, Set<Item> protectedItems) {
        if (!Configs.Placement.STORE_ORDERLY.getBooleanValue() || !Configs.Core.WORK_SWITCH.getBooleanValue()
                || !ConfigUtils.isPrintMode() || hasPendingRestore()) return List.of();
        var candidates = OrderedStorageOrigin.availableInSource(trackedItems, player, boxSlot, box, contents);
        return OrderedStoragePolicy.pressureBatch(player, candidates, protectedItems, currentGameTick(), policy.neededItems);
    }


    void confirmSupplyReturns(List<OrderedStorageEntry> confirmed) {
        trackedItems.removeAll(confirmed);
    }

    boolean protectsStoredCounterpart(Item item) {
        return Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && trackedItems.stream().anyMatch(entry -> entry.displaced.is(item));
    }

    OrderedStorageEntry storedCounterpart(int boxSlot, ItemStack box, List<ItemStack> contents, int source) {
        return OrderedStorageOrigin.storedCounterpart(trackedItems, client.player, boxSlot, box, contents, source);
    }

    boolean tracks(OrderedStorageEntry entry) { return trackedItems.contains(entry); }

    public void onMainHandUse(LocalPlayer player, boolean usedStack) {
        if (player == null) return;
        long currentTick = currentGameTick();
        this.restoreSession.markActivity(currentTick);
        if (usedStack) OrderedStorageTracking.markMainHandUsed(this.trackedItems, player, currentTick);
    }

    void onPrinterInventorySwap(int source, ItemStack previousSource, int hand, ItemStack previousHand) {
        if (!trackedItems.isEmpty()) playerSlotsPredicted = true;
        OrderedStorageTracking.swapped(trackedItems, source, previousSource, hand, previousHand);
    }

    /** Continue an owned return or schedule eligible pressure, idle or post-stop work. */
    public boolean maintainOrderlyStorage() {
        if (deferUnopenedRestoreForBedrock()) {
            return false;
        }
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null
                || StoppedWorkReturns.hasScreen(client)
                || !player.containerMenu.equals(player.inventoryMenu)) {
            return this.restoreSession.hasPending();
        }
        boolean afterStop = returnsAfterStop();
        if (afterStop && !this.stopped.canOpen(client)) return this.restoreSession.hasPending();
        if (resumePendingRestore(player)) return true;
        if (afterStop) {
            if (!canContinueIdleReturn()) return false;
            return scheduleRestore(player, currentGameTick(), true, true, false);
        }
        if (!Configs.Core.WORK_SWITCH.getBooleanValue() || restoreSession.shouldYieldNewRestore(currentGameTick())) return false;

        return scheduleMaintenance(player, false, false);
    }

    public boolean tryRestoreForInventoryPressure() {
        return this.tryRestoreForInventoryPressure(false);
    }

    boolean tryRestoreForBlockedPrintWithdrawal() {
        return this.tryRestoreForInventoryPressure(true);
    }

    private boolean tryRestoreForInventoryPressure(boolean blockedPrint) {
        if (!Configs.Core.WORK_SWITCH.getBooleanValue() || deferUnopenedRestoreForBedrock()) {
            return false;
        }
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null
                || !player.containerMenu.equals(player.inventoryMenu)) {
            return false;
        }
        if (!restoreSession.hasPending() && restoreSession.shouldYieldNewRestore(currentGameTick())
                && (!blockedPrint || OrderedStoragePolicy.movingDemand(policy.neededItems.get()) == null)) return false;
        return scheduleMaintenance(player, true, blockedPrint);
    }

    private boolean scheduleMaintenance(LocalPlayer player, boolean pressureOnly, boolean blockedPrint) {
        OrderedStorageTracking.reconcile(trackedItems, player, !playerSlotsPredicted);
        long currentTick = client.level.getGameTime();
        if (!policy.prepareMaintenance(trackedItems, currentTick, pressureOnly)) return false;
        if (blockedPrint) {
            // A real source was found and every permitted destination is occupied and protected.
            // Empty hotbar slots outside the player's pick list cannot receive that stack.
            return scheduleRestore(player, currentTick, false, false, true);
        }
        boolean urgent = OrderedStoragePolicy.updatePressure(restoreSession, player);
        if (this.restoreSession.isPressureRecoveryActive() && OrderedStoragePolicy.shouldRelievePressure(pressureOnly)
                && scheduleRestore(player, currentTick, urgent, false, false)) return true;
        // Pressure can outlast the job. Once idle, the last selected stack can also go home.
        return !pressureOnly && canContinueIdleReturn() && !OrderedStoragePolicy.movingPrint(player)
                && scheduleRestore(player, currentTick, false, true, false);
    }

    public boolean hasPendingRestore() {
        return this.drain.active() || this.restoreSession.hasPending();
    }

    boolean beginStoppedReturns(boolean pendingWithdrawal, boolean canSyncPlayerMenu, IntFunction<ItemStack> beforeWithdrawal) {
        return stopped.begin(client, trackedItems, pendingWithdrawal,
                this.playerSlotsPredicted && canSyncPlayerMenu && !hasPendingRestore(), beforeWithdrawal);
    }

    boolean returnsAfterStop() {
        return stopped.activeIfEnabled(client, trackedItems, hasPendingRestore(), drain.active() ? restoreSession.pending() : null);
    }
    boolean hasTrackedReturns() { return !trackedItems.isEmpty(); }
    boolean returnsEnabled() {
        return Configs.Placement.QUICK_SHULKER.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && (Configs.Core.WORK_SWITCH.getBooleanValue() || returnsAfterStop());
    }
    void endStoppedReturns() {
        stopped.active(client, trackedItems, hasPendingRestore(), drain.active() ? restoreSession.pending() : null);
        stopped.end();
    }
    void finishStoppedWithdrawal() { stopped.finishWithdrawal(); }

    /** Observe activity before acquiring leases, including ticks when bedrock owns the main hand. */
    boolean deferUnopenedRestoreForBedrock() {
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime == null || runtime.bedrockEngine() == null || !runtime.bedrockEngine().hasActiveWork()) {
            return false;
        }
        return restoreSession.deferUnopenedRestore(currentGameTick(), this.drain.active());
    }

    boolean isDraining() { return this.drain.active(); }
    boolean waitingForBatchReceipt() { return this.drain.waitingForBatchReceipt(); }
    void cancelDrain() { this.drain.cancel(); }

    boolean onInventoryContent(int id, java.util.List<ItemStack> items, ItemStack cursor) {
        this.stopped.observeInventorySnapshot(client, id, items.size(), cursor);
        if (client.player == null || !this.drain.observe(client, id,
                client.player.containerMenu.getStateId(), items, cursor)) return false;
        if (!this.drain.active()) finishDrain();
        return true;
    }

    void discardForClientScopeChange() { this.drain.discard(); }

    public boolean isWaitingForRestoreContainer() {
        return this.restoreSession.isWaitingForContainer();
    }

    boolean canConfirmRestoreOpening() {
        return !stoppedOpening || StoppedWorkReturns.originalBoxSlot(restoreSession.pending(), client.player) >= 0;
    }

    void rejectRestoreContainer() {
        // Retain the borrowed stack for a later return to a different box.
        retryPendingRestore();
        this.restoreSession.clearPending();
        this.automatedContainerId = -1;
        restoreSession.yieldToWork(currentGameTick());
    }

    /**
     * Restore to the original inner slot first, then matching partial stacks, then empty slots.
     */
    public void onContainerOpen(int containerId) {
        // The first complete owned-menu snapshot includes all player slots after earlier inventory clicks.
        if (playerSlotsPredicted && client.player != null) {
            OrderedStorageTracking.reconcile(trackedItems, client.player, true);
            playerSlotsPredicted = false;
        }
        if (isWaitingForRestoreContainer()) this.automatedContainerId = containerId;
    }

    public void restorePendingItem() {
        if (!this.isWaitingForRestoreContainer() || client.player == null || client.gameMode == null) {
            return;
        }
        LocalPlayer player = client.player;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu.equals(player.inventoryMenu) || menu.containerId != automatedContainerId || !menu.getCarried().isEmpty()) {
            return;
        }

        OrderedStorageEntry statistics = this.restoreSession.pending();
        this.restoreSession.stopContainerWait();
        if (policy.shouldKeep(player, statistics, currentGameTick(), blockedPrintWithdrawal)
                || OrderedStoragePolicy.wouldReturnPrintReserve(player, statistics, idleBatch)) {
            this.restoreSession.clearPending();
            this.stoppedOpening = false;
            if (containerSession.ownsCurrentMenu()) player.closeContainer();
            restoreSession.yieldToWork(currentGameTick());
            return;
        }
        openOrigin = OrderedStorageOrigin.beginOwnedReturn(statistics, containerSession, player, menu);
        if (stoppedOpening && openOrigin == null) {
            rejectRestoreContainer();
            if (containerSession.ownsCurrentMenu()) player.closeContainer();
            return;
        }
        stoppedOpening = false;
        returnStack(menu, statistics);
    }

    private void returnStack(AbstractContainerMenu menu, OrderedStorageEntry statistics) {
        LocalPlayer player = client.player;
        if (this.blockedPrintWithdrawal && openOrigin != null && Configs.Core.WORK_SWITCH.getBooleanValue()
                && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() && !policy.neededItems.get().isEmpty()) {
            var batch = openOrigin.pressureBatch(statistics, trackedItems, player, menu, currentGameTick(),
                    OrderedStoragePolicy.RECENT_USE_PROTECTION_TICKS, OrderedStoragePolicy.batchDemand(policy.neededItems.get(), true));
            if (drain.startPressureBatch(client, menu, batch)) return;
        }
        int playerMenuSlot = !Configs.Core.WORK_SWITCH.getBooleanValue()
                ? stopped.sourceSlot(statistics, player, menu)
                : OrderedStorageStacks.findPlayerInventoryMenuSlot(menu, statistics);
        var result = drain.startReturn(client, menu, playerMenuSlot, statistics, openOrigin);
        if (result == OrderedStorageDrain.Start.READY) return;
        if (result == OrderedStorageDrain.Start.SOURCE_CHANGED) failPendingRestore();
        else retryPendingRestore();
        player.closeContainer();
    }

    public void tick() {
        if (this.drain.active()) {
            this.drain.tick(client);
            if (!this.drain.active()) finishDrain();
            return;
        }
        if (!this.restoreSession.tickContainerTimeout()) {
            return;
        }
        retryPendingRestore();
        containerSession.recoverFailedReturn(client.player);
    }

    public void reset() {
        playerSlotsPredicted = false;
        stopped.reset();
        stoppedOpening = false;
        this.drain.cancel();
        this.openOrigin = null;
        this.automatedContainerId = -1;
        this.trackedItems.clear();
        this.restoreSession.reset();
        this.offhand.reset();
    }

    private void finishDrain() {
        var batch = drain.takeConfirmedReturns();
        if (batch != null) {
            trackedItems.removeAll(batch);
            if (!drain.restored()) {
                openOrigin = null;
                restoreSession.clearPending();
                restoreSession.yieldToWork(currentGameTick());
                return;
            }
        }
        if (offhand.finish(client.player, drain, restoreSession, stopped)) {
            restoreSession.yieldToWork(currentGameTick());
            return;
        }
        if (!drain.restored()) {
            openOrigin = null;
            failPendingRestore();
            return;
        }

        var completed = restoreSession.clearPending();
        trackedItems.remove(completed);
        if (completed != null) containerSession.recordConfirmedWrite(completed.shulkerInventoryMenuSlot);
        var player = client.player;
        boolean pressure = OrderedStoragePolicy.finishPressureReturn(restoreSession, player);
        var menu = player.containerMenu;
        if (completed != null && openOrigin != null && containerSession.ownsCurrentMenu()
                && openOrigin.confirmReturn(player, menu)) {
            boolean afterStop = returnsAfterStop();
            boolean workingBatch = this.blockedPrintWithdrawal && Configs.Core.WORK_SWITCH.getBooleanValue()
                    && ConfigUtils.isPrintMode() && returnsEnabled() && !policy.neededItems.get().isEmpty();
            if (workingBatch || (!pressure || idleBatch || afterStop) && canContinueIdleReturn()) {
                var next = openOrigin.nextReturn(trackedItems, player, menu, currentGameTick(), afterStop ? 0 : OrderedStoragePolicy.RECENT_USE_PROTECTION_TICKS,
                        OrderedStoragePolicy.batchDemand(policy.neededItems.get(), workingBatch), !workingBatch);
                if (next != null) {
                    restoreSession.schedule(next);
                    returnStack(menu, next);
                    return;
                }
            }
        }
        openOrigin = null;
        restoreSession.yieldToWork(currentGameTick());
        player.closeContainer();
    }

    private boolean canContinueIdleReturn() {
        var runtime = RuntimeAccess.currentOrNull();
        return !trackedItems.isEmpty() && returnsEnabled()
                && policy.neededItems.get().isEmpty() && (runtime == null || !runtime.hasPendingMaterialRequest())
                && (returnsAfterStop() ? this.stopped.canOpen(client)
                                      : currentGameTick() - restoreSession.lastActivityTick() >= IDLE_RESTORE_DELAY_TICKS)
                && !deferUnopenedRestoreForBedrock();
    }

    private long currentGameTick() {
        return client.level == null ? 0L : client.level.getGameTime();
    }

    private boolean resumePendingRestore(LocalPlayer player) {
        if (idleBatch && restoreSession.hasPending() && !restoreSession.isWaitingForContainer() && !drain.active()
                && OrderedStoragePolicy.movingPrint(player)) {
            // The stack stays tracked. A submitted open or return still owns its transaction.
            restoreSession.clearPending();
            return false;
        }
        return this.restoreSession.resumePending(this::openPendingShulker);
    }

    private boolean scheduleRestore(LocalPlayer player, long currentTick, boolean allowRecentlyUsed,
                                    boolean allowCurrentMainHand, boolean blockedPrint) {
        if (resumePendingRestore(player)) return true;
        var requests = policy.neededItems.get();
        var local = blockedPrint ? OrderedStoragePolicy.movingDemand(requests) : null;
        var candidates = containerSession.availableReturns(player, trackedItems);
        if (!policy.scheduleCandidate(player, candidates, requests, local, currentTick,
                allowRecentlyUsed, allowCurrentMainHand)) return false;
        idleBatch = allowCurrentMainHand;
        this.blockedPrintWithdrawal = blockedPrint;
        openPendingShulker();
        return this.restoreSession.hasPending();
    }

    private void openPendingShulker() {
        LocalPlayer player = client.player;
        OrderedStorageEntry pendingRestore = this.restoreSession.pending();
        if (!containerSession.readyToOpenReturn(client, restoreSession)) return;
        boolean afterStop = !Configs.Core.WORK_SWITCH.getBooleanValue();
        if (afterStop && !returnsAfterStop()) return;
        if (policy.shouldKeep(player, pendingRestore, currentGameTick(), blockedPrintWithdrawal)) {
            this.restoreSession.clearPending();
            return;
        }
        if (!afterStop) OrderedStorageTracking.reconcile(this.trackedItems, player, !playerSlotsPredicted);
        if (!this.trackedItems.contains(pendingRestore)) {
            this.restoreSession.clearPending();
            return;
        }

        if (offhand.handles(pendingRestore)) {
            if (!offhand.start(client, pendingRestore, drain)) restoreSession.clearPending();
            return;
        }

        switch (containerSession.openForReturn(player, pendingRestore, afterStop)) {
            case NO_BOX -> { failPendingRestore(); return; }
            case RETRY -> { retryPendingRestore(); return; }
            case OPENED -> stoppedOpening = afterStop;
        }
        this.restoreSession.beginContainerWait(RESTORE_TIMEOUT_TICKS);
    }

    private void failPendingRestore() {
        trackedItems.remove(restoreSession.clearPending());
        restoreSession.yieldToWork(currentGameTick());
        MessageUtils.setOverlayMessage(I18n.INVENTORY_RESTORE_FAILED.getName(), false);
    }

    private void retryPendingRestore() {
        stoppedOpening = false;
        OrderedStorageEntry pendingRestore = this.restoreSession.pending();
        if (pendingRestore != null && pendingRestore.shulkerInventoryMenuSlot >= 0) {
            pendingRestore.attemptedShulkerMenuSlots.add(pendingRestore.shulkerInventoryMenuSlot);
        }
        this.restoreSession.stopContainerWait();
    }

}
