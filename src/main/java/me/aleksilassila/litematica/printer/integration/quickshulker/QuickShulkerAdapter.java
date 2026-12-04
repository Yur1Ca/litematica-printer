package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.utils.mods.ShulkerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.Set;


/** Public adapter around the Quick Shulker request and ordered-restore controllers. */
public final class QuickShulkerAdapter implements InventoryProvider, RuntimeComponent {
    private static final String LEASE_OWNER = "quick_shulker";
    private final ActionPort actionBroker;
    private final QuickShulkerRequestController requests;
    private final OrderedStorageController orderedStorage;
    private boolean resourcesAcquired;
    private long attemptedToken;
    private boolean externalRequestActive;

    public QuickShulkerAdapter(ActionPort actionBroker) {
        this.actionBroker = actionBroker;
        this.requests = new QuickShulkerRequestController(Minecraft.getInstance());
        this.orderedStorage = this.requests.orderedStorage();
    }

    @Override
    public String id() {
        return "quick_shulker";
    }

    @Override
    public boolean supportsCarriedBoxFallback() { return true; }

    @Override
    public boolean supports(MaterialRequest request) {
        return true;
    }

    OrderedStorageController orderedStorage() { return this.orderedStorage; }

    /** Consumes the print requests whose source was found but had no usable destination. */
    public Set<Item> takePrintSpaceWaits() {
        return this.requests.takePrintSpaceWaits();
    }

    public boolean protectsStoredCounterpart(Item item) {
        return this.orderedStorage.protectsStoredCounterpart(item);
    }

    @Override
    public long pendingTimeoutTicks() {
        // Batched clicks already went to the server and own a bounded, real-time confirmation fence.
        if (this.requests.waitingForPrintBatch()) return Long.MAX_VALUE;
        // Open, clear an occupied hotbar slot, extract, plus cancellation/recovery margin.
        return 160L;
    }

    @Override
    public MaterialReservation request(MaterialRequest request) {
        if (!Configs.Core.WORK_SWITCH.getBooleanValue()
                && !(this.externalRequestActive && request.source() == MaterialRequest.Source.PICK_BLOCK)) {
            return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
        }
        if (this.needsInventoryCleanup()) {
            return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
        }
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
        }
        if (!this.acquireResources()) {
            return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
        }
        this.requests.requestItems(request);
        this.attemptedToken = request.token();
        // Resolve the queued lookup immediately. A non-empty requested-item set only means that
        // we still need to search the carried shulker boxes; it does not mean that an inventory
        // operation has actually started. Treating that transient set as PENDING makes one absent
        // material hold MAIN_HAND/INVENTORY until the next tick, so printing never reaches the
        // other schematic targets that the player does carry.
        boolean operationStarted = this.requests.switchItem();
        if (this.requests.expiredPrint(request.token())) {
            this.synchronizeResources();
            return new MaterialReservation(request.token(), MaterialReservation.State.CANCELLED);
        }
        MaterialReservation.State state = operationStarted && this.requests.hasPendingSwitchRequest()
                ? MaterialReservation.State.PENDING : MaterialReservation.State.UNAVAILABLE;
        this.synchronizeResources();
        return new MaterialReservation(request.token(), state);
    }

    @Override
    public MaterialReservation status(MaterialRequest request) {
        if (this.requests.expiredPrint(request.token())) {
            this.synchronizeResources();
            return new MaterialReservation(request.token(), MaterialReservation.State.CANCELLED);
        }
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            this.reset();
            return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
        }
        if (this.requests.hasPendingSwitchRequest()) {
            return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
        }
        Item availableItem = request.findAvailableItem(Minecraft.getInstance().player);
        if (availableItem != null) {
            this.releaseResources();
            return MaterialReservation.available(request, availableItem);
        }
        if (!this.resourcesAcquired && this.attemptedToken != request.token()) {
            return this.request(request);
        }
        this.releaseResources();
        return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
    }

    public boolean switchItem() {
        return this.requests.switchItem();
    }

    @Override
    public boolean guardUnopenedPrint(MaterialRequest request, java.util.function.BooleanSupplier stillReachable) {
        return this.requests.guardUnopenedPrint(request, stillReachable);
    }

    @Override
    public boolean blocksPrinterWhilePending() {
        return !this.requests.waitingForOpenCooldown();
    }

    public boolean hasPendingRequest() {
        return Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && this.requests.hasPendingSwitchRequest();
    }

    public boolean isOpenHandler() {
        return Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && this.requests.isOpenHandler();
    }

    public boolean shouldPause() {
        return this.requests.shouldPauseForSwitchRequest();
    }

    public boolean shouldSuppressContainerScreen(net.minecraft.client.gui.screens.Screen screen) {
        return this.requests.shouldSuppressContainerScreen(screen);
    }

    public boolean shouldSuppressContainerScreen(int containerId) {
        return this.requests.shouldSuppressContainerScreen(containerId);
    }

    public void onContainerOpen(int containerId, net.minecraft.world.inventory.MenuType<?> type) {
        this.requests.onContainerOpen(containerId, type);
    }

    public void allowExternalRequest() {
        this.externalRequestActive = true;
        this.requests.setExternalRequestAllowed(true);
    }

    public void clearExternalRequestIfIdle(boolean coordinatorBusy) {
        if (this.externalRequestActive && !coordinatorBusy && !this.requests.hasPendingSwitchRequest()) {
            this.externalRequestActive = false;
            this.requests.setExternalRequestAllowed(false);
        }
    }

    @Override
    public void tick() {
        if (Configs.Core.WORK_SWITCH.getBooleanValue()) this.orderedStorage.endStoppedReturns();
        this.orderedStorage.deferUnopenedRestoreForBedrock();
        if (this.needsInventoryCleanup()) {
            if (!this.acquireResources()) return;
            this.cancelDisabledDrain();
            this.requests.tickCancellation();
            this.orderedStorage.tick();
            this.resumePrintAfterReturn();
            this.synchronizeResources();
            return;
        }
        boolean extracting = Configs.Core.WORK_SWITCH.getBooleanValue() || this.externalRequestActive;
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue()
                || (!extracting && !this.orderedStorage.returnsAfterStop())) {
            this.reset();
            return;
        }
        // Maintenance must acquire the same lease before it can send a container click.
        if (!this.acquireResources()) return;
        this.requests.tick();
        if (extracting) this.requests.switchItem();
        this.synchronizeResources();
    }

    public void onSlotUpdate(int containerId, int slot, net.minecraft.world.item.ItemStack stack) {
        this.requests.onSlotUpdate(containerId, slot, stack);
        if (this.prepareConfirmationAdvance()) this.requests.completeTransfer();
        this.synchronizeResources();
    }

    public void onInventoryContent(int containerId, java.util.List<net.minecraft.world.item.ItemStack> items,
                                   net.minecraft.world.item.ItemStack carried) {
        // Observe both ends before advancing. This snapshot cannot acknowledge the next click.
        this.requests.observeTransferSnapshot(containerId, items, carried);
        this.requests.observePlayerInventorySnapshot(containerId, items.size());
        this.cancelDisabledDrain();
        if (this.orderedStorage.onInventoryContent(containerId, items, carried)) {
            this.resumePrintAfterReturn();
            this.synchronizeResources();
            return;
        }
        if (this.requests.isCancelling()) {
            this.requests.finishCancellation(containerId, items, carried);
            this.synchronizeResources();
            return;
        }
        if (this.orderedStorage.isWaitingForRestoreContainer() && !this.orderedStorage.returnsEnabled()) {
            this.reset();
            return;
        }
        if (this.prepareConfirmationAdvance()) {
            this.requests.completeTransfer();
            if (this.requests.confirmContainer(containerId, items, carried)) {
                if (this.requests.isOpenHandler()) this.requests.switchInv();
                if (this.orderedStorage.isWaitingForRestoreContainer()) this.orderedStorage.restorePendingItem();
            }
        }
        this.synchronizeResources();
    }

    /** The ordered server marker can arrive between ticks, after the full contents packet. */
    public void onInventorySynchronized() {
        if (this.orderedStorage.waitingForBatchReceipt()) {
            this.orderedStorage.tick();
            this.resumePrintAfterReturn();
        } else if (this.requests.waitingForPrintBatch()) {
            if (this.prepareConfirmationAdvance()) this.requests.completeTransfer();
        } else return;
        this.synchronizeResources();
    }

    private void resumePrintAfterReturn() {
        if (!this.orderedStorage.hasPendingRestore() && this.requests.awaitingPrintSpace()
                && Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && !this.requests.isCancelling() && !ShulkerUtils.isRecovering()) {
            this.requests.switchItem();
        }
    }

    private boolean prepareConfirmationAdvance() {
        if (this.needsInventoryCleanup()) {
            this.cancelDisabledDrain();
            this.requests.tickCancellation();
            return false;
        }
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue()
                || (!Configs.Core.WORK_SWITCH.getBooleanValue() && !this.externalRequestActive
                && !this.orderedStorage.returnsAfterStop())) {
            this.reset();
            return false;
        }
        return this.requests.hasPendingSwitchRequest() && this.acquireResources();
    }

    private void cancelDisabledDrain() {
        if (!this.orderedStorage.returnsEnabled()) this.orderedStorage.cancelDrain();
    }

    private boolean needsInventoryCleanup() {
        return this.requests.isCancelling() || this.orderedStorage.isDraining() || ShulkerUtils.isRecovering();
    }

    public void onMainHandUse(LocalPlayer player, boolean usedStack) {
        this.orderedStorage.onMainHandUse(player, usedStack);
    }

    public void onPrinterInventorySwap(int source, ItemStack previousSource, int hand, ItemStack previousHand) {
        this.orderedStorage.onPrinterInventorySwap(source, previousSource, hand, previousHand);
    }

    @Override
    public void reset() {
        // The coordinator also resets its providers after the runtime delivers a stop event.
        // Cancel production requests there without interrupting already-authorized returns.
        if (this.orderedStorage.returnsAfterStop()
                && (this.orderedStorage.hasTrackedReturns() || this.orderedStorage.hasPendingRestore()
                || this.requests.hasUnsettledWithdrawal())) {
            this.requests.stopProductionForReturns();
        } else {
            this.orderedStorage.reset();
            this.requests.resetRuntime();
        }
        this.attemptedToken = 0L;
        this.externalRequestActive = false;
        this.synchronizeResources();
    }

    @Override
    public void onEpochChanged(RuntimeEvent.EpochChanged event) {
        // The action broker has discarded its leases at this epoch boundary.
        this.resourcesAcquired = false;
        if ("work_switch_off".equals(event.reason()) && !Configs.Core.WORK_SWITCH.getBooleanValue()) {
            this.requests.cancelPendingWorkOpen();
            boolean canSyncPlayerMenu = !this.requests.isOpenHandler() && !this.needsInventoryCleanup();
            this.orderedStorage.beginStoppedReturns(this.requests.hasUnsettledWithdrawal(), canSyncPlayerMenu,
                    this.requests::playerStackBeforeWithdrawal);
        } else {
            this.orderedStorage.endStoppedReturns();
        }
        if ("client_scope_changed".equals(event.reason()) || "disconnect".equals(event.reason())
                || "local_player_init".equals(event.reason())) {
            this.orderedStorage.discardForClientScopeChange();
            this.requests.discardForClientScopeChange();
        }
        ShulkerUtils.onRuntimeReset(event.reason());
        this.reset();
    }

    private void synchronizeResources() {
        boolean busy = this.requests.hasPendingSwitchRequest() && !this.requests.waitingForOpenCooldown()
                || this.requests.isOpenHandler()
                || this.orderedStorage.hasPendingRestore();
        if (busy) {
            this.acquireResources();
        } else {
            this.releaseResources();
        }
    }

    private boolean acquireResources() {
        if (this.resourcesAcquired) return true;
        this.resourcesAcquired = this.actionBroker.tryAcquire(
                LEASE_OWNER,
                java.util.EnumSet.of(ResourceLease.MAIN_HAND, ResourceLease.INVENTORY, ResourceLease.CONTAINER),
                0L
        );
        return this.resourcesAcquired;
    }

    private void releaseResources() {
        if (this.resourcesAcquired) {
            this.actionBroker.releaseOwner(LEASE_OWNER);
            this.resourcesAcquired = false;
        }
    }

}
