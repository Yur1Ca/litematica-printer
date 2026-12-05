package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.ShulkerUtils;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

public final class QuickShulkerRequestController {

    private final Minecraft client;
    private final OrderedStorageController orderedStorage;
    private final QuickShulkerContainerSession containerSession = new QuickShulkerContainerSession();
    private final CarriedShulkerStock carriedStock = new CarriedShulkerStock();
    private int shulkerCooldown = 0;
    private int openHandlerTimeout = 0;
    private static final int OPEN_HANDLER_MAX_TIMEOUT_TICKS = 40;
    private final LongSupplier nanoTime = System::nanoTime;
    private PendingOpen pendingOpen;

    private record PendingOpen(LocalPlayer player, ClientLevel level, ClientPacketListener connection,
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

    private final HashSet<Item> lastNeedItemList = new LinkedHashSet<>();
    private final Set<Item> printSpaceWaits = new HashSet<>();
    private boolean isOpenHandler;
    private boolean waitingForOpenCooldown;
    private boolean recheckAfterReturn;
    private boolean emptyShulkerOnly;
    private MaterialRequest materialRequest;
    private java.util.function.BooleanSupplier deferredPrintTarget;
    private long expiredPrintToken;
    private long supplyReturnToken;
    private boolean ordinaryPrint;
    private PrintShulkerBatch printBatch;
    private boolean stoppingPrintBatch;
    private boolean openingForSupplyReturn;
    private boolean useSeparateReturn;
    private boolean externalRequestAllowed;
    private int shulkerInventoryMenuSlot = -1;
    private int reservedSourceSlots;
    private int firstSourceSlot;
    private int automatedContainerId = -1;
    private final ConfirmedInventorySwap transfer = new ConfirmedInventorySwap();
    private final InventorySyncDrain cancellation = new InventorySyncDrain();
    private AbstractContainerMenu transferMenu;
    private Object transferConnection;
    private MaterialRequest.Source transferSource;
    private boolean clearingHotbar;
    private int targetHotbarSlot = -1;
    private int movedInventorySlot = -1;
    private int extractionSlot = -1;
    private ItemStack extractedStack = ItemStack.EMPTY;
    private OrderedStorageEntry storedCounterpart;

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
        // A return and an extraction share the menu session, including the wait for the first reply.
        if (this.cancellation.active()) return true;
        if (this.orderedStorage.isWaitingForRestoreContainer() || this.orderedStorage.isDraining()) {
            if (this.awaitingPrintSpace()) this.recheckAfterReturn = true;
            return true;
        }
        if (!this.lastNeedItemList.isEmpty() && !this.isOpenHandler) {
            LocalPlayer player = client.player;
            if (player == null) {
                clearSwitchRequest();
                return false;
            }
            AbstractContainerMenu sc = player.containerMenu;
            if (!sc.equals(player.inventoryMenu)) return true;
            if (this.waitingForOpenCooldown || this.recheckAfterReturn) {
                if (this.recheckAfterReturn && this.orderedStorage.hasPendingRestore()) return true;
                var runtime = RuntimeAccess.currentOrNull();
                var switchGuard = runtime == null ? null : runtime.inventorySwitchGuard();
                if (!sc.getCarried().isEmpty() || switchGuard != null && switchGuard.isWaiting()) return true;
                // A conflicted prediction cannot satisfy a queued request. Keep the existing withdrawal path.
                boolean canUseStock = !this.recheckAfterReturn || switchGuard == null || !switchGuard.printInventory().isConflicted();
                this.waitingForOpenCooldown = false;
                this.recheckAfterReturn = false;
                if (canUseStock && this.materialRequest != null && this.materialRequest.findAvailableItem(player) != null) {
                    clearSwitchRequest();
                    return false;
                }
            }
            if (Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                    && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                    && !this.isPrintWithdrawal()
                    && this.orderedStorage.tryRestoreForInventoryPressure()) {
                return true;
            }

            if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
                if (this.deferredPrintTarget != null && this.materialRequest != null && !this.deferredPrintTarget.getAsBoolean()) {
                    this.expiredPrintToken = this.materialRequest.token();
                } else if (this.openShulker(this.lastNeedItemList)) {
                    return true;
                }
            }
            clearSwitchRequest();
        }
        return false;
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
        if (expirePendingOpen()) return;
        if (this.isOpenHandler || this.orderedStorage.isWaitingForRestoreContainer()) {
            this.containerSession.opened(containerId, type);
        }
    }

    public boolean confirmContainer(int containerId, java.util.List<ItemStack> items, ItemStack carried) {
        if (expirePendingOpen()) return false;
        if (!this.isOpenHandler && !this.orderedStorage.isWaitingForRestoreContainer()) return false;
        if (client == null || client.player == null || client.player.containerMenu == client.player.inventoryMenu
                || client.player.containerMenu.containerId != containerId || !this.containerSession.candidateStillCurrent()) return false;
        if (this.containerSession.owns(containerId)) return this.containerSession.ownsCurrentMenu();
        if (!this.containerSession.isCandidate(containerId)) return false;
        if (!this.orderedStorage.canConfirmRestoreOpening() || !this.containerSession.confirm(containerId, items, carried)) {
            if (PrinterDebug.BOX_REJECTED.sample()) PrinterDebug.log("box open rejected menu={} reason=contents_mismatch", containerId);
            // This is not our container: do not hide it, click it, close it or discard cursor ownership.
            if (this.orderedStorage.isWaitingForRestoreContainer()) {
                this.orderedStorage.rejectRestoreContainer();
                this.automatedContainerId = -1;
                ModLoadUtils.closeScreen = 0;
                this.containerSession.reset();
            } else {
                clearSwitchRequest();
            }
            ShulkerUtils.recoverFailedOpen();
            return false;
        }
        this.containerSession.bindOwnedMenu(client);
        if (this.pendingOpen != null) this.transferSource = this.pendingOpen.source();
        this.pendingOpen = null;
        this.automatedContainerId = containerId;
        this.orderedStorage.onContainerOpen(containerId);
        ShulkerUtils.clearOpenAttempt();
        ModLoadUtils.closeScreen = 0;
        if (PrinterDebug.BOX_READY.sample()) PrinterDebug.log("box open confirmed menu={}", containerId);
        // Only hide the screen after the server contents identify the expected box.
        // Removing this screen does not send a container-close packet (unlike onClose()).
        //#if MC > 260100
        //$$ var screen = client.gui.screen();
        //#else
        var screen = client.screen;
        //#endif
        if (screen instanceof AbstractContainerScreen<?> container
                && client.player != null && container.getMenu() == client.player.containerMenu
                && container.getMenu().containerId == containerId) {
            //#if MC > 260100
            //$$ client.gui.setScreen(null);
            //#else
            client.setScreen(null);
            //#endif
        }
        return true;
    }

    public boolean shouldSuppressContainerScreen(Screen screen) {
        this.containerSession.screenChanging(screen);
        if (!(screen instanceof AbstractContainerScreen<?> container)) return false;
        if (expirePendingOpen()) return false;
        return activeContainerScreen() && client.player.containerMenu == container.getMenu()
                && (this.containerSession.ownsCurrentMenu() || this.containerSession.defer(client, container));
    }

    public boolean shouldSuppressContainerScreen(int containerId) {
        return activeContainerScreen() && this.containerSession.owns(containerId) && this.containerSession.ownsCurrentMenu();
    }

    private boolean activeContainerScreen() {
        LocalPlayer player = client == null ? null : client.player;
        return (Configs.Core.WORK_SWITCH.getBooleanValue() || this.externalRequestAllowed || closingPendingOpen()
                || this.orderedStorage.returnsAfterStop() && this.orderedStorage.isWaitingForRestoreContainer())
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && player != null && player.containerMenu != player.inventoryMenu
                && (this.isOpenHandler || this.orderedStorage.isWaitingForRestoreContainer());
    }

    public void setExternalRequestAllowed(boolean allowed) {
        this.externalRequestAllowed = allowed;
    }

    private MaterialRequest.Source requestSource() {
        if (this.materialRequest != null) return this.materialRequest.source();
        // Old item-only callers have no typed request. Capture their permission at dispatch.
        return this.externalRequestAllowed ? MaterialRequest.Source.PICK_BLOCK : MaterialRequest.Source.OTHER;
    }

    boolean hasUnsettledWithdrawal() {
        return this.printBatch != null || this.transfer.active() && isTransferScopeCurrent()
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

    private boolean closingPendingOpen() { return this.pendingOpen != null && this.pendingOpen.closeOnly(); }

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
            expirePendingOpen();
            return;
        }
        if (this.stoppingPrintBatch) {
            completePrintBatch();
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
            if (close && this.orderedStorage.returnsEnabled() && isTransferScopeCurrent()
                    && this.transfer.confirmed() && menu.getCarried().isEmpty()
                    && this.containerSession.ownsCurrentMenu()) {
                if (this.clearingHotbar) this.orderedStorage.moveTrackedItem(targetHotbarSlot, movedInventorySlot);
                else finishWithdrawal(true);
            }
            clearSwitchRequest();
            this.orderedStorage.finishStoppedWithdrawal();
        }
        this.cancellation.reset();
        if (close) client.player.closeContainer();
        return true;
    }

    public void switchInv() {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null || transfer.active() || printBatch != null) return;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu || menu.containerId != automatedContainerId
                || !menu.getCarried().isEmpty()) return;
        int containerSlots = Math.min(27, menu.slots.size());
        // Requests may gain alternatives while opening. Preserve menu order for those requests.
        var counterpart = this.storedCounterpart;
        int first = counterpart != null || lastNeedItemList.size() == 1 ? firstSourceSlot : 0;
        TargetChoice choice = null;
        int candidates = counterpart == null ? containerSlots : Math.min(1, containerSlots);
        for (int offset = 0; offset < candidates; offset++) {
            int source = (first + offset) % containerSlots;
            Slot slot = menu.slots.get(source);
            if (slot.container == player.getInventory() || !lastNeedItemList.contains(slot.getItem().getItem())
                    || !acceptsStoredStack(slot.getItem())) continue;
            if (counterpart == null && (reservedSourceSlots & (1 << source)) != 0) continue;
            if (counterpart != null && (!mayRetrieveStoredCounterpart() || !containerSession.ownsCurrentMenu()
                    || !orderedStorage.tracks(counterpart) || !ItemStack.matches(counterpart.displaced, slot.getItem())
                    || !counterpart.origin.matchesOpenContents(menu)
                    || !counterpart.acceptsRemainder(player.getInventory().getItem(counterpart.playerInventorySlot)))) break;
            if (choice == null) choice = selectTarget(menu, shulkerInventoryMenuSlot, List.of(), counterpart != null);
            if (choice == TargetChoice.NO_SPACE && openingForSupplyReturn && ordinaryPrint && !externalRequestAllowed
                    && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() && containerSession.ownsCurrentMenu()) {
                var runtime = RuntimeAccess.currentOrNull();
                var print = runtime == null || runtime.modules() == null ? null : runtime.modules().print();
                var upcoming = print == null ? List.<Item>of() : print.upcomingOrdinaryMaterials();
                var returns = sourceReturns(shulkerInventoryMenuSlot, containerSession.sourceBox(),
                        menu.slots.subList(0, 27).stream().map(s -> s.getItem()).toList(), upcoming);
                var working = selectTarget(menu, shulkerInventoryMenuSlot, returns);
                if (working != null && working != TargetChoice.NO_SPACE) {
                    printBatch = PrintShulkerBatch.start(client, menu, () -> upcoming, printReserveCount(), source, working.target(),
                            reservedSourceSlots, boxInventorySlot(), -1, true, () -> returns, () -> batchHands(menu),
                            print == null ? null : () -> print.additionalMaterialsInOpenBox(true));
                    if (printBatch != null) {
                        var inventoryGuard = runtime == null ? null : runtime.inventorySwitchGuard();
                        if (inventoryGuard != null) printBatch.transaction.watchPrintInventoryConflict(inventoryGuard.printInventory());
                        targetHotbarSlot = working.hotbar();
                        return;
                    }
                }
            }
            if (choice == null || choice == TargetChoice.NO_SPACE) break;
            Slot target = menu.slots.get(choice.target());
            if (!slot.mayPickup(player) || !target.mayPlace(slot.getItem())
                    || target.getMaxStackSize(slot.getItem()) < slot.getItem().getCount()) continue;
            if (choice.parkingSlot() < 0 && !target.getItem().isEmpty()
                    && (!target.mayPickup(player) || !slot.mayPlace(target.getItem())
                    || slot.getMaxStackSize(target.getItem()) < target.getItem().getCount())) continue;
            targetHotbarSlot = choice.hotbar();
            if (choice.parkingSlot() >= 0) {
                Slot parking = menu.slots.get(choice.parkingSlot());
                if (!target.mayPickup(player) || !parking.mayPlace(target.getItem())
                        || parking.getMaxStackSize(target.getItem()) < target.getItem().getCount()
                        || !parking.getItem().isEmpty() && (!parking.mayPickup(player)
                            || !target.mayPlace(parking.getItem())
                            || target.getMaxStackSize(parking.getItem()) < parking.getItem().getCount()
                            || !slot.mayPlace(parking.getItem())
                            || slot.getMaxStackSize(parking.getItem()) < parking.getItem().getCount())) continue;
                if (counterpart == null && parking.getItem().isEmpty() && startPrintBatch(menu, source, choice)) return;
                clearingHotbar = true;
                movedInventorySlot = parking.getContainerSlot();
                beginSwap(menu, choice.parkingSlot(), choice.target(), choice.hotbar());
                return;
            }
            clearingHotbar = false;
            extractionSlot = source;
            extractedStack = slot.getItem().copy();
            if (counterpart == null && target.getItem().isEmpty() && startPrintBatch(menu, source, choice)) return;
            beginSwap(menu, source, choice.target(), choice.hotbar());
            return;
        }
        if (openingForSupplyReturn && ordinaryPrint) {
            // The server menu can differ from the pre-open snapshot. Retain the request but
            // fall back to the ordinary pressure-return path instead of opening this box again.
            closeAutomatedContainer();
            containerSession.reset();
            automatedContainerId = -1;
            openHandlerTimeout = 0;
            isOpenHandler = false;
            openingForSupplyReturn = false;
            useSeparateReturn = true;
            ModLoadUtils.closeScreen = 0;
        } else {
            closeAutomatedContainer();
            clearSwitchRequest();
        }
    }

    private boolean startPrintBatch(AbstractContainerMenu menu, int source, TargetChoice choice) {
        if (!ordinaryPrint || materialRequest == null || externalRequestAllowed || !containerSession.ownsCurrentMenu()
                || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        var print = runtime == null || runtime.modules() == null ? null : runtime.modules().print();
        if (print == null) return false;
        printBatch = PrintShulkerBatch.start(client, menu, print::upcomingOrdinaryMaterials, printReserveCount(), source, choice.target(),
                reservedSourceSlots, boxInventorySlot(), choice.parkingSlot(), false, List::of,
                () -> batchHands(menu), print::additionalMaterialsInOpenBox);
        if (printBatch == null) return false;
        var inventoryGuard = runtime.inventorySwitchGuard();
        if (inventoryGuard != null) printBatch.transaction.watchPrintInventoryConflict(inventoryGuard.printInventory());
        targetHotbarSlot = choice.hotbar();
        return true;
    }

    private int boxInventorySlot() {
        return client.player.inventoryMenu.getSlot(shulkerInventoryMenuSlot).getContainerSlot();
    }

    private List<Integer> batchHands(AbstractContainerMenu menu) {
        var slots = new java.util.ArrayList<Integer>();
        var inventory = client.player.getInventory();
        for (int index : InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS()) {
            if (index >= 0 && index < 9 && QuickShulkerSupport.isSafeHotbarTarget(index, shulkerInventoryMenuSlot, inventory.getItem(index))
                    && InventoryUtilsAccessor.canPickToSlot(inventory, index)) {
                menu.findSlot(inventory, index).ifPresent(slots::add);
            }
        }
        return slots;
    }

    private record TargetChoice(int hotbar, int target, int parkingSlot) {
        private static final TargetChoice NO_SPACE = new TargetChoice(-1, -1, -1);
        TargetChoice parkIn(int slot) { return new TargetChoice(hotbar, target, slot); }
    }

    private enum Exchange { SPARE, LAST_STACK, WORK_SURPLUS, PREVIOUS_WITHDRAWAL, PROTECTED }

    private TargetChoice selectTarget(AbstractContainerMenu menu, int sourceMenuSlot, List<OrderedStorageEntry> returns) {
        return selectTarget(menu, sourceMenuSlot, returns, false);
    }

    private TargetChoice selectTarget(AbstractContainerMenu menu, int sourceMenuSlot, List<OrderedStorageEntry> returns,
                                      boolean emptyDestinationOnly) {
        LocalPlayer player = client.player;
        if (player == null) return null;
        TargetChoice occupied = null;
        List<TargetChoice> fullHotbar = List.of();
        int emptyMain = -1;
        var inventory = player.getInventory();
        for (int hotbar : InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS()) {
            if (!InventoryUtilsAccessor.canPickToSlot(inventory, hotbar)) continue;
            // Validate the final destination, not a configured slot which is subsequently replaced.
            if (!QuickShulkerSupport.isSafeHotbarTarget(hotbar, sourceMenuSlot,
                    inventory.getItem(hotbar))) continue;
            int target = menu.findSlot(inventory, hotbar).orElse(-1);
            if (target < 0) continue;
            TargetChoice choice = new TargetChoice(hotbar, target, -1);
            ItemStack stack = menu.slots.get(target).getItem();
            if (stack.isEmpty()) return choice;
            for (var entry : returns) if (entry.playerInventorySlot == hotbar) return choice;
            if (occupied == null) {
                occupied = choice;
                for (int i = 9; i < 36; i++) {
                    if (i != sourceMenuSlot && inventory.getItem(i).isEmpty()) {
                        emptyMain = menu.findSlot(inventory, i).orElse(-1);
                        if (emptyMain >= 0) break;
                    }
                }
                if (emptyMain < 0 && !emptyDestinationOnly) fullHotbar = new ArrayList<>(9);
            }
            if (emptyMain < 0 && !emptyDestinationOnly) fullHotbar.add(choice);
        }
        if (occupied == null) return null;
        if (emptyMain >= 0) return occupied.parkIn(emptyMain);
        if (emptyDestinationOnly) return TargetChoice.NO_SPACE;
        // Only a full inventory can displace a personal stack. Re-evaluate demand on the open menu too.
        Set<Item> nearbyDemand = materialRequest != null && materialRequest.source() == MaterialRequest.Source.PRINT
                && !externalRequestAllowed ? OrderedStoragePolicy.movingDemand(lastNeedItemList) : null;
        TargetChoice exchange = null;
        Exchange best = Exchange.PROTECTED;
        for (var choice : fullHotbar) {
            Exchange priority = exchangePriority(player, choice.hotbar(), menu.getSlot(choice.target()).getItem(), nearbyDemand);
            if (priority.compareTo(best) < 0) {
                best = priority;
                exchange = choice;
                if (best == Exchange.SPARE) return exchange;
            }
        }
        // The sole configured working slot may hold the last piston or another pending material.
        // Preserve it in the main inventory before using that same permitted hotbar for extraction.
        for (int i = 0; best != Exchange.SPARE && i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            int index = slot.getContainerSlot();
            if (slot.container != player.getInventory() || index < 9 || index >= 36 || index == sourceMenuSlot) continue;
            ItemStack stack = slot.getItem();
            if (stack.getItem().getClass() != net.minecraft.world.item.BlockItem.class
                    || stack.getMaxStackSize() <= 1 || !stack.getComponentsPatch().isEmpty()) continue;
            Exchange priority = exchangePriority(player, index, stack, nearbyDemand);
            if (priority != Exchange.PREVIOUS_WITHDRAWAL && priority.compareTo(best) < 0) {
                best = priority;
                exchange = occupied.parkIn(i);
            }
        }
        if (exchange != null) return exchange;
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return occupied;
        return TargetChoice.NO_SPACE;
    }

    private Exchange exchangePriority(LocalPlayer player, int index, ItemStack stack, Set<Item> nearbyDemand) {
        if (VoidWarehouseTriggerItem.isTrigger(stack)) return Exchange.PROTECTED;
        if (materialRequest != null && materialRequest.isReservedPrint() && materialRequest.acceptsStack(stack)) {
            return Exchange.PROTECTED;
        }
        boolean needed = nearbyDemand != null && nearbyDemand.contains(stack.getItem()) || WorkMaterialDemand.needs(stack.getItem());
        if (orderedStorage.tracksStack(index, stack)) {
            return needed || Configs.Placement.STORE_ORDERLY.getBooleanValue()
                    ? Exchange.PROTECTED : Exchange.PREVIOUS_WITHDRAWAL;
        }
        if (!needed) return hasRemaining(player, index, stack, 1) ? Exchange.SPARE : Exchange.LAST_STACK;
        // Keep another complete working stack, including the two-piston preflight and print reserve.
        int remaining = Math.max(stack.getCount(), stack.is(net.minecraft.world.item.Items.PISTON) ? 2 : 1);
        if (Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue()
                && me.aleksilassila.litematica.printer.utils.ConfigUtils.isPrintMode()) {
            remaining = Math.max(remaining, Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() + 1);
        }
        return hasRemaining(player, index, stack, remaining) ? Exchange.WORK_SURPLUS : Exchange.PROTECTED;
    }

    private static boolean hasRemaining(LocalPlayer player, int index, ItemStack stack, int minimum) {
        for (int i = 0; i < 36; i++) {
            ItemStack other = player.getInventory().getItem(i);
            if (i != index && ItemStack.isSameItemSameComponents(stack, other)) {
                minimum -= other.getCount();
                if (minimum <= 0) return true;
            }
        }
        return false;
    }

    private boolean acceptsStoredStack(ItemStack stack) {
        if (this.materialRequest != null && this.materialRequest.requiredComponents() != null) return this.materialRequest.acceptsStack(stack);
        return !stack.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(stack) && (!this.emptyShulkerOnly
                || MaterialRequest.isEmptyShulker(stack));
    }

    private void beginSwap(AbstractContainerMenu menu, int source, int target, int hotbar) {
        this.transferMenu = menu;
        this.transferConnection = client.getConnection();
        if (this.transferSource == null) this.transferSource = requestSource();
        transfer.begin(menu.containerId, source, target,
                menu.slots.get(source).getItem(), menu.slots.get(target).getItem());
        openHandlerTimeout = OPEN_HANDLER_MAX_TIMEOUT_TICKS;
        if (PrinterDebug.BOX_SWAP.sample()) PrinterDebug.log("box swap menu={} revision={} source={} target={} hotbar={}",
                    menu.containerId, menu.getStateId(), source, target, hotbar);
        if (!clearingHotbar && shulkerInventoryMenuSlot >= 0) {
            int boxInventorySlot = client.player.inventoryMenu.getSlot(shulkerInventoryMenuSlot).getContainerSlot();
            // Vanilla broadcasts changed slots in menu order. Closing on the swap's two replies
            // would discard a later update to the carried box and leave its cached contents stale.
            if (menu.findSlot(client.player.getInventory(), boxInventorySlot).orElse(-1) > Math.max(source, target)) {
                QuickShulkerClicks.sendWithFullSync(menu, source, hotbar, ContainerInput.SWAP);
                return;
            }
        }
        QuickShulkerClicks.send(menu, source, hotbar, ContainerInput.SWAP);
    }

    public void onSlotUpdate(int containerId, int slot, ItemStack stack) {
        if (transfer.active() && isTransferScopeCurrent()) transfer.observe(containerId, slot, stack);
    }

    void observePlayerInventorySnapshot(int containerId, int size) {
        var player = client == null ? null : client.player;
        if (player != null && player.containerMenu == player.inventoryMenu
                && containerId == player.inventoryMenu.containerId && size == player.inventoryMenu.slots.size()) {
            containerSession.playerInventorySnapshot();
        }
    }

    private boolean isTransferScopeCurrent() {
        return client != null && client.player != null
                && client.player.containerMenu == this.transferMenu
                && this.transferConnection != null && client.getConnection() == this.transferConnection;
    }

    void completeTransfer() {
        if (printBatch != null) {
            completePrintBatch();
            return;
        }
        if (!transfer.confirmed() || !isTransferScopeCurrent()) return;
        LocalPlayer player = client.player;
        if (player == null || player.containerMenu.containerId != automatedContainerId
                || !player.containerMenu.getCarried().isEmpty()) return;
        transfer.reset();
        if (PrinterDebug.BOX_CONFIRMED.sample()) PrinterDebug.log("box swap confirmed menu={} clearingHotbar={}", automatedContainerId, clearingHotbar);
        if (clearingHotbar) {
            orderedStorage.moveTrackedItem(targetHotbarSlot, movedInventorySlot);
            switchInv();
            return;
        }
        finishWithdrawal(Configs.Core.WORK_SWITCH.getBooleanValue());
        me.aleksilassila.litematica.printer.utils.InventoryUtils.setSelectedSlot(player.getInventory(), targetHotbarSlot);
        // The swap is authoritative; ordered hotbar selection precedes subsequent interactions.
        me.aleksilassila.litematica.printer.utils.InventoryUtils.syncSelectedHotbarSlot();
        closeAutomatedContainer();
        clearSwitchRequest();
    }

    private void finishWithdrawal(boolean track) {
        if (storedCounterpart != null) {
            if (containerSession.ownsCurrentMenu() && orderedStorage.tracks(storedCounterpart)) {
                storedCounterpart.origin.confirmCounterpartTaken(storedCounterpart, transferMenu);
            }
        } else if (track) orderedStorage.newItem(extractedStack, containerSession.sourceBox(), extractionSlot,
                shulkerInventoryMenuSlot, targetHotbarSlot);
        containerSession.recordConfirmedWrite(shulkerInventoryMenuSlot);
    }

    void observeTransferSnapshot(int id, List<ItemStack> items, ItemStack cursor) {
        if (printBatch != null) printBatch.transaction.observe(id, items, cursor);
        else if (transfer.active() && isTransferScopeCurrent() && items.size() == transferMenu.slots.size()) {
            transfer.observe(id, items);
        }
    }

    private void completePrintBatch() {
        if (printBatch == null) return;
        var result = printBatch.transaction.result();
        if (result == ConfirmedMenuBatch.Result.WAITING) return;
        if ((result == ConfirmedMenuBatch.Result.CONFIRMED ? PrinterDebug.BOX_CONFIRMED : PrinterDebug.BOX_REJECTED).sample()) {
            PrinterDebug.log("box batch result={} boxSlot={}", result, shulkerInventoryMenuSlot);
        }
        if (result != ConfirmedMenuBatch.Result.SCOPE_LOST) {
            if (result == ConfirmedMenuBatch.Result.CONFIRMED && containerSession.ownsCurrentMenu()) {
                printBatch.transaction.reusePrintInventoryReceipt(result);
            }
            boolean delivered = printBatch.recordConfirmed(orderedStorage, containerSession.sourceBox(), shulkerInventoryMenuSlot,
                    Configs.Core.WORK_SWITCH.getBooleanValue() || orderedStorage.returnsAfterStop());
            if (result != ConfirmedMenuBatch.Result.UNCONFIRMED) containerSession.recordConfirmedWrite(shulkerInventoryMenuSlot);
            if (!delivered && materialRequest != null) expiredPrintToken = materialRequest.token();
            if (delivered && !stoppingPrintBatch && Configs.Core.WORK_SWITCH.getBooleanValue()) {
                me.aleksilassila.litematica.printer.utils.InventoryUtils.setSelectedSlot(client.player.getInventory(), targetHotbarSlot);
                me.aleksilassila.litematica.printer.utils.InventoryUtils.syncSelectedHotbarSlot();
            }
            closeAutomatedContainer();
            if (result == ConfirmedMenuBatch.Result.UNCONFIRMED && client.player.containerMenu == client.player.inventoryMenu) {
                QuickShulkerClicks.requestFullSync(client.player.inventoryMenu);
            }
        }
        orderedStorage.finishStoppedWithdrawal();
        clearSwitchRequest();
    }

    private boolean isPrintWithdrawal() {
        return this.materialRequest == null ? me.aleksilassila.litematica.printer.utils.ConfigUtils.isPrintMode()
                : this.materialRequest.source() == MaterialRequest.Source.PRINT;
    }

    private boolean mayRetrieveStoredCounterpart() {
        return !externalRequestAllowed && materialRequest != null && materialRequest.source() == MaterialRequest.Source.PRINT
                && Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue();
    }

    private List<Item> upcomingPrintMaterials() {
        var runtime = RuntimeAccess.currentOrNull();
        return runtime == null || runtime.modules() == null ? List.of() : runtime.modules().print().upcomingOrdinaryMaterials();
    }

    private static int printReserveCount() {
        return Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : 0;
    }

    private List<OrderedStorageEntry> sourceReturns(int boxSlot, ItemStack box, List<ItemStack> contents, List<Item> upcoming) {
        // Complete local demand is checked separately by pressureReturnsInSource.
        var protect = new HashSet<>(upcoming.subList(0, Math.min(upcoming.size(), 24)));
        protect.addAll(lastNeedItemList);
        return orderedStorage.pressureReturnsInSource(client.player, boxSlot, box, contents, protect);
    }

    private boolean canReturnToSupplyBox(int boxSlot, ItemStack box, List<ItemStack> contents, Item material) {
        if (useSeparateReturn || materialRequest == null || materialRequest.source() != MaterialRequest.Source.PRINT || externalRequestAllowed
                || !Configs.Placement.STORE_ORDERLY.getBooleanValue() || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime == null || runtime.modules() == null) return false;
        var print = runtime.modules().print();
        var upcoming = upcomingPrintMaterials();
        if (print.isExecutingPlacementMaterial(material)) this.supplyReturnToken = materialRequest.token();
        if (this.supplyReturnToken != materialRequest.token() && (!ordinaryPrint || upcoming.isEmpty())) return false;
        var returns = sourceReturns(boxSlot, box, contents, upcoming);
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return true;
        if (returns.isEmpty()) return false;
        var working = selectTarget(client.player.inventoryMenu, boxSlot, returns);
        return working != null && working != TargetChoice.NO_SPACE;
    }

    private boolean openShulker(HashSet<Item> items) {
        boolean waitingForBox = false;
        boolean blockedBySpace = false;
        Set<Item> blockedMaterials = null;
        for (Item item : items) {
            AbstractContainerMenu sc = client.player.inventoryMenu;
            for (int i = 9; i < sc.slots.size(); i++) {
                var slot = sc.getSlot(i);
                var stack = slot.getItem();
                if (stack.getCount() != 1) continue;
                var write = containerSession.pendingWrite(client.player, i);
                var stock = write == null ? stack : write.updated;
                // Named shulker containers remain usable with right-click providers.
                if (!CarriedShulkerStock.isShulkerBox(stack) && (!stock.has(DataComponents.CONTAINER)
                        || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().contains("shulker_box"))) continue;
                var contents = carriedStock.decodedContents(slot.getContainerSlot(), stock);
                if (contents == null || !contents.counts().containsKey(item)) continue;
                var storedItems = contents.items();
                int reserved = orderedStorage.reservedSourceSlots(i, stock, storedItems);
                int source = findRequestedSlot(storedItems, item, reserved);
                OrderedStorageEntry counterpart = null;
                if (source < 0 && reserved != 0 && mayRetrieveStoredCounterpart()) {
                    int stored = findRequestedSlot(storedItems, item, ~reserved);
                    if (stored >= 0) {
                        counterpart = orderedStorage.storedCounterpart(i, stock, storedItems, stored);
                        if (counterpart != null) source = stored;
                    }
                }
                if (source >= 0) {
                    if (write != null) {
                        waitingForBox |= write.waiting(client.player);
                        continue; // Other boxes can still satisfy this request immediately.
                    }
                    // Recheck live inventory/configuration for every external opening attempt.
                    TargetChoice choice = selectTarget(sc, i, List.of(), counterpart != null);
                    boolean full = choice == TargetChoice.NO_SPACE;
                    if (choice == null || full && (counterpart != null || !canReturnToSupplyBox(i, stock, storedItems, item))) {
                        blockedBySpace |= full && counterpart == null;
                        if (requestSource() == MaterialRequest.Source.PRINT) {
                            if (blockedMaterials == null) blockedMaterials = new HashSet<>();
                            blockedMaterials.add(item);
                        }
                        continue;
                    }
                    // Cooldown limits opening, not a pure lookup that can release missing materials.
                    if (shulkerCooldown > 0) {
                        this.waitingForOpenCooldown = this.materialRequest != null
                                && this.materialRequest.source() == MaterialRequest.Source.PRINT
                                && !this.externalRequestAllowed && !this.orderedStorage.hasPendingRestore()
                                && sc.getCarried().isEmpty();
                        return true;
                    }
                    try {
                        shulkerInventoryMenuSlot = i;
                        openingForSupplyReturn = full;
                        reservedSourceSlots = reserved;
                        firstSourceSlot = source;
                        this.storedCounterpart = counterpart;
                        if (PrinterDebug.BOX_OPEN.sample()) PrinterDebug.log("box open sourceSlot={} item={} mode={}",
                                i, item, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue());
                        this.containerSession.begin(stack, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue()
                                == me.aleksilassila.litematica.printer.enums.QuickShulkerModeType.CLICK_SLOT, storedItems);
                        var requestSource = requestSource();
                        if (!ShulkerUtils.openShulker(stack, shulkerInventoryMenuSlot)) {
                            this.containerSession.reset();
                            shulkerInventoryMenuSlot = -1;
                            continue;
                        }
                        ModLoadUtils.closeScreen++;
                        this.isOpenHandler = true;
                        if (!this.printSpaceWaits.isEmpty()) this.printSpaceWaits.remove(item);
                        if (!openingForSupplyReturn) this.deferredPrintTarget = null;
                        this.pendingOpen = PendingOpen.sent(client, this.nanoTime.getAsLong(), requestSource);
                        shulkerCooldown = Configs.Placement.QUICK_SHULKER_COOLDOWN.getIntegerValue();
                        return true;
                    } catch (Exception e) {
                        Reference.LOGGER.warn("Quick Shulker open failed at inventory slot {}", i, e);
                    }
                }
            }
        }
        if (waitingForBox) return true;
        boolean returning = blockedBySpace && Configs.Core.WORK_SWITCH.getBooleanValue()
                && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && this.isPrintWithdrawal()
                && this.orderedStorage.tryRestoreForBlockedPrintWithdrawal();
        if (returning && this.materialRequest != null && this.materialRequest.source() == MaterialRequest.Source.PRINT) {
            this.recheckAfterReturn = true;
        }
        if (!returning && blockedMaterials != null) this.printSpaceWaits.addAll(blockedMaterials);
        return returning;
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
        if (expirePendingOpen()) return;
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

    private int findRequestedSlot(List<ItemStack> contents, Item item, int reserved) {
        for (int slot = 0; slot < Math.min(27, contents.size()); slot++) {
            ItemStack stack = contents.get(slot);
            if ((reserved & (1 << slot)) == 0 && stack.is(item) && acceptsStoredStack(stack)) return slot;
        }
        return -1;
    }

    private boolean expirePendingOpen() {
        var open = this.pendingOpen;
        if (open == null) return false;
        if (client.player != open.player || client.level != open.level || client.getConnection() != open.connection) {
            discardForClientScopeChange();
            ShulkerUtils.clearOpenAttempt();
            return true;
        }
        if (this.nanoTime.getAsLong() - open.sentAt < open.waitNanos) return false;
        if (PrinterDebug.BOX_TIMEOUT.sample()) PrinterDebug.log("box timeout waiting for contents");
        this.pendingOpen = null;
        resetRuntime();
        return true;
    }

    private void clearSwitchRequest() {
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

    private void closeAutomatedContainer() {
        LocalPlayer player = this.client == null ? null : this.client.player;
        if (player != null
                && !player.containerMenu.equals(player.inventoryMenu)
                && player.containerMenu.getCarried().isEmpty()
                && this.containerSession.ownsCurrentMenu()) {
            player.closeContainer();
        }
    }
}
