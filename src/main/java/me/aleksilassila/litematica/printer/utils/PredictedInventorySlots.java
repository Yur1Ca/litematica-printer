package me.aleksilassila.litematica.printer.utils;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.Arrays;
import java.util.function.IntFunction;

/** Item identity at both ends of player-menu swaps that are still in flight. */
final class PredictedInventorySlots {
    private final ItemStack[] expected = new ItemStack[Inventory.SLOT_OFFHAND + 1];
    private boolean watching;
    private boolean conflicted;
    private long generation;
    private int placementSequence = -1;
    private long depletedSlots;

    void predict(int slot, ItemStack stack) {
        if (slot < 0 || slot >= this.expected.length) return;
        this.expected[slot] = stack.copyWithCount(1);
        this.depletedSlots &= ~(1L << slot);
        this.watching = true;
        this.placementSequence = -1;
        this.generation++;
    }

    boolean observe(int slot, ItemStack actual) {
        if (this.watching && slot >= 0 && slot < this.expected.length) {
            if (this.expected[slot] != null && !this.matchesPrediction(slot, actual)) {
                this.conflicted = true;
            }
        }
        return this.conflicted;
    }

    void bindPlacement(int sequence) {
        if (this.watching && this.placementSequence < 0) this.placementSequence = sequence;
    }

    void consumedLast(int slot) {
        if (slot >= 0 && slot < this.expected.length && this.expected[slot] != null
                && (this.depletedSlots & (1L << slot)) == 0) {
            this.depletedSlots |= 1L << slot;
            this.generation++;
        }
    }

    void acknowledgePlacement(int sequence) {
        if (!this.conflicted && this.placementSequence >= 0 && sequence >= this.placementSequence) this.clear();
    }

    boolean isWatching() { return this.watching; }

    boolean isConflicted() { return this.conflicted; }

    long conflictGeneration() { return this.conflicted ? this.generation : -1L; }

    void reconcileFullSnapshot(IntFunction<ItemStack> snapshot) {
        for (int slot = 0; slot < this.expected.length; slot++) {
            if (this.expected[slot] != null && !this.matchesPrediction(slot, snapshot.apply(slot))) return;
        }
        this.conflicted = false;
    }

    boolean acceptConfirmedSnapshot(long generation, IntFunction<ItemStack> snapshot, IntFunction<ItemStack> changedInitial) {
        if (!this.conflicted || generation != this.generation) return false;
        var accepted = new ItemStack[this.expected.length];
        for (int slot = 0; slot < this.expected.length; slot++) {
            if (this.expected[slot] == null) continue;
            ItemStack stack = snapshot.apply(slot);
            if (stack == null || !this.matchesPrediction(slot, stack) && !this.matchesPrediction(slot, changedInitial.apply(slot))) {
                return false;
            }
            accepted[slot] = stack;
        }
        // A correction after closing the box can still invalidate one of these slots.
        for (int slot = 0; slot < accepted.length; slot++) {
            if (accepted[slot] != null) this.expected[slot] = accepted[slot].copyWithCount(1);
        }
        this.conflicted = false;
        this.placementSequence = -1;
        this.depletedSlots = 0L;
        this.generation++;
        return true;
    }

    private boolean matchesPrediction(int slot, ItemStack actual) {
        return actual != null && (actual.isEmpty() && (this.depletedSlots & (1L << slot)) != 0
                || ItemStack.isSameItemSameComponents(this.expected[slot], actual));
    }

    void clear() {
        Arrays.fill(this.expected, null);
        this.watching = false;
        this.conflicted = false;
        this.placementSequence = -1;
        this.depletedSlots = 0;
    }
}
