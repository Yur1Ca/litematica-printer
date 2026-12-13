package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerTargets.TargetChoice;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Runs inventory swaps and print batches only for the confirmed menu. */
final class QuickShulkerWithdrawal {
    private QuickShulkerWithdrawal() {}

    static void switchInv(QuickShulkerRequestController state) {
        LocalPlayer player = state.client.player;
        if (player == null || state.client.gameMode == null || state.transfer.active() || state.printBatch != null) return;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu || menu.containerId != state.automatedContainerId
                || !menu.getCarried().isEmpty()) return;
        int containerSlots = Math.min(27, menu.slots.size());
        // Requests may gain alternatives while opening. Preserve menu order for those requests.
        var counterpart = state.storedCounterpart;
        int first = counterpart != null || state.lastNeedItemList.size() == 1 ? state.firstSourceSlot : 0;
        TargetChoice choice = null;
        int candidates = counterpart == null ? containerSlots : Math.min(1, containerSlots);
        for (int offset = 0; offset < candidates; offset++) {
            int source = (first + offset) % containerSlots;
            Slot slot = menu.slots.get(source);
            if (slot.container == player.getInventory() || !state.lastNeedItemList.contains(slot.getItem().getItem())
                    || !QuickShulkerTargets.acceptsStoredStack(state, slot.getItem())) continue;
            if (counterpart == null && (state.reservedSourceSlots & (1 << source)) != 0) continue;
            if (counterpart != null && (!QuickShulkerTargets.mayRetrieveStoredCounterpart(state) || !state.containerSession.ownsCurrentMenu()
                    || !state.orderedStorage.tracks(counterpart) || !ItemStack.matches(counterpart.displaced, slot.getItem())
                    || !counterpart.origin.matchesOpenContents(menu)
                    || !counterpart.acceptsRemainder(player.getInventory().getItem(counterpart.playerInventorySlot)))) break;
            if (choice == null) choice = QuickShulkerTargets.selectTarget(state, menu, state.shulkerInventoryMenuSlot, List.of(), counterpart != null);
            if (choice == TargetChoice.NO_SPACE && state.openingForSupplyReturn && state.ordinaryPrint && !state.externalRequestAllowed
                    && !PrintReservePolicy.perStackEnabled()
                    && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() && state.containerSession.ownsCurrentMenu()) {
                var runtime = RuntimeAccess.currentOrNull();
                var print = runtime == null || runtime.modules() == null ? null : runtime.modules().print();
                var upcoming = print == null ? List.<Item>of() : print.upcomingOrdinaryMaterials();
                var returns = QuickShulkerTargets.sourceReturns(state, state.shulkerInventoryMenuSlot, state.containerSession.sourceBox(),
                        menu.slots.subList(0, 27).stream().map(s -> s.getItem()).toList(), upcoming);
                var working = QuickShulkerTargets.selectTarget(state, menu, state.shulkerInventoryMenuSlot, returns);
                if (working != null && working != TargetChoice.NO_SPACE) {
                    state.printBatch = PrintShulkerBatch.start(state.client, menu, () -> upcoming, QuickShulkerTargets.printReserveCount(), source, working.target(),
                            state.reservedSourceSlots, boxInventorySlot(state), -1, true, () -> returns, () -> batchHands(state, menu),
                            print == null ? null : () -> print.additionalMaterialsInOpenBox(true));
                    if (state.printBatch != null) {
                        var inventoryGuard = runtime == null ? null : runtime.inventorySwitchGuard();
                        if (inventoryGuard != null) state.printBatch.transaction.watchPrintInventoryConflict(inventoryGuard.printInventory());
                        state.targetHotbarSlot = working.hotbar();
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
            state.targetHotbarSlot = choice.hotbar();
            if (choice.parkingSlot() >= 0) {
                Slot parking = menu.slots.get(choice.parkingSlot());
                if (!target.mayPickup(player) || !parking.mayPlace(target.getItem())
                        || parking.getMaxStackSize(target.getItem()) < target.getItem().getCount()
                        || !parking.getItem().isEmpty() && (!parking.mayPickup(player)
                            || !target.mayPlace(parking.getItem())
                            || target.getMaxStackSize(parking.getItem()) < parking.getItem().getCount()
                            || !slot.mayPlace(parking.getItem())
                            || slot.getMaxStackSize(parking.getItem()) < parking.getItem().getCount())) continue;
                if (counterpart == null && parking.getItem().isEmpty() && startPrintBatch(state, menu, source, choice)) return;
                state.clearingHotbar = true;
                state.movedInventorySlot = parking.getContainerSlot();
                beginSwap(state, menu, choice.parkingSlot(), choice.target(), choice.hotbar());
                return;
            }
            state.clearingHotbar = false;
            state.extractionSlot = source;
            state.extractedStack = slot.getItem().copy();
            if (counterpart == null && target.getItem().isEmpty() && startPrintBatch(state, menu, source, choice)) return;
            beginSwap(state, menu, source, choice.target(), choice.hotbar());
            return;
        }
        if (state.openingForSupplyReturn && state.ordinaryPrint) {
            // The server menu can differ from the pre-open snapshot. Retain the request but
            // fall back to the ordinary pressure-return path instead of opening this box again.
            state.closeAutomatedContainer();
            state.containerSession.reset();
            state.automatedContainerId = -1;
            state.openHandlerTimeout = 0;
            state.isOpenHandler = false;
            state.openingForSupplyReturn = false;
            state.useSeparateReturn = true;
            ModLoadUtils.closeScreen = 0;
        } else {
            state.closeAutomatedContainer();
            state.clearSwitchRequest();
        }
    }

    private static boolean startPrintBatch(QuickShulkerRequestController state, AbstractContainerMenu menu, int source, TargetChoice choice) {
        if (!state.ordinaryPrint || state.materialRequest == null || state.externalRequestAllowed || !state.containerSession.ownsCurrentMenu()
                || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        var print = runtime == null || runtime.modules() == null ? null : runtime.modules().print();
        if (print == null) return false;
        state.printBatch = PrintShulkerBatch.start(state.client, menu, print::upcomingOrdinaryMaterials, QuickShulkerTargets.printReserveCount(), source, choice.target(),
                state.reservedSourceSlots, boxInventorySlot(state), choice.parkingSlot(), false, List::of,
                () -> batchHands(state, menu), print::additionalMaterialsInOpenBox);
        if (state.printBatch == null) return false;
        var inventoryGuard = runtime.inventorySwitchGuard();
        if (inventoryGuard != null) state.printBatch.transaction.watchPrintInventoryConflict(inventoryGuard.printInventory());
        state.targetHotbarSlot = choice.hotbar();
        return true;
    }

    private static int boxInventorySlot(QuickShulkerRequestController state) {
        return state.client.player.inventoryMenu.getSlot(state.shulkerInventoryMenuSlot).getContainerSlot();
    }

    private static List<Integer> batchHands(QuickShulkerRequestController state, AbstractContainerMenu menu) {
        var slots = new java.util.ArrayList<Integer>();
        var inventory = state.client.player.getInventory();
        for (int index : InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS()) {
            if (index >= 0 && index < 9 && QuickShulkerSupport.isSafeHotbarTarget(index, state.shulkerInventoryMenuSlot, inventory.getItem(index))
                    && InventoryUtilsAccessor.canPickToSlot(inventory, index)) {
                menu.findSlot(inventory, index).ifPresent(slots::add);
            }
        }
        return slots;
    }

    static void beginSwap(QuickShulkerRequestController state, AbstractContainerMenu menu, int source, int target, int hotbar) {
        state.transferMenu = menu;
        state.transferConnection = state.client.getConnection();
        if (state.transferSource == null) state.transferSource = state.requestSource();
        state.transfer.begin(menu.containerId, source, target,
                menu.slots.get(source).getItem(), menu.slots.get(target).getItem());
        state.openHandlerTimeout = QuickShulkerRequestController.OPEN_HANDLER_MAX_TIMEOUT_TICKS;
        if (PrinterDebug.BOX_SWAP.sample()) PrinterDebug.log("box swap menu={} revision={} source={} target={} hotbar={}",
                    menu.containerId, menu.getStateId(), source, target, hotbar);
        if (!state.clearingHotbar && state.shulkerInventoryMenuSlot >= 0) {
            int boxInventorySlot = state.client.player.inventoryMenu.getSlot(state.shulkerInventoryMenuSlot).getContainerSlot();
            // Vanilla broadcasts changed slots in menu order. Closing on the swap's two replies
            // would discard a later update to the carried box and leave its cached contents stale.
            if (menu.findSlot(state.client.player.getInventory(), boxInventorySlot).orElse(-1) > Math.max(source, target)) {
                QuickShulkerClicks.sendWithFullSync(menu, source, hotbar, ContainerInput.SWAP);
                return;
            }
        }
        QuickShulkerClicks.send(menu, source, hotbar, ContainerInput.SWAP);
    }

    static void onSlotUpdate(QuickShulkerRequestController state, int containerId, int slot, ItemStack stack) {
        if (state.transfer.active() && isTransferScopeCurrent(state)) state.transfer.observe(containerId, slot, stack);
    }

    static void observePlayerInventorySnapshot(QuickShulkerRequestController state, int containerId, int size) {
        var player = state.client == null ? null : state.client.player;
        if (player != null && player.containerMenu == player.inventoryMenu
                && containerId == player.inventoryMenu.containerId && size == player.inventoryMenu.slots.size()) {
            state.containerSession.playerInventorySnapshot();
        }
    }

    static boolean isTransferScopeCurrent(QuickShulkerRequestController state) {
        return state.client != null && state.client.player != null
                && state.client.player.containerMenu == state.transferMenu
                && state.transferConnection != null && state.client.getConnection() == state.transferConnection;
    }

    static void completeTransfer(QuickShulkerRequestController state) {
        if (state.printBatch != null) {
            completePrintBatch(state);
            return;
        }
        if (!state.transfer.confirmed() || !isTransferScopeCurrent(state)) return;
        LocalPlayer player = state.client.player;
        if (player == null || player.containerMenu.containerId != state.automatedContainerId
                || !player.containerMenu.getCarried().isEmpty()) return;
        state.transfer.reset();
        if (PrinterDebug.BOX_CONFIRMED.sample()) PrinterDebug.log("box swap confirmed menu={} clearingHotbar={}", state.automatedContainerId, state.clearingHotbar);
        if (state.clearingHotbar) {
            state.orderedStorage.moveTrackedItem(state.targetHotbarSlot, state.movedInventorySlot);
            switchInv(state);
            return;
        }
        finishWithdrawal(state, Configs.Core.WORK_SWITCH.getBooleanValue());
        me.aleksilassila.litematica.printer.utils.InventoryUtils.setSelectedSlot(player.getInventory(), state.targetHotbarSlot);
        // The swap is authoritative; ordered hotbar selection precedes subsequent interactions.
        me.aleksilassila.litematica.printer.utils.InventoryUtils.syncSelectedHotbarSlot();
        state.closeAutomatedContainer();
        state.clearSwitchRequest();
    }

    static void finishWithdrawal(QuickShulkerRequestController state, boolean track) {
        if (state.storedCounterpart != null) {
            if (state.containerSession.ownsCurrentMenu() && state.orderedStorage.tracks(state.storedCounterpart)) {
                state.storedCounterpart.origin.confirmCounterpartTaken(state.storedCounterpart, state.transferMenu);
            }
        } else if (track) state.orderedStorage.newItem(state.extractedStack, state.containerSession.sourceBox(), state.extractionSlot,
                state.shulkerInventoryMenuSlot, state.targetHotbarSlot);
        state.containerSession.recordConfirmedWrite(state.shulkerInventoryMenuSlot);
    }

    static void observeTransferSnapshot(QuickShulkerRequestController state, int id, List<ItemStack> items, ItemStack cursor) {
        if (state.printBatch != null) state.printBatch.transaction.observe(id, items, cursor);
        else if (state.transfer.active() && isTransferScopeCurrent(state) && items.size() == state.transferMenu.slots.size()) {
            state.transfer.observe(id, items);
        }
    }

    static void completePrintBatch(QuickShulkerRequestController state) {
        if (state.printBatch == null) return;
        var result = state.printBatch.transaction.result();
        if (result == ConfirmedMenuBatch.Result.WAITING) return;
        if ((result == ConfirmedMenuBatch.Result.CONFIRMED ? PrinterDebug.BOX_CONFIRMED : PrinterDebug.BOX_REJECTED).sample()) {
            PrinterDebug.log("box batch result={} boxSlot={}", result, state.shulkerInventoryMenuSlot);
        }
        if (result != ConfirmedMenuBatch.Result.SCOPE_LOST) {
            if (result == ConfirmedMenuBatch.Result.CONFIRMED && state.containerSession.ownsCurrentMenu()) {
                state.printBatch.transaction.reusePrintInventoryReceipt(result);
            }
            boolean delivered = state.printBatch.recordConfirmed(state.orderedStorage, state.containerSession.sourceBox(), state.shulkerInventoryMenuSlot,
                    Configs.Core.WORK_SWITCH.getBooleanValue() || state.orderedStorage.returnsAfterStop());
            if (result != ConfirmedMenuBatch.Result.UNCONFIRMED) state.containerSession.recordConfirmedWrite(state.shulkerInventoryMenuSlot);
            if (!delivered && state.materialRequest != null) state.expiredPrintToken = state.materialRequest.token();
            if (delivered && !state.stoppingPrintBatch && Configs.Core.WORK_SWITCH.getBooleanValue()) {
                me.aleksilassila.litematica.printer.utils.InventoryUtils.setSelectedSlot(state.client.player.getInventory(), state.targetHotbarSlot);
                me.aleksilassila.litematica.printer.utils.InventoryUtils.syncSelectedHotbarSlot();
            }
            state.closeAutomatedContainer();
            if (result == ConfirmedMenuBatch.Result.UNCONFIRMED && state.client.player.containerMenu == state.client.player.inventoryMenu) {
                QuickShulkerClicks.requestFullSync(state.client.player.inventoryMenu);
            }
        }
        state.orderedStorage.finishStoppedWithdrawal();
        state.clearSwitchRequest();
    }
}
