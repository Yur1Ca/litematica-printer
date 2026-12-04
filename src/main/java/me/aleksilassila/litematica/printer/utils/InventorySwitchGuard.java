package me.aleksilassila.litematica.printer.utils;

import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.function.LongSupplier;

public final class InventorySwitchGuard {
    // Inventory clicks are client-predicted. Keep a short recovery window for a delayed packet,
    // but do not freeze the whole printer for a full second when the prediction was rejected.
    private static final int MAX_SETTLE_TICKS = 4;
    private final Minecraft client;
    private final LongSupplier tickClock;
    private final PrintInventorySync printInventory;
    private Item pendingItem;
    private int pendingDamage = -1;
    private ItemStack selectedTool;
    private int selectedHotbarSlot;
    private long generation;
    private final SwitchConfirmationWindow confirmationWindow = new SwitchConfirmationWindow(MAX_SETTLE_TICKS);

    public InventorySwitchGuard(Minecraft client, LongSupplier tickClock) {
        this.client = client;
        this.tickClock = tickClock;
        this.printInventory = new PrintInventorySync(client);
    }

    public PrintInventorySync printInventory() { return this.printInventory; }

    public void reset() {
        clear();
    }

    public boolean markSwitchIfNeeded(Item item) {
        return item != null && begin(item, -1);
    }

    /** Records a tool switch where two stacks may contain the same item but different durability. */
    public boolean markSwitchIfNeeded(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return begin(stack.getItem(), stack.isDamageableItem() ? stack.getDamageValue() : -1);
    }

    /** A verified hotbar selection moves no stack. Its next slot update may report wear from a previous break. */
    public void markHotbarToolSelection(int slot, ItemStack stack) {
        if (markSwitchIfNeeded(stack)) {
            this.selectedHotbarSlot = slot;
            this.selectedTool = stack.copy();
        }
    }

    private boolean begin(Item item, int damage) {
        this.pendingItem = item;
        this.pendingDamage = damage;
        this.selectedTool = null;
        this.generation++;
        this.confirmationWindow.begin(this.tickClock.getAsLong());
        return true;
    }

    public boolean isWaiting() {
        if (!this.confirmationWindow.isActive()) {
            return false;
        }
        return this.confirmationWindow.isWaiting(this.tickClock.getAsLong(), this.isMainHandReady());
    }

    /** Identifies the current predicted switch without approving a later one. */
    public long receipt() { return this.pendingItem == null ? -1L : this.generation; }

    public boolean matchesCurrentHand(long receipt) {
        return receipt >= 0 && receipt == this.generation && this.isMainHandReady();
    }

    public boolean confirmReceipt(long receipt) {
        if (receipt < 0L || receipt != this.generation || this.pendingItem == null) return false;
        this.clear();
        return true;
    }

    private void clear() {
        pendingItem = null;
        pendingDamage = -1;
        selectedTool = null;
        this.generation++;
        this.confirmationWindow.clear();
    }

    private boolean isMainHandReady() {
        if (client.player == null || pendingItem == null) {
            return false;
        }
        ItemStack hand = client.player.getMainHandItem();
        if (!hand.is(pendingItem)) return false;
        if (this.selectedTool == null) return this.pendingDamage < 0 || hand.getDamageValue() == this.pendingDamage;
        if (InventoryUtils.getSelectedSlot(client.player.getInventory()) != this.selectedHotbarSlot) return false;
        if (this.pendingDamage >= 0 && hand.getDamageValue() > this.pendingDamage) {
            return ItemStack.matchesIgnoringComponents(this.selectedTool, hand, component -> component == DataComponents.DAMAGE);
        }
        return ItemStack.matches(this.selectedTool, hand);
    }
}
