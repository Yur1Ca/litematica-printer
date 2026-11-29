package me.aleksilassila.litematica.printer.integration.quickshulker;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.MaterialSelector;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import java.util.Set;
import java.util.function.Predicate;

/** Candidate ordering and pressure measurements independent of container interaction. */
final class OrderedStoragePolicy {
    private static final int PRESSURE_TRIGGER_FREE_SLOTS = 4;
    private static final int PRESSURE_TARGET_FREE_SLOTS = 8;
    private static final int EMERGENCY_FREE_SLOTS = 1;

    private OrderedStoragePolicy() {
    }

    static boolean shouldRelievePressure(boolean requestedForWithdrawal) {
        // Printing and bedrock explicitly ask for space during a withdrawal. Between
        // requests their remainders stay available until the idle batch can be returned.
        return requestedForWithdrawal || !ConfigUtils.isPrintMode() && !ConfigUtils.isBedrockMode();
    }

    static int countEmptyInventorySlots(LocalPlayer player) {
        int emptySlots = 0;
        int size = Math.min(36, player.getInventory().getContainerSize());
        for (int slot = 0; slot < size; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) emptySlots++;
        }
        return emptySlots;
    }

    static void normalizeActivityTicks(
            RestoreSession<OrderedStorageEntry> session,
            List<OrderedStorageEntry> entries,
            long currentTick
    ) {
        session.normalizeActivity(currentTick);
        for (OrderedStorageEntry entry : entries) {
            if (currentTick < entry.lastUseTick) entry.lastUseTick = currentTick;
        }
    }

    /** An idle whole-stack return must leave the configured print reserve loose. */
    static boolean wouldReturnPrintReserve(LocalPlayer player, OrderedStorageEntry entry, boolean idle) {
        if (!idle || !Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() || !Configs.Core.WORK_SWITCH.getBooleanValue()
                || !ConfigUtils.isPrintMode() || entry.playerInventorySlot < 0 || entry.playerInventorySlot >= 36) return false;
        var stack = player.getInventory().getItem(entry.playerInventorySlot);
        return OrderedStorageStacks.matches(entry.itemStack, stack) && MaterialSelector.getConsumableSurplus(
                player, stack, null, Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue()) < stack.getCount();
    }

    static OrderedStorageEntry selectRestoreCandidate(
            LocalPlayer player,
            List<OrderedStorageEntry> entries,
            Set<Item> requestedItems,
            long currentTick,
            int recentUseProtectionTicks,
            boolean allowRecentlyUsed,
            boolean allowCurrentMainHand
    ) {
        return selectRestoreCandidate(player, entries, requestedItems, currentTick, recentUseProtectionTicks,
                allowRecentlyUsed, allowCurrentMainHand, WorkMaterialDemand::needs);
    }

    static OrderedStorageEntry selectRestoreCandidate(
            LocalPlayer player, List<OrderedStorageEntry> entries, Set<Item> requestedItems, long currentTick,
            int recentUseProtectionTicks, boolean allowRecentlyUsed, boolean allowCurrentMainHand, Predicate<Item> needed
    ) {
        int selectedSlot = me.aleksilassila.litematica.printer.utils.InventoryUtils
                .getSelectedSlot(player.getInventory());
        OrderedStorageEntry selected = null;
        for (OrderedStorageEntry entry : entries) {
            if (!OrderedStorageTracking.isValid(player, entry)
                    || entry.playerInventorySlot == 40 && OrderedOffhandReturn.destination(player, entry) < 0
                    // An inverse exchange gives the old hotbar stack back; it frees no player slot.
                    || !allowCurrentMainHand && !entry.displaced.isEmpty()
                    || !allowCurrentMainHand && entry.playerInventorySlot == selectedSlot
                    && OrderedStorageStacks.matches(entry.itemStack, player.getMainHandItem())
                    || requestedItems.contains(entry.itemStack.getItem())
                    || needed.test(entry.itemStack.getItem())
                    || wouldReturnPrintReserve(player, entry, allowCurrentMainHand)) {
                continue;
            }
            long age = currentTick - entry.lastUseTick;
            if (!allowRecentlyUsed && age < recentUseProtectionTicks) continue;
            // Stage an eligible offhand remainder before opening its box so it can join the same return.
            if (allowCurrentMainHand && entry.playerInventorySlot == 40) return entry;
            if (selected == null
                    || entry.lastUseTick < selected.lastUseTick
                    || entry.lastUseTick == selected.lastUseTick
                    && entry.playerInventorySlot < selected.playerInventorySlot) {
                selected = entry;
            }
        }
        return selected;
    }

    static List<OrderedStorageEntry> pressureBatch(LocalPlayer player, List<OrderedStorageEntry> candidates,
                                                    Set<Item> protectedItems, long now, Supplier<Set<Item>> requests) {
        var picked = new ArrayList<OrderedStorageEntry>();
        Set<Item> localDemand = candidates.isEmpty() ? null : movingDemand(requests.get());
        while (!candidates.isEmpty() && picked.size() < 5) {
            var next = OrderedStoragePolicy.selectRestoreCandidate(player, candidates, protectedItems, now,
                    WorkMaterialDemand.RECENT_USE_PROTECTION_TICKS, localDemand != null, false,
                    localDemand == null ? WorkMaterialDemand::needs : localDemand::contains);
            if (next == null) break;
            candidates.remove(next);
            picked.add(next);
        }
        return picked;
    }

    static Set<Item> movingDemand(Set<Item> requests) {
        var runtime = RuntimeAccess.currentOrNull();
        return requests.size() == 1 && !ConfigUtils.isBedrockMode() && runtime != null
                && runtime.modules() != null && runtime.modules().print() != null
                ? runtime.modules().print().movingReturnDemand(requests.iterator().next()) : null;
    }

    static boolean updatePressure(RestoreSession<?> session, LocalPlayer player) {
        int freeSlots = countEmptyInventorySlots(player);
        session.updatePressureRecovery(freeSlots, PRESSURE_TRIGGER_FREE_SLOTS, PRESSURE_TARGET_FREE_SLOTS);
        return freeSlots <= EMERGENCY_FREE_SLOTS && !ConfigUtils.isPrintMode();
    }

    static boolean finishPressureReturn(RestoreSession<?> session, LocalPlayer player) {
        boolean wasUnderPressure = session.isPressureRecoveryActive();
        if (wasUnderPressure && countEmptyInventorySlots(player) >= PRESSURE_TARGET_FREE_SLOTS) {
            session.clearPressureRecovery();
        }
        return wasUnderPressure;
    }
}
