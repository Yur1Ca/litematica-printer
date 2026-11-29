package me.aleksilassila.litematica.printer.integration.quickshulker;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.AbstractContainerMenu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reconciles borrowed-stack identities with inventory slot movement. */
final class OrderedStorageTracking {
    private OrderedStorageTracking() {
    }

    static OrderedStorageEntry record(List<OrderedStorageEntry> entries, AbstractContainerMenu opened,
                                      ItemStack stack, ItemStack box, int sourceSlot, int boxSlot,
                                      int playerSlot, long tick) {
        return record(entries, opened, stack, box, sourceSlot, boxSlot, playerSlot, tick, null);
    }

    static OrderedStorageEntry record(List<OrderedStorageEntry> entries, AbstractContainerMenu opened,
                                      ItemStack stack, ItemStack box, int sourceSlot, int boxSlot,
                                      int playerSlot, long tick, OrderedStorageOrigin sharedOrigin) {
        if (stack == null || stack.isEmpty() || sourceSlot < 0 || boxSlot < 0 || playerSlot < 0 || playerSlot >= 36)
            return null;
        var entry = new OrderedStorageEntry(stack, box, sourceSlot, boxSlot, playerSlot, tick);
        if (opened != null) {
            entry.origin = sharedOrigin != null ? sharedOrigin : OrderedStorageOrigin.afterWithdrawal(entry, entries, opened);
            // The confirmed slot holds the previous hotbar stack after a direct full-inventory SWAP.
            if (entry.origin != null) entry.displaced = opened.getSlot(sourceSlot).getItem().copy();
        }
        entries.removeIf(previous -> previous.playerInventorySlot == playerSlot);
        entries.add(entry);
        return entry;
    }

    static void move(List<OrderedStorageEntry> entries, RestoreSession<OrderedStorageEntry> session,
                     int oldPlayerSlot, int newPlayerSlot) {
        OrderedStorageEntry moved = null;
        for (OrderedStorageEntry statistics : entries) {
            if (statistics.playerInventorySlot == oldPlayerSlot) {
                moved = statistics;
                break;
            }
        }
        if (moved == null) {
            return;
        }
        if (newPlayerSlot < 0 || newPlayerSlot >= 36) {
            entries.remove(moved);
            if (session.pending() == moved) {
                session.clearPending();
            }
            return;
        }
        OrderedStorageEntry movedRecord = moved;
        entries.removeIf(statistics -> statistics != movedRecord
                && statistics.playerInventorySlot == newPlayerSlot);
        moved.playerInventorySlot = newPlayerSlot;
    }

    static void swapped(List<OrderedStorageEntry> entries, int source, ItemStack previousSource,
                        int hand, ItemStack previousHand) {
        if (entries.isEmpty() || source < 0 || source >= 36 && source != 40) return;
        var fromInventory = findAtSlot(entries, source, previousSource);
        var fromHand = findAtSlot(entries, hand, previousHand);
        moveSwappedStack(fromInventory, source, previousSource, hand, previousHand);
        moveSwappedStack(fromHand, hand, previousHand, source, previousSource);
    }

    private static void moveSwappedStack(OrderedStorageEntry entry, int from, ItemStack previous,
                                         int to, ItemStack displaced) {
        if (entry == null) return;
        if (to == 40) {
            if (previous.getCount() > entry.borrowedCount) return;
            entry.offhandSource = from;
            entry.previousOffhand = displaced.copy();
        }
        entry.playerInventorySlot = to;
    }

    static void markMainHandUsed(List<OrderedStorageEntry> entries, LocalPlayer player, long currentTick) {
        int selectedSlot = me.aleksilassila.litematica.printer.utils.InventoryUtils
                .getSelectedSlot(player.getInventory());
        ItemStack mainHandStack = player.getMainHandItem();
        OrderedStorageEntry statistics = findAtSlot(
                entries, selectedSlot, mainHandStack);
        if (statistics == null) {
            for (OrderedStorageEntry candidate : entries) {
                if (!isValid(player, candidate)
                        && OrderedStorageStacks.matches(candidate.itemStack, mainHandStack)) {
                    candidate.playerInventorySlot = selectedSlot;
                    statistics = candidate;
                    break;
                }
            }
        }
        if (statistics != null) {
            statistics.markUsed(currentTick);
        }
    }

    static void reconcile(List<OrderedStorageEntry> entries, LocalPlayer player, boolean discardAbsent) {
        Set<Integer> claimedSlots = new HashSet<>();
        List<OrderedStorageEntry> unresolved = new ArrayList<>();
        for (var it = entries.iterator(); it.hasNext();) {
            var entry = it.next();
            if (isValid(player, entry)) {
                if (player.getInventory().getItem(entry.playerInventorySlot).getCount() > entry.borrowedCount) {
                    // Later consumption cannot separate the borrower's remainder from the merged personal stack.
                    it.remove();
                    continue;
                }
                if (claimedSlots.add(entry.playerInventorySlot)) continue;
            }
            unresolved.add(entry);
        }
        for (OrderedStorageEntry entry : unresolved) {
            int relocatedSlot = findMatchingInventorySlot(player, entry, claimedSlots);
            if (relocatedSlot >= 0) {
                entry.playerInventorySlot = relocatedSlot;
                claimedSlots.add(relocatedSlot);
            } else if (discardAbsent) {
                entries.remove(entry);
            }
        }
    }

    static OrderedStorageEntry findAtSlot(List<OrderedStorageEntry> entries, int playerSlot, ItemStack stack) {
        for (OrderedStorageEntry entry : entries) {
            if (entry.playerInventorySlot == playerSlot
                    && OrderedStorageStacks.matches(entry.itemStack, stack)) {
                return entry;
            }
        }
        return null;
    }

    static boolean isValid(LocalPlayer player, OrderedStorageEntry entry) {
        return entry.playerInventorySlot >= 0
                && entry.playerInventorySlot < player.getInventory().getContainerSize()
                && OrderedStorageStacks.matches(
                        entry.itemStack,
                        player.getInventory().getItem(entry.playerInventorySlot)
                );
    }

    private static int findMatchingInventorySlot(
            LocalPlayer player,
            OrderedStorageEntry entry,
            Set<Integer> claimedSlots
    ) {
        int selectedSlot = me.aleksilassila.litematica.printer.utils.InventoryUtils
                .getSelectedSlot(player.getInventory());
        if (!claimedSlots.contains(selectedSlot)
                && entry.acceptsRemainder(player.getInventory().getItem(selectedSlot))) {
            return selectedSlot;
        }
        int size = Math.min(36, player.getInventory().getContainerSize());
        for (int slot = 0; slot < size; slot++) {
            if (!claimedSlots.contains(slot)
                    && entry.acceptsRemainder(player.getInventory().getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    static boolean tracks(List<OrderedStorageEntry> trackedItems, LocalPlayer player, boolean predicted,
                          int playerSlot, ItemStack stack) {
        if (findAtSlot(trackedItems, playerSlot, stack) != null) return true;
        if (predicted) {
            for (var entry : trackedItems) {
                if (entry.acceptsRemainder(stack) && !isValid(player, entry)) return true;
            }
        }
        return false;
    }
}
