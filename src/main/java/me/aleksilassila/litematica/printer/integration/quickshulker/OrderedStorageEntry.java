package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/** Mutable tracking record for one stack borrowed from a shulker box. */
final class OrderedStorageEntry {
    final ItemStack itemStack;
    final ItemStack shulkerStack;
    final List<ItemStack> shulkerSnapshot;
    final Set<Integer> attemptedShulkerMenuSlots = new HashSet<>();
    final int sourceContainerSlot;
    final int borrowedCount;
    final int originalBoxSlot;
    OrderedStorageOrigin origin;
    ItemStack displaced = ItemStack.EMPTY;
    int offhandSource = -1;
    ItemStack previousOffhand = ItemStack.EMPTY;
    StoppedWorkReturns.Scope borrowedIn;
    int shulkerInventoryMenuSlot;
    int playerInventorySlot;
    long lastUseTick;

    OrderedStorageEntry(
            ItemStack itemStack,
            ItemStack shulkerStack,
            int sourceContainerSlot,
            int shulkerInventoryMenuSlot,
            int playerInventorySlot,
            long currentTick
    ) {
        this.borrowedCount = itemStack.getCount();
        this.itemStack = itemStack.copy();
        this.itemStack.setCount(1);
        this.shulkerStack = shulkerStack == null ? ItemStack.EMPTY : shulkerStack.copy();
        if (!this.shulkerStack.isEmpty()) {
            this.shulkerStack.setCount(1);
        }
        this.shulkerSnapshot = OrderedStorageStacks.snapshotShulker(shulkerStack);
        this.sourceContainerSlot = sourceContainerSlot;
        this.originalBoxSlot = shulkerInventoryMenuSlot;
        this.shulkerInventoryMenuSlot = shulkerInventoryMenuSlot;
        this.playerInventorySlot = playerInventorySlot;
        this.lastUseTick = currentTick;
    }

    void markUsed(long currentTick) {
        this.lastUseTick = currentTick;
    }

    boolean acceptsRemainder(ItemStack stack) {
        return stack.getCount() <= borrowedCount && OrderedStorageStacks.matches(itemStack, stack);
    }

    record WholeReturn(OrderedStorageEntry entry, int playerSlot, ItemStack stack) {
        boolean overlaps(WholeReturn other) {
            return playerSlot == other.playerSlot || entry.sourceContainerSlot == other.entry.sourceContainerSlot;
        }
    }

    /** A number-key batch can put the whole remainder back only into its empty original slot. */
    WholeReturn wholeReturn(Inventory inventory, AbstractContainerMenu menu) {
        if (sourceContainerSlot < 0 || sourceContainerSlot >= 27 || !displaced.isEmpty()
                || !menu.getSlot(sourceContainerSlot).getItem().isEmpty()) return null;
        int from = menu.findSlot(inventory, playerInventorySlot).orElse(-1);
        if (from < 0) return null;
        var stack = menu.getSlot(from).getItem();
        return acceptsRemainder(stack) ? new WholeReturn(this, from, stack.copy()) : null;
    }
}
