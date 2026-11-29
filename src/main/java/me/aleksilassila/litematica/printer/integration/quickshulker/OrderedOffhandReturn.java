package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** Shulker menus do not expose the offhand. Undo only our own confirmed inventory movement. */
final class OrderedOffhandReturn {
    private static final int OFFHAND = 40;
    private int destination = -1;

    boolean handles(OrderedStorageEntry entry) {
        return entry.playerInventorySlot == OFFHAND && entry.offhandSource >= 0;
    }

    static int destination(LocalPlayer player, OrderedStorageEntry entry) {
        var inventory = player.getInventory();
        if (entry.offhandSource < 0 || inventory.getItem(OFFHAND).getCount() > entry.borrowedCount) return -1;
        if (ItemStack.matches(inventory.getItem(entry.offhandSource), entry.previousOffhand)) return entry.offhandSource;
        for (int slot = 9; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (inventory.getItem(slot).isEmpty()) return slot;
        }
        return InventoryUtilsAccessor.getEmptyPickBlockableHotbarSlot(inventory);
    }

    boolean start(Minecraft client, OrderedStorageEntry entry, OrderedStorageDrain drain) {
        var player = client.player;
        int target = destination(player, entry);
        if (target < 0 || !OrderedStorageTracking.isValid(player, entry)) return false;
        var inventory = player.getInventory();
        int from = player.inventoryMenu.findSlot(inventory, OFFHAND).orElse(-1);
        int to = player.inventoryMenu.findSlot(inventory, target).orElse(-1);
        if (from < 0 || to < 0) return false;
        destination = target;
        drain.begin(client, player.inventoryMenu, from, List.of(to), true);
        return true;
    }

    boolean finish(LocalPlayer player, OrderedStorageDrain drain, RestoreSession<OrderedStorageEntry> session,
                   StoppedWorkReturns stopped) {
        if (destination < 0) return false;
        var entry = session.clearPending();
        if (drain.restored() && entry != null) {
            entry.playerInventorySlot = destination;
            stopped.moved(entry, destination, player);
        }
        reset();
        return true;
    }

    void reset() { destination = -1; }
}
