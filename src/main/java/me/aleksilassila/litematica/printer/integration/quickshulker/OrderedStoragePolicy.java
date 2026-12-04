package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.MaterialSelector;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Candidate ordering and pressure measurements independent of container interaction. */
final class OrderedStoragePolicy {
    private static final int PRESSURE_TRIGGER_FREE_SLOTS = 4;
    private static final int PRESSURE_TARGET_FREE_SLOTS = 8;
    private static final int EMERGENCY_FREE_SLOTS = 1;
    private static final int PRESSURE_BATCH_LIMIT = 5;
    private static final Comparator<OrderedStorageEntry> RETURN_ORDER = Comparator
            .comparingLong((OrderedStorageEntry entry) -> entry.lastUseTick)
            .thenComparingInt(entry -> entry.playerInventorySlot);

    static final int RECENT_USE_PROTECTION_TICKS = WorkMaterialDemand.RECENT_USE_PROTECTION_TICKS;
    private final RestoreSession<OrderedStorageEntry> session;
    final Supplier<Set<Item>> neededItems;
    private final Supplier<MaterialRequest> currentRequest;

    OrderedStoragePolicy(RestoreSession<OrderedStorageEntry> session, Supplier<Set<Item>> neededItems,
                         Supplier<MaterialRequest> currentRequest) {
        this.session = session;
        this.neededItems = neededItems;
        this.currentRequest = currentRequest;
    }

    boolean scheduleCandidate(LocalPlayer player,
                              List<OrderedStorageEntry> candidates, Set<Item> requests, Set<Item> local,
                              long currentTick, boolean allowRecentlyUsed, boolean allowCurrentMainHand) {
        OrderedStorageEntry selected = selectRestoreCandidate(player, candidates,
                requests, currentTick, RECENT_USE_PROTECTION_TICKS, allowRecentlyUsed || local != null,
                allowCurrentMainHand, local == null ? WorkMaterialDemand::needs : local::contains);
        long spaceRequestToken = 0L;
        if (selected == null && local != null) {
            var request = currentRequest.get();
            if (request != null && request.source() == MaterialRequest.Source.PRINT && requests.contains(request.preferredItem())
                    && PrintHandler.isOrderedRedstoneSupply(request.preferredItem())) {
                // The ordered placement cannot consume a nearby stack first. Free only its required slot.
                selected = selectRestoreCandidate(player, candidates, requests, currentTick,
                        RECENT_USE_PROTECTION_TICKS, false, false);
                spaceRequestToken = request.token();
            }
        }
        return session.schedule(selected, spaceRequestToken);
    }

    boolean shouldKeep(LocalPlayer player, OrderedStorageEntry entry, long currentTick, boolean blockedPrintWithdrawal) {
        Set<Item> requests = neededItems.get();
        long token = session.spaceRequestToken();
        if (token != 0) {
            var request = currentRequest.get();
            return request == null || request.token() != token || requests.size() != 1 || !requests.contains(request.preferredItem())
                    || selectRestoreCandidate(player, List.of(entry), requests, currentTick,
                        RECENT_USE_PROTECTION_TICKS, false, false) == null;
        }
        var item = entry.itemStack.getItem();
        var local = blockedPrintWithdrawal ? movingDemand(requests) : null;
        return local == null ? WorkMaterialDemand.needs(item) : local.contains(item);
    }

    static boolean movingPrint(LocalPlayer player) {
        return Configs.Core.WORK_SWITCH.getBooleanValue() && ConfigUtils.isPrintMode() && player.tickCount >= 2
                && (player.getX() != player.xo || player.getY() != player.yo || player.getZ() != player.zo);
    }

    static Set<Item> batchDemand(Set<Item> requests, boolean moving) {
        var local = moving ? movingDemand(requests) : null;
        return local == null ? requests : local;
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

    boolean prepareMaintenance(List<OrderedStorageEntry> entries, long currentTick, boolean pressureOnly) {
        if (entries.isEmpty()) {
            session.clearPressureRecovery();
            if (!pressureOnly) session.clearActivity();
            return false;
        }
        session.normalizeActivity(currentTick);
        for (OrderedStorageEntry entry : entries) {
            if (currentTick < entry.lastUseTick) entry.lastUseTick = currentTick;
        }
        return true;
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
        var eligible = eligibleReturns(player, requestedItems, currentTick, recentUseProtectionTicks,
                allowRecentlyUsed, allowCurrentMainHand, needed);
        OrderedStorageEntry selected = null;
        for (var entry : entries) {
            if (!eligible.test(entry)) continue;
            // Stage an eligible offhand remainder before opening its box so it can join the same return.
            if (allowCurrentMainHand && entry.playerInventorySlot == 40) return entry;
            if (selected == null || RETURN_ORDER.compare(entry, selected) < 0) selected = entry;
        }
        return selected;
    }

    private static Predicate<OrderedStorageEntry> eligibleReturns(
            LocalPlayer player, Set<Item> requestedItems, long currentTick,
            int recentUseProtectionTicks, boolean allowRecentlyUsed, boolean allowCurrentMainHand, Predicate<Item> needed
    ) {
        int selectedSlot = InventoryUtils.getSelectedSlot(player.getInventory());
        return entry -> {
            if (!OrderedStorageTracking.isValid(player, entry)
                    || entry.playerInventorySlot == 40 && OrderedOffhandReturn.destination(player, entry) < 0
                    // An inverse exchange gives the old hotbar stack back; it frees no player slot.
                    || !allowCurrentMainHand && !entry.displaced.isEmpty()
                    || !allowCurrentMainHand && entry.playerInventorySlot == selectedSlot
                    && OrderedStorageStacks.matches(entry.itemStack, player.getMainHandItem())
                    || requestedItems.contains(entry.itemStack.getItem())
                    || needed.test(entry.itemStack.getItem())
                    || wouldReturnPrintReserve(player, entry, allowCurrentMainHand)) {
                return false;
            }
            return allowRecentlyUsed || currentTick - entry.lastUseTick >= recentUseProtectionTicks;
        };
    }

    static List<OrderedStorageEntry> pressureBatch(LocalPlayer player, List<OrderedStorageEntry> candidates,
                                                    Set<Item> protectedItems, long now, Supplier<Set<Item>> requests) {
        if (candidates.isEmpty()) return List.of();
        Set<Item> localDemand = movingDemand(requests.get());
        var eligible = eligibleReturns(player, protectedItems, now,
                WorkMaterialDemand.RECENT_USE_PROTECTION_TICKS, localDemand != null, false,
                localDemand == null ? WorkMaterialDemand::needs : localDemand::contains);
        return candidates.stream().filter(eligible).sorted(RETURN_ORDER).limit(PRESSURE_BATCH_LIMIT).toList();
    }

    static List<OrderedStorageEntry> followingPressureReturns(LocalPlayer player, List<OrderedStorageEntry> candidates,
                                                               Set<Item> needed, long now, int recentProtection) {
        var eligible = eligibleReturns(player, needed, now, recentProtection, false, false, WorkMaterialDemand::needs);
        return candidates.stream().filter(eligible).sorted(RETURN_ORDER).limit(PRESSURE_BATCH_LIMIT - 1).toList();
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
