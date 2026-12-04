package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/** Only stacks actually borrowed in this client session are eligible after WORK is turned off. */
final class StoppedWorkReturns {
    private static final long INVENTORY_SYNC_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    record Scope(LocalPlayer player, ClientLevel level, ClientPacketListener connection) {
        Scope(Minecraft client) { this(client.player, client.level, client.getConnection()); }
        boolean current(Minecraft client) {
            return player != null && player == client.player && level != null && level == client.level
                    && connection != null && connection == client.getConnection();
        }
    }
    private record Remainder(int slot, int count, boolean settlingSwap) {}
    private final Map<OrderedStorageEntry, Remainder> remainders = new IdentityHashMap<>();
    private Scope borrowedIn, stoppedIn;
    private boolean awaitingWithdrawal;
    private InventorySyncPackets.SyncFence inventoryFence;
    private long inventoryRequestTime;
    private boolean inventorySnapshotSeen;

    void noteWithdrawal(Minecraft client, OrderedStorageEntry entry) {
        if (client.player != null && client.level != null && client.getConnection() != null
                && (borrowedIn == null || !borrowedIn.current(client))) borrowedIn = new Scope(client);
        if (borrowedIn != null && borrowedIn.current(client)) entry.borrowedIn = borrowedIn;
        if (stoppedIn != null && stoppedIn.current(client)) freeze(entry, null);
    }

    boolean begin(Minecraft client, List<OrderedStorageEntry> entries, boolean pendingWithdrawal, boolean synchronizeInventory,
                  IntFunction<ItemStack> beforeWithdrawal) {
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue() || !Configs.Placement.STORE_ORDERLY.getBooleanValue()) return false;
        if (stoppedIn != null) {
            if (stoppedIn.current(client) && stoppedIn.player().isAlive()) return true;
            disable(entries);
            return false;
        }
        if (client.player == null || client.level == null || client.getConnection() == null
                || !client.player.isAlive() || entries.isEmpty() && !pendingWithdrawal) return false;
        entries.removeIf(entry -> entry.borrowedIn == null || !entry.borrowedIn.current(client));
        if (entries.isEmpty() && !pendingWithdrawal) return false;
        stoppedIn = new Scope(client);
        awaitingWithdrawal = pendingWithdrawal;
        for (var entry : entries) {
            freeze(entry, pendingWithdrawal ? beforeWithdrawal.apply(entry.playerInventorySlot) : null);
        }
        if (synchronizeInventory && !pendingWithdrawal) this.requestInventorySnapshot(client);
        return true;
    }

    private void requestInventorySnapshot(Minecraft client) {
        var snapshot = InventorySyncPackets.createPlayerInventoryFullSync(client.player);
        var listener = client.getConnection();
        if (snapshot == null || listener == null || listener.getConnection() == null) return;
        listener.send(snapshot);
        this.inventoryFence = InventorySyncPackets.prepareFence(listener.getConnection());
        this.inventoryRequestTime = System.nanoTime();
        this.inventorySnapshotSeen = false;
        listener.send(this.inventoryFence.packet());
    }

    void observeInventorySnapshot(Minecraft client, int containerId, int slotCount, ItemStack cursor) {
        if (!this.waitingForInventory() || !this.stoppedIn.current(client)) return;
        var menu = client.player.inventoryMenu;
        if (client.player.containerMenu == menu && menu.containerId == containerId
                && menu.slots.size() == slotCount && cursor.isEmpty() && menu.getCarried().isEmpty()) {
            this.inventorySnapshotSeen = true;
        }
    }

    private boolean waitingForInventory() { return this.inventoryFence != null; }

    private void freeze(OrderedStorageEntry entry, ItemStack beforeSwap) {
        int slot = entry.playerInventorySlot;
        ItemStack stack = beforeSwap == null ? stoppedIn.player().getInventory().getItem(slot) : beforeSwap;
        int count = OrderedStorageStacks.matches(entry.itemStack, stack) ? stack.getCount() : 0;
        // An already merged stack includes personal stock. A later decrease cannot prove ownership.
        remainders.put(entry, new Remainder(slot, count <= entry.borrowedCount ? count : -1, beforeSwap != null));
    }

    boolean active(Minecraft client, List<OrderedStorageEntry> entries, boolean pendingRestore,
                   OrderedStorageEntry inFlight) {
        if (stoppedIn == null) return false;
        if (!stoppedIn.current(client) || !stoppedIn.player().isAlive()) {
            entries.clear();
            end();
            return false;
        }
        if (this.waitingForInventory()) {
            if (!this.inventoryFence.complete()) {
                if (System.nanoTime() - this.inventoryRequestTime >= INVENTORY_SYNC_TIMEOUT_NANOS) disable(entries);
                return this.stoppedIn != null;
            }
            // Earlier full states can expose the intermediate slots of a burst of player SWAPs.
            // Only the ordered snapshot permits checking the frozen loan limits again.
            var player = this.stoppedIn.player();
            if (!this.inventorySnapshotSeen || !this.inventoryFence.inputUnchanged()
                    || player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()) {
                disable(entries);
                return false;
            }
            this.inventoryFence = null;
        }
        // A submitted withdrawal can temporarily swap two occupied player slots before rolling them back.
        entries.removeIf(entry -> entry != inFlight && !accepts(entry, stoppedIn.player(), true));
        if (!awaitingWithdrawal && entries.isEmpty() && !pendingRestore) end();
        return stoppedIn != null;
    }

    private boolean accepts(OrderedStorageEntry entry, LocalPlayer player, boolean allowSettlingSwap) {
        Remainder remaining = remainders.get(entry);
        if (remaining == null || remaining.slot() != entry.playerInventorySlot) return false;
        if (allowSettlingSwap && awaitingWithdrawal && remaining.settlingSwap()) return true;
        var stack = player.getInventory().getItem(remaining.slot());
        if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, entry.itemStack)) return false;
        int count = stack.getCount();
        if (count > remaining.count()) return false;
        if (count < remaining.count()) remainders.put(entry, new Remainder(remaining.slot(), count, false));
        return true;
    }

    int sourceSlot(OrderedStorageEntry entry, LocalPlayer player, AbstractContainerMenu menu) {
        if (this.waitingForInventory() || !accepts(entry, player, false)) return -1;
        return menu.findSlot(player.getInventory(), entry.playerInventorySlot).orElse(-1);
    }

    static int originalBoxSlot(OrderedStorageEntry entry, LocalPlayer player) {
        if (entry == null || player == null || entry.origin == null
                || entry.origin.inventoryMenuSlot != entry.originalBoxSlot
                || entry.attemptedShulkerMenuSlots.contains(entry.originalBoxSlot)) return -1;
        return entry.origin.matchesCarriedBox(player) ? entry.originalBoxSlot : -1;
    }

    static boolean hasScreen(Minecraft client) {
        //#if MC > 260100
        //$$ return client.gui.screen() != null;
        //#else
        return client.screen != null;
        //#endif
    }

    boolean canOpen(Minecraft client) {
        if (this.waitingForInventory() || hasScreen(client)) return false;
        var using = client.player.getUseItem();
        return (using == null || using.isEmpty()) && client.player.containerMenu.getCarried().isEmpty();
    }

    void finishWithdrawal() { awaitingWithdrawal = false; }
    void moved(OrderedStorageEntry entry, int destination, LocalPlayer player) {
        var previous = remainders.get(entry);
        if (previous == null || previous.count() < 0 || destination < 0 || destination >= 36) return;
        boolean fromOffhand = previous.slot() == 40;
        if (!fromOffhand && !(awaitingWithdrawal && previous.settlingSwap())) return;
        // The server has confirmed that this exact stack moved while the stop fence was settling.
        int limit = fromOffhand && previous.count() == 0 ? entry.borrowedCount : previous.count();
        remainders.put(entry, new Remainder(destination,
                Math.min(limit, player.getInventory().getItem(destination).getCount()), false));
    }
    void disable(List<OrderedStorageEntry> entries) { if (stoppedIn != null) entries.clear(); end(); }
    void end() {
        stoppedIn = null;
        this.inventoryFence = null;
        finishWithdrawal();
        remainders.clear();
    }
    void reset() { end(); borrowedIn = null; }

    boolean activeIfEnabled(Minecraft client, List<OrderedStorageEntry> entries, boolean pending,
                            OrderedStorageEntry draining) {
        if (!Configs.Placement.QUICK_SHULKER.getBooleanValue() || !Configs.Placement.STORE_ORDERLY.getBooleanValue()) {
            disable(entries);
            return false;
        }
        return active(client, entries, pending, draining);
    }
}
