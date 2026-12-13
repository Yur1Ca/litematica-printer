package me.aleksilassila.litematica.printer.integration.quickshulker;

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
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.List;
import java.util.Map;

public final class QuickShulkerRequestController {

    private final Minecraft client;
    private final OrderedStorageController orderedStorage;
    private final QuickShulkerContainerSession containerSession = new QuickShulkerContainerSession();
    private int shulkerCooldown = 0;
    private int openHandlerTimeout = 0;
    private static final int OPEN_HANDLER_TIMEOUT_TICKS = 10;
    private static final int OPEN_HANDLER_MAX_TIMEOUT_TICKS = 40;

    private final HashSet<Item> lastNeedItemList = new LinkedHashSet<>();
    private boolean isOpenHandler;
    private boolean emptyShulkerOnly;
    private MaterialRequest materialRequest;
    private java.util.function.BooleanSupplier deferredPrintTarget;
    private long expiredPrintToken;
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
    private boolean clearingHotbar;
    private int targetHotbarSlot = -1;
    private int movedInventorySlot = -1;
    private int extractionSlot = -1;
    private ItemStack extractedStack = ItemStack.EMPTY;

    public QuickShulkerRequestController(Minecraft client) {
        this.client = client;
        this.orderedStorage = new OrderedStorageController(client, () -> this.lastNeedItemList, this.containerSession);
    }

    OrderedStorageController orderedStorage() {
        return this.orderedStorage;
    }

    public void requestItem(Item item) {
        if (item != null) {
            lastNeedItemList.add(item);
        }
    }

    public void requestItems(Collection<Item> items) {
        requestItems(items, false);
    }

    public void requestItems(MaterialRequest request) {
        if (this.materialRequest == null || this.materialRequest.token() != request.token()) {
            this.deferredPrintTarget = null;
            this.ordinaryPrint = false;
        }
        requestItems(request.acceptedItems(), request.emptyShulkerOnly());
        this.materialRequest = request;
    }

    public void guardUnopenedPrint(MaterialRequest request, java.util.function.BooleanSupplier stillReachable) {
        if (this.materialRequest != request || request.source() != MaterialRequest.Source.PRINT) return;
        this.ordinaryPrint = true;
        if ((!this.isOpenHandler || this.openingForSupplyReturn) && this.deferredPrintTarget == null) this.deferredPrintTarget = stillReachable;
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
        if (this.cancellation.active() || this.orderedStorage.isWaitingForRestoreContainer()
                || this.orderedStorage.isDraining()) return true;
        if (!this.lastNeedItemList.isEmpty() && !this.isOpenHandler) {
            LocalPlayer player = client.player;
            if (player == null) {
                clearSwitchRequest();
                return false;
            }
            AbstractContainerMenu sc = player.containerMenu;
            if (!sc.equals(player.inventoryMenu)) return true;
            if (Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                    && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                    && !this.isPrintWithdrawal()
                    && this.orderedStorage.tryRestoreForInventoryPressure()) {
                return true;
            }

            if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
                if (this.openShulker(this.lastNeedItemList)) {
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


    boolean awaitingPrintSpace() {
        return this.materialRequest != null && this.materialRequest.source() == MaterialRequest.Source.PRINT
                && !this.isOpenHandler && !this.lastNeedItemList.isEmpty();
    }

    public boolean shouldPauseForSwitchRequest() {
        return (Configs.Core.WORK_SWITCH.getBooleanValue() || this.externalRequestAllowed)
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && hasPendingSwitchRequest();
    }

    public void onContainerOpen(int containerId, net.minecraft.world.inventory.MenuType<?> type) {
        if (this.isOpenHandler || this.orderedStorage.isWaitingForRestoreContainer()) {
            this.containerSession.opened(containerId, type);
            QuickShulkerDiagnostics.log("open-candidate menu=" + containerId + " type=" + type);
        }
    }

    public boolean confirmContainer(int containerId, java.util.List<ItemStack> items, ItemStack carried) {
        if (!this.isOpenHandler && !this.orderedStorage.isWaitingForRestoreContainer()) return false;
        if (client == null || client.player == null || client.player.containerMenu == client.player.inventoryMenu
                || client.player.containerMenu.containerId != containerId || !this.containerSession.candidateStillCurrent()) return false;
        if (this.containerSession.owns(containerId)) return this.containerSession.ownsCurrentMenu();
        if (!this.containerSession.isCandidate(containerId)) return false;
        if (!this.orderedStorage.canConfirmRestoreOpening() || !this.containerSession.confirm(containerId, items, carried)) {
            QuickShulkerDiagnostics.log("open-rejected contents differ from source box menu=" + containerId);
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
        this.automatedContainerId = containerId;
        this.orderedStorage.onContainerOpen(containerId);
        ShulkerUtils.clearOpenAttempt();
        ModLoadUtils.closeScreen = 0;
        QuickShulkerDiagnostics.log("open-confirmed menu=" + containerId);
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
        return activeContainerScreen() && client.player.containerMenu == container.getMenu()
                && (this.containerSession.ownsCurrentMenu() || this.containerSession.defer(client, container));
    }

    public boolean shouldSuppressContainerScreen(int containerId) {
        return activeContainerScreen() && this.containerSession.owns(containerId) && this.containerSession.ownsCurrentMenu();
    }

    private boolean activeContainerScreen() {
        LocalPlayer player = client == null ? null : client.player;
        return (Configs.Core.WORK_SWITCH.getBooleanValue() || this.externalRequestAllowed
                || this.orderedStorage.returnsAfterStop() && this.orderedStorage.isWaitingForRestoreContainer())
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && player != null && player.containerMenu != player.inventoryMenu
                && (this.isOpenHandler || this.orderedStorage.isWaitingForRestoreContainer());
    }

    public void setExternalRequestAllowed(boolean allowed) {
        this.externalRequestAllowed = allowed;
    }

    boolean hasUnsettledWithdrawal() {
        return this.printBatch != null || this.transfer.active() && isTransferScopeCurrent() && !this.externalRequestAllowed;
    }

    int movingBorrowedSlot() {
        return this.clearingHotbar && hasUnsettledWithdrawal() ? this.targetHotbarSlot : -1;
    }

    void stopProductionForReturns() {
        this.lastNeedItemList.clear();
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

    public boolean isCancelling() { return this.cancellation.active() || this.stoppingPrintBatch; }

    /** A new world/connection cannot inherit either a menu ID or a queued cleanup click. */
    public void discardForClientScopeChange() {
        this.containerSession.discard();
        this.cancellation.reset();
        clearSwitchRequest();
    }

    public void tickCancellation() {
        if (this.stoppingPrintBatch) {
            completePrintBatch();
            return;
        }
        if (!this.cancellation.active()) return;
        var menu = client == null || client.player == null ? null : client.player.containerMenu;
        var connection = client == null ? null : client.getConnection();
        if (this.cancellation.needsRequest(menu, connection)) {
            this.cancellation.requested(menu);
            QuickShulkerDiagnostics.log("cancel-sync-request menu=" + menu.containerId);
            QuickShulkerClicks.requestFullSync(menu);
        }
    }

    public boolean finishCancellation(int containerId, int size) {
        if (!this.cancellation.active() || client == null || client.player == null) return false;
        var menu = client.player.containerMenu;
        if (!this.cancellation.accepts(menu, client.getConnection(), containerId, size)) return false;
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
        QuickShulkerDiagnostics.log("cancel-synchronized menu=" + containerId);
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
        int first = lastNeedItemList.size() == 1 ? firstSourceSlot : 0;
        TargetChoice choice = null;
        for (int offset = 0; offset < containerSlots; offset++) {
            int source = (first + offset) % containerSlots;
            Slot slot = menu.slots.get(source);
            if (slot.container == player.getInventory() || !lastNeedItemList.contains(slot.getItem().getItem())
                    || (reservedSourceSlots & (1 << source)) != 0 || !acceptsStoredStack(slot.getItem())) continue;
            if (choice == null) choice = selectTarget(menu, shulkerInventoryMenuSlot);
            if (choice == TargetChoice.NO_SPACE && openingForSupplyReturn && ordinaryPrint && !externalRequestAllowed
                    && !me.aleksilassila.litematica.printer.utils.PrintReservePolicy.perStackEnabled()
                    && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() && containerSession.ownsCurrentMenu()) {
                var upcoming = upcomingPrintMaterials();
                var returns = sourceReturns(shulkerInventoryMenuSlot, containerSession.sourceBox(),
                        menu.slots.subList(0, 27).stream().map(s -> s.getItem()).toList(), upcoming);
                var working = selectTarget(menu, shulkerInventoryMenuSlot, returns);
                if (working != null && working != TargetChoice.NO_SPACE) {
                    printBatch = PrintShulkerBatch.start(client, menu, upcoming, printReserveCount(), source, working.target(),
                            reservedSourceSlots, boxInventorySlot(), -1, true, () -> returns, () -> batchHands(menu));
                    if (printBatch != null) {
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
                if (parking.getItem().isEmpty() && startPrintBatch(menu, source, choice)) return;
                clearingHotbar = true;
                movedInventorySlot = parking.getContainerSlot();
                beginSwap(menu, choice.parkingSlot(), choice.target(), choice.hotbar());
                return;
            }
            clearingHotbar = false;
            extractionSlot = source;
            extractedStack = slot.getItem().copy();
            if (target.getItem().isEmpty() && startPrintBatch(menu, source, choice)) return;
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
        var upcoming = upcomingPrintMaterials();
        printBatch = PrintShulkerBatch.start(client, menu, upcoming, printReserveCount(), source, choice.target(),
                reservedSourceSlots, boxInventorySlot(), choice.parkingSlot(), false, () -> sourceReturns(shulkerInventoryMenuSlot,
                        containerSession.sourceBox(), menu.slots.subList(0, 27).stream().map(s -> s.getItem()).toList(), upcoming),
                () -> batchHands(menu));
        if (printBatch == null) return false;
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

    private TargetChoice selectTarget(AbstractContainerMenu menu, int sourceMenuSlot) {
        return selectTarget(menu, sourceMenuSlot, List.of());
    }

    private TargetChoice selectTarget(AbstractContainerMenu menu, int sourceMenuSlot, List<OrderedStorageEntry> returns) {
        LocalPlayer player = client.player;
        if (player == null) return null;
        TargetChoice occupied = null;
        TargetChoice exchange = null;
        Exchange best = Exchange.PROTECTED;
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
            }
            if (emptyMain < 0 && best != Exchange.SPARE) {
                Exchange priority = exchangePriority(player, hotbar, stack);
                if (priority.compareTo(best) < 0) {
                    best = priority;
                    exchange = choice;
                }
            }
        }
        if (occupied == null) return null;
        if (emptyMain >= 0) return occupied.parkIn(emptyMain);
        // The sole configured working slot may hold the last piston or another pending material.
        // Preserve it in the main inventory before using that same permitted hotbar for extraction.
        for (int i = 0; best != Exchange.SPARE && i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            int index = slot.getContainerSlot();
            if (slot.container != player.getInventory() || index < 9 || index >= 36 || index == sourceMenuSlot) continue;
            ItemStack stack = slot.getItem();
            if (stack.getItem().getClass() != net.minecraft.world.item.BlockItem.class
                    || stack.getMaxStackSize() <= 1 || !stack.getComponentsPatch().isEmpty()) continue;
            Exchange priority = exchangePriority(player, index, stack);
            if (priority != Exchange.PREVIOUS_WITHDRAWAL && priority.compareTo(best) < 0) {
                best = priority;
                exchange = occupied.parkIn(i);
            }
        }
        if (exchange != null) return exchange;
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return occupied;
        return TargetChoice.NO_SPACE;
    }

    private Exchange exchangePriority(LocalPlayer player, int index, ItemStack stack) {
        if (VoidWarehouseTriggerItem.isTrigger(stack)) return Exchange.PROTECTED;
        if (ordinaryPrint && me.aleksilassila.litematica.printer.utils.PrintReservePolicy.protects(stack)) return Exchange.PROTECTED;
        if (materialRequest != null && materialRequest.isReservedPrint() && materialRequest.acceptsStack(stack)) {
            return Exchange.PROTECTED;
        }
        boolean needed = WorkMaterialDemand.needs(stack.getItem());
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
        if (materialRequest != null && materialRequest.stackReserve() >= 0
                && me.aleksilassila.litematica.printer.utils.PrintReservePolicy.allowance(stack, materialRequest.stackReserve()) <= 0) return false;
        if (this.materialRequest != null && this.materialRequest.requiredComponents() != null) return this.materialRequest.acceptsStack(stack);
        return !stack.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(stack) && (!this.emptyShulkerOnly
                || MaterialRequest.isEmptyShulker(stack));
    }

    private void beginSwap(AbstractContainerMenu menu, int source, int target, int hotbar) {
        this.transferMenu = menu;
        this.transferConnection = client.getConnection();
        transfer.begin(menu.containerId, source, target,
                menu.slots.get(source).getItem(), menu.slots.get(target).getItem());
        openHandlerTimeout = OPEN_HANDLER_MAX_TIMEOUT_TICKS;
        QuickShulkerDiagnostics.log("swap-send menu=" + menu.containerId + " revision=" + menu.getStateId()
                + " source=" + source + " target=" + target + " hotbar=" + hotbar
                + " sourceStack=" + QuickShulkerDiagnostics.stack(menu.slots.get(source).getItem())
                + " targetStack=" + QuickShulkerDiagnostics.stack(menu.slots.get(target).getItem()));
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
        QuickShulkerDiagnostics.log("swap-confirmed menu=" + automatedContainerId + " clearing=" + clearingHotbar);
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
        if (track) orderedStorage.newItem(extractedStack, containerSession.sourceBox(), extractionSlot,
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
        if (result != ConfirmedMenuBatch.Result.SCOPE_LOST) {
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

    private List<Item> upcomingPrintMaterials() {
        var runtime = RuntimeAccess.currentOrNull();
        return runtime == null || runtime.modules() == null ? List.of() : runtime.modules().print().upcomingOrdinaryMaterials();
    }

    private static int printReserveCount() {
        return Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : 0;
    }

    private List<OrderedStorageEntry> sourceReturns(int boxSlot, ItemStack box, List<ItemStack> contents, List<Item> upcoming) {
        var protect = new HashSet<>(upcoming);
        protect.addAll(lastNeedItemList);
        return orderedStorage.pressureReturnsInSource(client.player, boxSlot, box, contents, protect);
    }

    private boolean canReturnToSupplyBox(int boxSlot, ItemStack box, List<ItemStack> contents, Item material) {
        if (me.aleksilassila.litematica.printer.utils.PrintReservePolicy.perStackEnabled()) return false;
        if (useSeparateReturn || materialRequest == null || materialRequest.source() != MaterialRequest.Source.PRINT || externalRequestAllowed
                || !Configs.Placement.STORE_ORDERLY.getBooleanValue() || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime == null || runtime.modules() == null) return false;
        var print = runtime.modules().print();
        var upcoming = upcomingPrintMaterials();
        if (!print.isExecutingOrdinaryMaterial(material) && (!ordinaryPrint || upcoming.isEmpty())) return false;
        var returns = sourceReturns(boxSlot, box, contents, upcoming);
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return true;
        if (returns.isEmpty()) return false;
        var working = selectTarget(client.player.inventoryMenu, boxSlot, returns);
        return working != null && working != TargetChoice.NO_SPACE;
    }

    private boolean openShulker(HashSet<Item> items) {
        Map<Integer, List<ItemStack>> decoded = items.size() > 1 ? new HashMap<>() : null;
        boolean waitingForBox = false;
        boolean blockedBySpace = false;
        for (Item item : items) {
            AbstractContainerMenu sc = Minecraft.getInstance().player.inventoryMenu;
            for (int i = 9; i < sc.slots.size(); i++) {
                ItemStack stack = sc.slots.get(i).getItem();
                String itemid = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                if (itemid.contains("shulker_box") && stack.getCount() == 1) {
                    var write = containerSession.pendingWrite(client.player, i);
                    var stock = write == null ? stack : write.updated;
                    var items1 = decoded == null ? null : decoded.get(i);
                    if (items1 == null) {
                        items1 = fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(stock, -1);
                        if (decoded != null) decoded.put(i, items1);
                    }
                    int reserved = orderedStorage.reservedSourceSlots(i, stock, items1);
                    int source = findRequestedSlot(items1, item, reserved);
                    if (source >= 0) {
                        if (write != null) {
                            waitingForBox |= write.waiting(client.player);
                            continue; // Other boxes can still satisfy this request immediately.
                        }
                        // Recheck live inventory/configuration for every external opening attempt.
                        TargetChoice choice = selectTarget(sc, i);
                        if (choice == null) continue;
                        boolean freeInSource = choice == TargetChoice.NO_SPACE && canReturnToSupplyBox(i, stock, items1, item);
                        if (choice == TargetChoice.NO_SPACE && !freeInSource) {
                            blockedBySpace = true;
                            continue;
                        }
                        // Cooldown limits opening, not a pure lookup that can release missing materials.
                        if (shulkerCooldown > 0) return true;
                        if (this.deferredPrintTarget != null && this.materialRequest != null
                                && !this.deferredPrintTarget.getAsBoolean()) {
                            this.expiredPrintToken = this.materialRequest.token();
                            return false;
                        }
                        try {
                            shulkerInventoryMenuSlot = i;
                            openingForSupplyReturn = freeInSource;
                            reservedSourceSlots = reserved;
                            firstSourceSlot = source;
                            QuickShulkerDiagnostics.log("open-send source=" + i + " wanted=" + item
                                    + " mode=" + Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue());
                            this.containerSession.begin(stack, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue()
                                    == me.aleksilassila.litematica.printer.enums.QuickShulkerModeType.CLICK_SLOT, items1);
                            // An optional mod may mutate inventory even when opening fails.
                            // Reuse is confined to the pure query between external attempts.
                            if (decoded != null) decoded.clear();
                            if (!ShulkerUtils.openShulker(stack, shulkerInventoryMenuSlot)) {
                                this.containerSession.reset();
                                shulkerInventoryMenuSlot = -1;
                                continue;
                            }
                            ModLoadUtils.closeScreen++;
                            this.isOpenHandler = true;
                            if (!openingForSupplyReturn) this.deferredPrintTarget = null;
                            openHandlerTimeout = OPEN_HANDLER_TIMEOUT_TICKS;
                            shulkerCooldown = Configs.Placement.QUICK_SHULKER_COOLDOWN.getIntegerValue();
                            return true;
                        } catch (Exception e) {
                            Reference.LOGGER.warn("Quick Shulker open failed at inventory slot {}", i, e);
                        }
                    }
                }
            }
        }
        return waitingForBox || blockedBySpace && Configs.Core.WORK_SWITCH.getBooleanValue()
                && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && this.isPrintWithdrawal()
                && this.orderedStorage.tryRestoreForBlockedPrintWithdrawal();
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
        if (this.isOpenHandler && this.printBatch == null && this.openHandlerTimeout > 0 && --this.openHandlerTimeout <= 0) {
            QuickShulkerDiagnostics.log("timeout menu=" + automatedContainerId + " transfer=" + transfer.active());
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

    private void clearSwitchRequest() {
        this.ordinaryPrint = false;
        this.openingForSupplyReturn = false;
        this.useSeparateReturn = false;
        this.stoppingPrintBatch = false;
        this.printBatch = null;
        this.deferredPrintTarget = null;
        this.transfer.reset();
        this.transferMenu = null;
        this.transferConnection = null;
        this.extractedStack = ItemStack.EMPTY;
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
