package me.aleksilassila.litematica.printer.utils;

import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.function.IntFunction;

/** Recovers from an older inventory packet overwriting a locally predicted material swap. */
public final class PrintInventorySync {
    private static final String RECOVERY_OWNER = "print_inventory_recovery";
    private static final long RECOVERY_TIMEOUT_NANOS = 10_000_000_000L;
    private final Minecraft client;
    private final PredictedInventorySlots slots = new PredictedInventorySlots();
    private LocalPlayer player;
    private ClientLevel level;
    private Connection connection;
    private InventoryRecoveryFence.Ticket recovery;
    private ActionPort recoveryBroker;
    private Runnable afterRecovery;
    private Runnable recoveredAction;
    private long recoveryStarted;
    private boolean snapshotSeen;

    PrintInventorySync(Minecraft client) {
        this.client = client;
    }

    public void recordSwap(int source, ItemStack sourceAfter, int hotbar, ItemStack hotbarAfter, boolean printing) {
        if (!printing && !this.slots.isWatching()) return;
        var listener = this.client.getConnection();
        if (listener == null || this.client.player == null) return;
        if (!this.inCurrentScope()) {
            if (!printing) return;
            this.player = this.client.player;
            this.level = this.client.level;
            this.connection = listener.getConnection();
        }
        this.slots.predict(source, sourceAfter);
        this.slots.predict(hotbar, hotbarAfter);
    }

    public boolean isConflicted() {
        return this.slots.isConflicted() && this.inCurrentScope();
    }

    public long conflictGeneration() {
        return this.isConflicted() ? this.slots.conflictGeneration() : -1L;
    }

    /** Accepts the final full snapshot of an owned menu after its ordered receipt. */
    public boolean acceptConfirmedMenuSnapshot(long generation, AbstractContainerMenu menu, List<ItemStack> items,
                                               IntFunction<ItemStack> changedSlotInitial) {
        if (generation < 0 || this.conflictGeneration() != generation || this.recovery != null
                || this.player.containerMenu != menu || items.size() != menu.slots.size() || !menu.getCarried().isEmpty()) return false;
        return this.slots.acceptConfirmedSnapshot(generation, slot -> this.appliedStack(menu, items, slot), slot -> {
            var index = menu.findSlot(this.player.getInventory(), slot);
            return index.isPresent() ? changedSlotInitial.apply(index.getAsInt()) : null;
        });
    }

    private @Nullable ItemStack appliedStack(AbstractContainerMenu menu, List<ItemStack> items, int slot) {
        var inventory = this.player.getInventory();
        var index = menu.findSlot(inventory, slot);
        if (index.isEmpty()) return null;
        ItemStack stack = items.get(index.getAsInt());
        return ItemStack.matches(stack, inventory.getItem(slot)) ? stack : null;
    }

    public void placed(int sequence) {
        if (sequence < 0 || !this.slots.isWatching() || !this.inCurrentScope()) return;
        if (this.player.getMainHandItem().isEmpty()) {
            this.slots.consumedLast(InventoryUtils.getSelectedSlot(this.player.getInventory()));
        }
        this.slots.bindPlacement(sequence);
    }

    public void observeInventorySlot(int slot, ItemStack stack) {
        if (this.slots.isWatching() && this.inCurrentScope()) this.slots.observe(slot, stack);
    }

    public void observeMenuSlot(int containerId, int slot, ItemStack stack) {
        if (this.slots.isWatching() && this.inCurrentScope() && containerId == this.player.inventoryMenu.containerId) {
            this.observePlayerMenuSlot(slot, stack);
        }
    }

    public void observeContent(int containerId, List<ItemStack> items, ItemStack cursor) {
        if (!this.slots.isWatching() || !this.inCurrentScope()) return;
        var menu = this.player.inventoryMenu;
        if (containerId != menu.containerId || items.size() != menu.slots.size()) return;
        if (this.player.containerMenu == menu && cursor.isEmpty() && menu.getCarried().isEmpty()) {
            if (this.recovery != null) {
                this.snapshotSeen = true;
            } else if (this.slots.isConflicted()) {
                // Vanilla can send progressively newer full states for a burst of swaps.
                this.slots.reconcileFullSnapshot(slot -> this.appliedStack(menu, items, slot));
                return;
            }
        }
        for (int slot = 0; slot < items.size() && !this.slots.isConflicted(); slot++) {
            this.observePlayerMenuSlot(slot, items.get(slot));
        }
    }

    private void observePlayerMenuSlot(int slot, ItemStack stack) {
        var menu = this.player.inventoryMenu;
        if (slot < 0 || slot >= menu.slots.size()) return;
        var mapped = menu.getSlot(slot);
        if (mapped.container == this.player.getInventory()) this.slots.observe(mapped.getContainerSlot(), stack);
    }

    public void requestRecovery(ActionPort broker, @Nullable Runnable afterRecovery) {
        if (!this.isConflicted() || this.recovery != null || !this.connection.isConnected()) return;
        var snapshot = InventorySyncPackets.createPlayerInventoryFullSync(this.player);
        if (snapshot == null || TakeItOutUtils.isAwaitingStack()) return;
        if (!broker.tryAcquire(RECOVERY_OWNER, EnumSet.of(ResourceLease.INVENTORY, ResourceLease.MAIN_HAND,
                ResourceLease.CONTAINER), RECOVERY_TIMEOUT_NANOS)) return;
        this.recoveryBroker = broker;
        this.afterRecovery = afterRecovery;
        this.recoveryStarted = System.nanoTime();
        // Watch only inputs after our own query. Both sends are ordered regular connection writes.
        var listener = this.client.getConnection();
        listener.send(snapshot);
        this.recovery = InventoryRecoveryFence.prepare(this.connection);
        this.snapshotSeen = false;
        listener.send(this.recovery.packet());
    }

    public void tick() {
        if (this.recovery != null && System.nanoTime() - this.recoveryStarted >= RECOVERY_TIMEOUT_NANOS) {
            this.endRecovery();
        }
    }

    public void onRuntimeEvent(RuntimeEvent event) {
        if (event instanceof RuntimeEvent.EpochChanged) {
            this.endRecovery();
            this.recoveredAction = null;
            this.inCurrentScope();
            return;
        }
        if (!this.slots.isWatching() || !this.inCurrentScope()) return;
        if (event instanceof RuntimeEvent.BlockActionAcknowledged ack && ack.connection() == this.connection) {
            this.slots.acknowledgePlacement(ack.sequence());
        } else if (event instanceof RuntimeEvent.InventorySynchronized reply && reply.connection() == this.connection
                && this.recovery != null && this.recovery.complete()) {
            if (this.snapshotSeen && !this.recovery.invalidated() && this.player.containerMenu == this.player.inventoryMenu
                    && this.player.inventoryMenu.getCarried().isEmpty()) {
                this.slots.clear();
                this.recoveredAction = this.afterRecovery;
            }
            this.endRecovery();
        }
    }

    /** Called after all inventory receipt subscribers have released their resources. */
    public void runRecoveryContinuation() {
        Runnable action = this.recoveredAction;
        this.recoveredAction = null;
        if (action != null && this.inCurrentScope()) action.run();
    }

    private void endRecovery() {
        if (this.recoveryBroker != null) this.recoveryBroker.releaseOwner(RECOVERY_OWNER);
        this.recoveryBroker = null;
        this.recovery = null;
        this.afterRecovery = null;
        this.snapshotSeen = false;
    }

    private boolean inCurrentScope() {
        var listener = this.client.getConnection();
        if (this.player == this.client.player && this.level == this.client.level
                && listener != null && this.connection == listener.getConnection()) return true;
        if (this.player != null) {
            this.slots.clear();
            this.endRecovery();
            this.player = null;
            this.level = null;
            this.connection = null;
        }
        return false;
    }
}
