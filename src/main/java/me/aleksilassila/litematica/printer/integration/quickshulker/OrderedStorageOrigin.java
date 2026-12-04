package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import me.aleksilassila.litematica.printer.integration.containersync.ContainerSyncPlan;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/** Shared only by withdrawals whose box position, components and successive contents match. */
final class OrderedStorageOrigin {
    private static final int BOX_SLOTS = 27;
    final int inventoryMenuSlot;
    private final ItemStack box;
    private List<ItemStack> contents;
    private ItemStack lastSeenBox = ItemStack.EMPTY;

    private OrderedStorageOrigin(int inventoryMenuSlot, ItemStack box) {
        this.inventoryMenuSlot = inventoryMenuSlot;
        this.box = withoutContents(box);
    }

    static OrderedStorageOrigin afterWithdrawal(OrderedStorageEntry entry, List<OrderedStorageEntry> tracked,
                                               AbstractContainerMenu menu) {
        if (entry.shulkerStack.isEmpty() || entry.shulkerSnapshot.size() != BOX_SLOTS
                || entry.sourceContainerSlot >= BOX_SLOTS || menu.slots.size() < BOX_SLOTS) return null;
        // Only the most recent withdrawals at this position can establish a continuous box history.
        OrderedStorageOrigin origin = null;
        for (int i = tracked.size() - 1; i >= 0; i--) {
            var previous = tracked.get(i);
            if (previous.originalBoxSlot != entry.originalBoxSlot) continue;
            if (previous.origin != null && previous.origin.matchesBox(entry.shulkerStack)
                    && previous.origin.matchesContents(entry.shulkerSnapshot)) origin = previous.origin;
            break;
        }
        if (origin == null) origin = new OrderedStorageOrigin(entry.originalBoxSlot, entry.shulkerStack);
        origin.recordContents(menu);
        return origin;
    }

    static int reservedSourceSlots(List<OrderedStorageEntry> trackedItems, int boxSlot, ItemStack box, List<ItemStack> contents) {
        int slots = 0;
        OrderedStorageOrigin matched = null;
        for (var entry : trackedItems) {
            if (entry.originalBoxSlot != boxSlot || entry.origin == null || entry.displaced.isEmpty()
                    || entry.sourceContainerSlot >= contents.size()) continue;
            if (entry.origin != matched) {
                if (!entry.origin.matchesBox(box) || !entry.origin.matchesStoredContents(contents)) continue;
                matched = entry.origin;
            }
            if (ItemStack.matches(contents.get(entry.sourceContainerSlot), entry.displaced)) {
                slots |= 1 << entry.sourceContainerSlot;
            }
        }
        return slots;
    }

    static OrderedStorageEntry storedCounterpart(List<OrderedStorageEntry> tracked, LocalPlayer player, int boxSlot,
                                               ItemStack box, List<ItemStack> contents, int source) {
        for (var entry : tracked) {
            if (entry.originalBoxSlot == boxSlot && entry.sourceContainerSlot == source && entry.origin != null
                    && ItemStack.matches(entry.displaced, contents.get(source))
                    && entry.origin.matchesBox(box) && entry.origin.matchesStoredContents(contents)
                    && entry.acceptsRemainder(player.getInventory().getItem(entry.playerInventorySlot))) return entry;
        }
        return null;
    }

    private static ItemStack withoutContents(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.remove(DataComponents.CONTAINER);
        return copy;
    }

    boolean matchesBox(ItemStack stack) {
        return stack.is(box.getItem()) && ItemStack.matches(box, withoutContents(stack));
    }

    boolean matchesContents(List<ItemStack> items) {
        return ContainerSyncPlan.matches(contents, items);
    }

    boolean matchesStoredContents(List<ItemStack> stored) {
        // MaLiLib's compact read preserves slots and omits trailing empty space.
        if (stored.size() > BOX_SLOTS) return false;
        for (int i = 0; i < BOX_SLOTS; i++) {
            if (!ItemStack.matches(contents.get(i), i < stored.size() ? stored.get(i) : ItemStack.EMPTY)) return false;
        }
        return true;
    }

    private static boolean matchesMenu(List<ItemStack> expected, AbstractContainerMenu menu) {
        if (expected.size() != BOX_SLOTS) return false;
        for (int i = 0; i < BOX_SLOTS; i++) {
            if (!ItemStack.matches(expected.get(i), menu.getSlot(i).getItem())) return false;
        }
        return true;
    }

    private void recordContents(AbstractContainerMenu menu) {
        contents = menu.slots.subList(0, BOX_SLOTS).stream().map(slot -> slot.getItem().copy()).toList();
    }

    boolean matchesCarriedBox(LocalPlayer player) {
        if (inventoryMenuSlot < 0 || inventoryMenuSlot >= player.inventoryMenu.slots.size()) return false;
        var slot = player.inventoryMenu.getSlot(inventoryMenuSlot);
        var carriedBox = slot.getItem();
        return slot.container == player.getInventory() && matchesBox(carriedBox)
                && matchesContents(OrderedStorageStacks.snapshotShulker(carriedBox));
    }

    boolean matchesOpenBox(LocalPlayer player, AbstractContainerMenu menu) {
        return matchesOpenContents(menu) && matchesCarriedBox(player);
    }

    boolean matchesOpenContents(AbstractContainerMenu menu) { return matchesMenu(contents, menu); }

    void confirmCounterpartTaken(OrderedStorageEntry entry, AbstractContainerMenu menu) {
        var updated = new ArrayList<>(contents);
        if (ItemStack.matches(updated.set(entry.sourceContainerSlot, ItemStack.EMPTY), entry.displaced)
                && matchesMenu(updated, menu)) {
            contents = updated;
            entry.displaced = ItemStack.EMPTY;
        }
    }

    boolean beginReturn(LocalPlayer player, AbstractContainerMenu menu) {
        if (!matchesOpenBox(player, menu)) return false;
        lastSeenBox = player.inventoryMenu.getSlot(inventoryMenuSlot).getItem().copy();
        return true;
    }

    boolean confirmReturn(LocalPlayer player, AbstractContainerMenu menu) {
        var carriedBox = player.inventoryMenu.getSlot(inventoryMenuSlot).getItem();
        if (!ItemStack.matches(lastSeenBox, carriedBox)) {
            // Some servers update the inventory box with each click, others only on close.
            // Any independently changed box must not inherit this menu's outstanding returns.
            if (!matchesBox(carriedBox) || !matchesMenu(OrderedStorageStacks.snapshotShulker(carriedBox), menu)) return false;
            lastSeenBox = carriedBox.copy();
        }
        recordContents(menu);
        return true;
    }

    void confirmPartialReturn(LocalPlayer player, AbstractContainerMenu menu, List<OrderedStorageEntry> returned) {
        if (lastSeenBox.isEmpty()) return;
        var expected = new ArrayList<>(contents);
        for (var entry : returned) {
            if (entry.origin != this || !expected.get(entry.sourceContainerSlot).isEmpty()) return;
            expected.set(entry.sourceContainerSlot, menu.getSlot(entry.sourceContainerSlot).getItem());
        }
        // Only the verified original slots may have changed. A correction elsewhere, or a
        // replaced carried box, cannot establish a new identity for the outstanding loans.
        if (matchesMenu(expected, menu)) confirmReturn(player, menu);
    }

    OrderedStorageEntry nextReturn(List<OrderedStorageEntry> tracked, LocalPlayer player,
                                   AbstractContainerMenu menu, long now, int recentUseProtection,
                                   Set<net.minecraft.world.item.Item> requested, boolean allowCurrentMainHand) {
        return OrderedStoragePolicy.selectRestoreCandidate(player, openReturnCandidates(tracked, player, menu, null),
                requested, now, recentUseProtection, false, allowCurrentMainHand);
    }

    private List<OrderedStorageEntry> openReturnCandidates(List<OrderedStorageEntry> tracked, LocalPlayer player,
                                                           AbstractContainerMenu menu, OrderedStorageEntry excluded) {
        var candidates = new ArrayList<OrderedStorageEntry>();
        for (var entry : tracked) {
            if (entry == excluded || entry.origin != this || entry.playerInventorySlot >= 36
                    || entry.attemptedShulkerMenuSlots.contains(inventoryMenuSlot)
                    || !OrderedStorageTracking.isValid(player, entry)) continue;
            var stack = player.getInventory().getItem(entry.playerInventorySlot);
            var original = menu.getSlot(entry.sourceContainerSlot);
            int playerSlot = entry.displaced.isEmpty() ? -1 : OrderedStorageStacks.findPlayerInventoryMenuSlot(menu, entry);
            if (playerSlot >= 0 && OrderedStorageStacks.canExchangeDisplaced(player, menu, menu.getSlot(playerSlot), entry)
                    || OrderedStorageStacks.availableCapacity(original, stack) >= stack.getCount()
                    && original.getMaxStackSize(stack) >= original.getItem().getCount() + stack.getCount()) {
                candidates.add(entry);
            }
        }
        return candidates;
    }

    static List<OrderedStorageEntry> availableInSource(List<OrderedStorageEntry> trackedItems, LocalPlayer player,
                                                       int boxSlot, ItemStack box, List<ItemStack> contents) {
        var candidates = new ArrayList<OrderedStorageEntry>();
        OrderedStorageOrigin verified = null;
        for (var entry : trackedItems) {
            if (entry.originalBoxSlot != boxSlot || entry.origin == null || !entry.displaced.isEmpty()
                    || entry.playerInventorySlot < 0 || entry.playerInventorySlot >= 36
                    || entry.sourceContainerSlot < 0 || entry.sourceContainerSlot >= 27
                    || entry.sourceContainerSlot < contents.size() && !contents.get(entry.sourceContainerSlot).isEmpty()
                    || entry.attemptedShulkerMenuSlots.contains(boxSlot)
                    || !entry.acceptsRemainder(player.getInventory().getItem(entry.playerInventorySlot))) continue;
            if (entry.origin != verified && (!entry.origin.matchesBox(box) || !entry.origin.matchesStoredContents(contents))) continue;
            verified = entry.origin;
            candidates.add(entry);
        }
        return candidates;
    }

    List<OrderedStorageEntry> pressureBatch(OrderedStorageEntry statistics, List<OrderedStorageEntry> trackedItems,
                                            LocalPlayer player, AbstractContainerMenu menu, long now,
                                            int recentProtection, Set<net.minecraft.world.item.Item> needed) {
        if (statistics == null) return List.of();
        var batch = new ArrayList<OrderedStorageEntry>();
        batch.add(statistics);
        batch.addAll(OrderedStoragePolicy.followingPressureReturns(player,
                openReturnCandidates(trackedItems, player, menu, statistics), needed, now, recentProtection));
        return batch;
    }

    static OrderedStorageOrigin beginOwnedReturn(OrderedStorageEntry entry, QuickShulkerContainerSession session,
                                                LocalPlayer player, AbstractContainerMenu menu) {
        var origin = entry.origin;
        return origin != null && entry.shulkerInventoryMenuSlot == origin.inventoryMenuSlot
                && session.ownsCurrentMenu() && origin.beginReturn(player, menu) ? origin : null;
    }
}
