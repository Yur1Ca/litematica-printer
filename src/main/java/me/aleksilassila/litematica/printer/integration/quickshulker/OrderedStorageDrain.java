package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import me.aleksilassila.litematica.printer.integration.quickshulker.OrderedStorageEntry.WholeReturn;
import me.aleksilassila.litematica.printer.integration.containersync.ContainerSyncPlan;
import me.aleksilassila.litematica.printer.integration.containersync.ContainerSyncTransfer;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

/** Keeps an orderly return's menu and lease alive until all earlier clicks have been synchronized. */
final class OrderedStorageDrain {
    private final BooleanSupplier returnsEnabled;
    private AbstractContainerMenu ownedMenu;
    private AbstractContainerMenu requestedMenu;
    private Object connection;
    private int revision;
    private List<Integer> slots = List.of();
    private ContainerSyncTransfer transfer;
    private boolean needsAttention;
    private boolean restored;
    private ConfirmedMenuBatch pressureBatch;
    private List<WholeReturn> batchReturns = List.of();
    private List<OrderedStorageEntry> confirmedReturns;

    OrderedStorageDrain(BooleanSupplier returnsEnabled) { this.returnsEnabled = returnsEnabled; }

    boolean active() { return ownedMenu != null; }
    boolean waitingForBatchReceipt() { return pressureBatch != null; }
    boolean restored() { return restored; }

    enum Start { READY, SOURCE_CHANGED, NO_SPACE }

    /** Each complete move returns a borrowed stack to its own empty box slot and restores the staging hotbar. */
    boolean startPressureBatch(Minecraft client, AbstractContainerMenu menu, List<OrderedStorageEntry> candidates) {
        if (candidates.size() < 2 || client.getConnection() == null || client.getConnection().getConnection() == null) return false;
        var inventory = client.player.getInventory();
        var scratchSlots = new ArrayList<Integer>();
        for (int index : InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS()) {
            if (QuickShulkerSupport.isSafeHotbarTarget(index, candidates.getFirst().originalBoxSlot, inventory.getItem(index))
                    && InventoryUtilsAccessor.canPickToSlot(inventory, index)) {
                menu.findSlot(inventory, index).ifPresent(scratchSlots::add);
            }
        }
        return !scratchSlots.isEmpty() && startPressureBatch(client, menu, candidates, scratchSlots);
    }

    boolean startPressureBatch(Minecraft client, AbstractContainerMenu menu, List<OrderedStorageEntry> candidates,
                               List<Integer> scratchSlots) {
        var inventory = client.player.getInventory();
        var moves = new ArrayList<WholeReturn>(candidates.size());
        int staged = 0;
        for (var entry : candidates) {
            var move = entry.wholeReturn(inventory, menu);
            if (move == null || moves.stream().anyMatch(move::overlaps)) return false;
            moves.add(move);
            if (entry.playerInventorySlot >= 9) staged++;
        }
        var distinctScratch = staged < 2 ? List.<Integer>of() : scratchSlots.stream().distinct()
                .filter(slot -> moves.stream().noneMatch(move -> move.playerSlot() == slot))
                .limit(staged).toList();
        boolean parallel = staged > 1 && distinctScratch.size() == staged;
        var batch = new ConfirmedMenuBatch(client, menu);
        if (parallel) {
            int lane = 0;
            // Disjoint hands can all be staged before any box slot receives a stack.
            for (var move : moves) {
                if (move.entry().playerInventorySlot < 9) continue;
                if (!batch.stagePlayer(move.playerSlot(), distinctScratch.get(lane++))) {
                    parallel = false;
                    batch = new ConfirmedMenuBatch(client, menu);
                    break;
                }
            }
        }
        int lane = 0;
        for (var move : moves) {
            var entry = move.entry();
            int source = move.playerSlot();
            int target = entry.sourceContainerSlot;
            if (entry.playerInventorySlot < 9) {
                if (!batch.swap(target, source)) return false;
            } else {
                int scratch = parallel ? distinctScratch.get(lane++) : scratchSlots.getFirst();
                if ((!parallel && !batch.stagePlayer(source, scratch))
                        || !batch.swap(target, scratch) || !batch.swap(source, scratch)) return false;
            }
        }
        if (!batch.send()) return false;
        this.ownedMenu = menu;
        this.connection = client.getConnection();
        this.pressureBatch = batch;
        this.batchReturns = moves;
        this.restored = false;
        return true;
    }

    List<OrderedStorageEntry> takeConfirmedReturns() {
        var completed = this.confirmedReturns;
        this.confirmedReturns = null;
        return completed;
    }

    Start startReturn(Minecraft client, AbstractContainerMenu menu, int source,
                      OrderedStorageEntry entry, OrderedStorageOrigin origin) {
        if (source < 0) return Start.SOURCE_CHANGED;
        var slot = menu.getSlot(source);
        var stack = slot.getItem();
        if (!entry.acceptsRemainder(stack)) return Start.SOURCE_CHANGED;
        boolean exchange = origin != null && origin == entry.origin
                && OrderedStorageStacks.canExchangeDisplaced(client.player, menu, slot, entry);
        List<Integer> destinations = exchange ? List.of(entry.sourceContainerSlot)
                : OrderedStorageStacks.buildRestoreDestinations(menu, entry, stack);
        if (!exchange && !OrderedStorageStacks.canFit(menu, destinations, stack)) return Start.NO_SPACE;
        begin(client, menu, source, destinations, exchange);
        return Start.READY;
    }

    void begin(Minecraft client, AbstractContainerMenu menu, int returnSlot, List<Integer> destinations, boolean exchange) {
        this.ownedMenu = menu;
        this.connection = client.getConnection();
        this.requestedMenu = null;
        this.needsAttention = false;
        this.restored = false;
        var selected = new ArrayList<Integer>();
        selected.add(returnSlot);
        int remaining = menu.slots.get(returnSlot).getItem().getCount();
        for (int destination : destinations) {
            if (remaining <= 0) break;
            selected.add(destination);
            remaining -= OrderedStorageStacks.availableCapacity(menu.slots.get(destination), menu.slots.get(returnSlot).getItem());
        }
        this.slots = List.copyOf(selected);
        var initial = snapshot(menu);
        var state = new ArrayList<>(ContainerSyncPlan.copy(initial));
        var cursor = state.get(0).copy();
        state.set(0, ItemStack.EMPTY);
        var steps = new ArrayList<ContainerSyncPlan.Step>();
        var source = menu.slots.get(returnSlot);
        int hotbar = source.getContainerSlot();
        boolean swap = slots.size() == 2 && client.player != null
                && source.container == client.player.getInventory() && (hotbar >= 0 && hotbar < 9 || exchange && hotbar == 40)
                && source.mayPickup(client.player) && (state.get(1).isEmpty() || exchange)
                && menu.slots.get(slots.get(1)).mayPlace(cursor)
                && menu.slots.get(slots.get(1)).getMaxStackSize(cursor) >= cursor.getCount();
        if (swap) {
            // The complete hotbar stack fits the first preferred empty slot. A single vanilla
            // number-key swap has the same final state and never puts the stack on the cursor.
            state.set(0, state.get(1));
            state.set(1, cursor.copy());
            steps.add(new ContainerSyncPlan.Step(1, hotbar, 0, ContainerSyncPlan.copy(state), ItemStack.EMPTY));
        } else if (exchange) {
            steps.add(new ContainerSyncPlan.Step(0, 0, 0, ContainerSyncPlan.copy(state), cursor));
            var displaced = state.set(1, cursor);
            steps.add(new ContainerSyncPlan.Step(1, 0, 0, ContainerSyncPlan.copy(state), displaced));
            state.set(0, displaced);
            steps.add(new ContainerSyncPlan.Step(0, 0, 0, ContainerSyncPlan.copy(state), ItemStack.EMPTY));
        } else {
            steps.add(new ContainerSyncPlan.Step(0, 0, 0, ContainerSyncPlan.copy(state), cursor.copy()));
            for (int i = 1; i < slots.size(); i++) {
                var target = state.get(i);
                int moved = Math.min(cursor.getCount(), OrderedStorageStacks.availableCapacity(menu.slots.get(slots.get(i)), cursor));
                var after = cursor.copy();
                after.setCount(target.getCount() + moved);
                state.set(i, after);
                cursor.shrink(moved);
                steps.add(new ContainerSyncPlan.Step(i, 0, 0, ContainerSyncPlan.copy(state), cursor.copy()));
            }
        }
        this.transfer = new ContainerSyncTransfer(new ContainerSyncTransfer.Port() {
            public Object context() {
                return client.player != null && client.getConnection() == connection && client.player.containerMenu == menu ? menu : null;
            }
            public boolean acquire() { return true; } // The adapter owns all inventory resources throughout this transaction.
            public void release() { } // Release only after closing/synchronizing the menu.
            public void click(int slot, int button) {
                requestedMenu = menu;
                revision = menu.getStateId();
                QuickShulkerClicks.sendWithFullSync(menu, slots.get(slot), button,
                        swap ? ContainerInput.SWAP : ContainerInput.PICKUP);
            }
            public void refresh() {
                requestedMenu = menu;
                revision = menu.getStateId();
                QuickShulkerClicks.requestFullSync(menu);
            }
            public boolean unchanged(List<ItemStack> items, ItemStack cursor) {
                return ContainerSyncPlan.matches(items, snapshot(menu)) && ItemStack.matches(cursor, menu.getCarried());
            }
            public int recoveryCapacity(int slot, ItemStack stack, int originalCount) {
                var target = menu.slots.get(slots.get(slot));
                // Bedrock drops can refill the vacated source. Bound our cursor separately
                // from that new stack, and merge only when the real player slot has room.
                return target.container == client.player.getInventory() && target.mayPlace(stack)
                        ? target.getMaxStackSize(stack) : 0;
            }
        }, new ContainerSyncPlan(initial, List.copyOf(steps), null));
        tick(client);
    }

    void cancel() {
        if (transfer != null) transfer.cancel();
        if (pressureBatch != null) pressureBatch.cancelRemaining();
    }

    private List<ItemStack> snapshot(AbstractContainerMenu menu) {
        return slots.stream().map(slot -> menu.slots.get(slot).getItem().copy()).toList();
    }

    void tick(Minecraft client) {
        if (!active()) return;
        if (client.player == null || client.getConnection() != connection) {
            if (pressureBatch != null) confirmedReturns = List.of();
            discard();
            return;
        }
        var current = client.player.containerMenu;
        if (pressureBatch != null) {
            var result = pressureBatch.result();
            if (result == ConfirmedMenuBatch.Result.WAITING) return;
            confirmedReturns = batchReturns.stream().filter(move ->
                    pressureBatch.matchesConfirmed(move.playerSlot(), ItemStack.EMPTY)
                            && pressureBatch.matchesConfirmed(move.entry().sourceContainerSlot, move.stack()))
                    .map(WholeReturn::entry).toList();
            restored = result == ConfirmedMenuBatch.Result.CONFIRMED;
            if ((restored ? PrinterDebug.RETURN_DONE : PrinterDebug.RETURN_FAILED).sample()) {
                PrinterDebug.log("ordered batch menu={} result={} confirmed={} requested={}",
                        ownedMenu.containerId, result, confirmedReturns.size(), batchReturns.size());
            }
            boolean closeOwned = !restored && current == ownedMenu && current.getCarried().isEmpty();
            if (closeOwned && !confirmedReturns.isEmpty()) {
                var origin = confirmedReturns.getFirst().origin;
                if (origin != null) origin.confirmPartialReturn(client.player, current, confirmedReturns);
            }
            discard();
            if (closeOwned) {
                client.player.closeContainer();
                if (result == ConfirmedMenuBatch.Result.UNCONFIRMED && client.player.containerMenu == client.player.inventoryMenu) {
                    QuickShulkerClicks.requestFullSync(client.player.inventoryMenu);
                }
            }
            return;
        }
        if (transfer != null && current == ownedMenu) {
            transfer.tick(System.nanoTime() / 1_000_000L, returnsEnabled.getAsBoolean());
            if (transfer.finished()) {
                restored = transfer.completed();
                if ((restored ? PrinterDebug.RETURN_DONE : PrinterDebug.RETURN_FAILED).sample()) {
                    PrinterDebug.log("ordered return menu={} completed={} problem={}", ownedMenu.containerId, restored, transfer.problem());
                }
                if (current.getCarried().isEmpty()) {
                    discard();
                    // On success the controller may start another confirmed return in this menu.
                    if (!restored) client.player.closeContainer();
                }
            }
            return;
        }
        transfer = null;
        if (requestedMenu != current || needsAttention && current.getCarried().isEmpty()) {
            // After a forced/manual close, synchronize the replacement menu without closing it.
            requestedMenu = current;
            revision = current.getStateId();
            needsAttention = false;
            if (PrinterDebug.INVENTORY_RECOVERY.sample()) PrinterDebug.log("ordered return resync menu={}", current.containerId);
            QuickShulkerClicks.requestFullSync(current);
        }
    }

    boolean observe(Minecraft client, int id, int receivedRevision, List<ItemStack> items, ItemStack cursor) {
        if (pressureBatch != null && client.player != null && client.player.containerMenu == ownedMenu && id == ownedMenu.containerId) {
            pressureBatch.observe(id, items, cursor);
            tick(client);
            return true;
        }
        if (!active() || client.player == null || client.getConnection() != connection
                || requestedMenu == null || requestedMenu != client.player.containerMenu
                || id != requestedMenu.containerId || items.size() != requestedMenu.slots.size()
                || !ContainerSyncTransfer.newerRevision(receivedRevision, revision)) return false;
        if (transfer != null && requestedMenu == ownedMenu) {
            // Ignore unrelated inventory changes (for example picked-up piston drops), while every
            // source/destination and the cursor still need exact authoritative confirmation.
            transfer.observe(ownedMenu, slots.stream().map(slot -> items.get(slot)).toList(), cursor);
            // Content is observed only after vanilla has applied the entire packet. Advance at
            // most one click (or close) now, retaining the same cancellation and snapshot checks.
            tick(client);
            return true;
        }
        if (cursor.isEmpty()) {
            discard();
        } else {
            if (!needsAttention && PrinterDebug.RETURN_FAILED.sample()) PrinterDebug.log("ordered return needs cursor recovery menu={}", id);
            needsAttention = true;
        }
        return true;
    }

    void discard() {
        pressureBatch = null;
        batchReturns = List.of();
        ownedMenu = null;
        requestedMenu = null;
        connection = null;
        transfer = null;
        slots = List.of();
        needsAttention = false;
    }
}
