package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Chooses exchange slots while respecting ordered returns, reserved stacks and upcoming print demand. */
final class QuickShulkerTargets {
    record TargetChoice(int hotbar, int target, int parkingSlot) {
        static final TargetChoice NO_SPACE = new TargetChoice(-1, -1, -1);
        TargetChoice parkIn(int slot) { return new TargetChoice(hotbar, target, slot); }
    }

    private enum Exchange { SPARE, LAST_STACK, WORK_SURPLUS, PREVIOUS_WITHDRAWAL, PROTECTED }

    private QuickShulkerTargets() {}

    static TargetChoice selectTarget(QuickShulkerRequestController state, AbstractContainerMenu menu, int sourceMenuSlot, List<OrderedStorageEntry> returns) {
        return selectTarget(state, menu, sourceMenuSlot, returns, false);
    }

    static TargetChoice selectTarget(QuickShulkerRequestController state, AbstractContainerMenu menu, int sourceMenuSlot, List<OrderedStorageEntry> returns,
                                      boolean emptyDestinationOnly) {
        LocalPlayer player = state.client.player;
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
        Set<Item> nearbyDemand = state.materialRequest != null && state.materialRequest.source() == MaterialRequest.Source.PRINT
                && !state.externalRequestAllowed ? OrderedStoragePolicy.movingDemand(state.lastNeedItemList) : null;
        TargetChoice exchange = null;
        Exchange best = Exchange.PROTECTED;
        for (var choice : fullHotbar) {
            Exchange priority = exchangePriority(state, player, choice.hotbar(), menu.getSlot(choice.target()).getItem(), nearbyDemand);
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
            Exchange priority = exchangePriority(state, player, index, stack, nearbyDemand);
            if (priority != Exchange.PREVIOUS_WITHDRAWAL && priority.compareTo(best) < 0) {
                best = priority;
                exchange = occupied.parkIn(i);
            }
        }
        if (exchange != null) return exchange;
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return occupied;
        return TargetChoice.NO_SPACE;
    }

    private static Exchange exchangePriority(QuickShulkerRequestController state, LocalPlayer player, int index, ItemStack stack, Set<Item> nearbyDemand) {
        if (VoidWarehouseTriggerItem.isTrigger(stack)) return Exchange.PROTECTED;
        if (state.ordinaryPrint && PrintReservePolicy.protects(stack)) return Exchange.PROTECTED;
        if (state.materialRequest != null && state.materialRequest.isReservedPrint() && state.materialRequest.acceptsStack(stack)) {
            return Exchange.PROTECTED;
        }
        boolean needed = nearbyDemand != null && nearbyDemand.contains(stack.getItem()) || WorkMaterialDemand.needs(stack.getItem());
        if (state.orderedStorage.tracksStack(index, stack)) {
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
        return hasRemaining(player, index, stack, remaining, state.ordinaryPrint && PrintReservePolicy.perStackEnabled())
                ? Exchange.WORK_SURPLUS : Exchange.PROTECTED;
    }

    private static boolean hasRemaining(LocalPlayer player, int index, ItemStack stack, int minimum) {
        return hasRemaining(player, index, stack, minimum, false);
    }

    private static boolean hasRemaining(LocalPlayer player, int index, ItemStack stack, int minimum, boolean perStack) {
        for (int i = 0; i < 36; i++) {
            ItemStack other = player.getInventory().getItem(i);
            if (i != index && ItemStack.isSameItemSameComponents(stack, other)) {
                if (perStack && PrintReservePolicy.protects(other)) continue;
                minimum -= other.getCount();
                if (minimum <= 0) return true;
            }
        }
        return false;
    }

    static boolean acceptsStoredStack(QuickShulkerRequestController state, ItemStack stack) {
        if (state.materialRequest != null && state.materialRequest.stackReserve() >= 0
                && PrintReservePolicy.allowance(stack, state.materialRequest.stackReserve()) <= 0) return false;
        if (state.materialRequest != null && state.materialRequest.requiredComponents() != null) return state.materialRequest.acceptsStack(stack);
        if (state.materialRequest != null && !state.materialRequest.acceptsPrintProperties(stack)) return false;
        return !stack.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(stack) && (!state.emptyShulkerOnly
                || MaterialRequest.isEmptyShulker(stack));
    }

    static boolean mayRetrieveStoredCounterpart(QuickShulkerRequestController state) {
        return !state.externalRequestAllowed && state.materialRequest != null && state.materialRequest.source() == MaterialRequest.Source.PRINT
                && Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue();
    }

    private static List<Item> upcomingPrintMaterials(QuickShulkerRequestController state) {
        var runtime = RuntimeAccess.currentOrNull();
        return runtime == null || runtime.modules() == null ? List.of() : runtime.modules().print().upcomingOrdinaryMaterials();
    }

    static int printReserveCount() {
        return Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : 0;
    }

    static List<OrderedStorageEntry> sourceReturns(QuickShulkerRequestController state, int boxSlot, ItemStack box, List<ItemStack> contents, List<Item> upcoming) {
        // Complete local demand is checked separately by pressureReturnsInSource.
        var protect = new HashSet<>(upcoming.subList(0, Math.min(upcoming.size(), 24)));
        protect.addAll(state.lastNeedItemList);
        return state.orderedStorage.pressureReturnsInSource(state.client.player, boxSlot, box, contents, protect);
    }

    static boolean canReturnToSupplyBox(QuickShulkerRequestController state, int boxSlot, ItemStack box, List<ItemStack> contents, Item material) {
        if (PrintReservePolicy.perStackEnabled()) return false;
        if (state.useSeparateReturn || state.materialRequest == null || state.materialRequest.source() != MaterialRequest.Source.PRINT || state.externalRequestAllowed
                || !Configs.Placement.STORE_ORDERLY.getBooleanValue() || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime == null || runtime.modules() == null) return false;
        var print = runtime.modules().print();
        var upcoming = upcomingPrintMaterials(state);
        if (print.isExecutingPlacementMaterial(material)) state.supplyReturnToken = state.materialRequest.token();
        if (state.supplyReturnToken != state.materialRequest.token() && (!state.ordinaryPrint || upcoming.isEmpty())) return false;
        var returns = sourceReturns(state, boxSlot, box, contents, upcoming);
        for (var entry : returns) if (entry.playerInventorySlot >= 9) return true;
        if (returns.isEmpty()) return false;
        var working = selectTarget(state, state.client.player.inventoryMenu, boxSlot, returns);
        return working != null && working != TargetChoice.NO_SPACE;
    }
}
