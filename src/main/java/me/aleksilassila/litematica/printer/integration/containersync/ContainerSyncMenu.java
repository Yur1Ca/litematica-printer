package me.aleksilassila.litematica.printer.integration.containersync;

import me.aleksilassila.litematica.printer.integration.containersync.ContainerSyncController.Phase;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerClicks;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.*;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Handles only the opened menu and its snapshots. Scanning and lease lifetime stay with the controller. */
final class ContainerSyncMenu {
    private ContainerSyncMenu() {}

    static void opened(ContainerSyncController sync, int id, MenuType<?> type) {
        if (sync.phase != Phase.OPENING || !sync.sameWorld()) return;
        sync.layout = ContainerSyncLayout.of(sync.block, sync.size);
        if (sync.layout == null || sync.layout.size != sync.size || type != sync.layout.type) { sync.pause("changed"); return; }
        sync.slotStatesSeen = 0; sync.openingContents = null; sync.openingCursor = null;
        sync.candidate = id; sync.phase = Phase.CONTENT;
    }

    static boolean suppressScreen(ContainerSyncController sync, Screen screen) {
        if (screen == null) {
            // Closing a background menu must not dismiss chat or another foreground screen.
            return sync.closing && sync.hiddenScreen != null && sync.currentScreen() != null;
        }
        if (screen instanceof InventoryScreen && sync.sameWorld() && sync.client.player != null
                && (sync.phase == Phase.OPENING || sync.hiddenScreen != null
                    && sync.client.player.containerMenu == sync.hiddenScreen.getMenu())) {
            // InventoryScreen sends menu-0 slot numbers. Finish the automatic menu first.
            sync.cancel();
            return true;
        }
        if (sync.phase != Phase.CONTENT || sync.hiddenScreen != null || !sync.sameWorld() || sync.client.player == null
                || !(screen instanceof AbstractContainerScreen<?> container)
                || container.getMenu() != sync.client.player.containerMenu || container.getMenu().containerId != sync.candidate
                || sync.layout == null || container.getMenu().getType() != sync.layout.type
                || !sync.layout.acceptsSlots(container.getMenu(), sync.client.player.getInventory())) return false;
        sync.hiddenScreen = container;
        return true;
    }

    static boolean stalledMenu(ContainerSyncController sync) {
        if (sync.phase == Phase.TRANSFER) return sync.transfer.waitingForServer();
        return (sync.phase == Phase.CONTENT || sync.phase == Phase.RESYNC) && ContainerSyncController.now() - sync.requestedAt > 10000;
    }

    static boolean handoffStalledMenu(ContainerSyncController sync) {
        if (!stalledMenu(sync) || !sync.sameWorld() || sync.client.player == null) return false;
        if (sync.hiddenScreen != null && sync.client.player.containerMenu == sync.hiddenScreen.getMenu()
                && sync.currentScreen() != null && sync.currentScreen() != sync.hiddenScreen) return false;
        sync.showRecoveryScreen();
        // Leave the actual menu and cursor with vanilla. Previously sent actions remain ordered
        // before the player's next input; the abandoned plan is never resumed or repeated.
        sync.discard();
        sync.message("handed_over");
        return true;
    }

    static void content(ContainerSyncController sync, int id, int revision, List<ItemStack> items, ItemStack carried) {
        if (!sync.sameWorld() || sync.client.player == null) return;
        if (sync.phase == Phase.RESYNC) {
            if (sync.resyncFence == null || sync.resyncMenu != sync.client.player.containerMenu || sync.resyncMenu.containerId != id
                    || items.size() != sync.resyncMenu.slots.size()
                    || !ContainerSyncTransfer.newerRevision(revision, sync.resyncRevision)) return;
            sync.resyncRevision = revision;
            sync.resyncCursor = carried.copy();
            sync.resyncNeedsAttention = false;
            return;
        }
        if (sync.phase == Phase.OPENING && id == 0 && ContainerSyncTransfer.newerRevision(revision, sync.openingInventoryRevision)) {
            if (sync.cancelling) { sync.discard(); sync.message("cancelled"); }
            else sync.pause("open_timeout");
            return;
        }
        if (sync.phase == Phase.TRANSFER && sync.client.player.containerMenu == sync.menu && sync.menu.containerId == id) {
            var editable = sync.layout.contents(items);
            if (editable != null && ContainerSyncTransfer.newerRevision(revision, sync.sentRevision)) sync.transfer.observe(sync.menu, editable, carried);
            return;
        }
        if (sync.phase != Phase.CONTENT || sync.candidate != id || sync.client.player.containerMenu.containerId != id) return;
        sync.menu = sync.client.player.containerMenu;
        var editable = sync.layout.contents(items);
        if (editable == null || sync.menu.slots.size() != items.size() || !carried.isEmpty()) {
            sync.pause("changed"); return;
        }
        // Explicit slot ownership prevents modded menus from masquerading as ordinary storage.
        if (!sync.layout.acceptsSlots(sync.menu, sync.client.player.getInventory())) { sync.pause("unsupported"); return; }
        if (sync.cancelling) { sync.closeOwned(); sync.discard(); sync.message("cancelled"); return; }
        // Initial slot data follows the content packet; an all-enabled client default is not confirmation.
        if (sync.layout.crafter && sync.slotStatesSeen != 511) {
            sync.openingContents = ContainerSyncPlan.copy(items); sync.openingCursor = carried.copy();
            sync.openingContentRevision = revision;
            return;
        }
        sync.openingContents = null; sync.openingCursor = null;
        if (sync.template == null) {
            sync.template = ContainerSyncPlan.copy(editable.subList(0, sync.size));
            sync.closeOwned(); sync.phase = Phase.READY; return;
        }
        int disabledSlots = sync.layout.disabledSlots(sync.menu);
        for (int slot = 0; slot < sync.size; slot++) {
            if ((disabledSlots & (1 << slot)) != 0 && !sync.template.get(slot).isEmpty()) { sync.pause("disabled_slot"); return; }
        }
        var rules = new ContainerSyncPlan.Rules() {
            public boolean movable(int slot) {
                if (!sync.menu.getSlot(slot).mayPickup(sync.client.player)) return false;
                if (slot < sync.size) return true;
                int inventorySlot = sync.menu.getSlot(slot).getContainerSlot();
                if (inventorySlot == me.aleksilassila.litematica.printer.utils.InventoryUtils.getSelectedSlot(sync.client.player.getInventory())) return false;
                // Honour Litematica's protected hotbar; main inventory is the material pool.
                return inventorySlot >= 9 && inventorySlot < 36
                        || inventorySlot >= 0 && inventorySlot < 9
                        && InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS().contains(inventorySlot)
                        && InventoryUtilsAccessor.canPickToSlot(sync.client.player.getInventory(), inventorySlot);
            }
            public int capacity(int slot, ItemStack stack) {
                var targetSlot = sync.menu.getSlot(slot);
                return targetSlot.mayPlace(stack) ? targetSlot.getMaxStackSize(stack) : 0;
            }
        };
        var plan = ContainerSyncPlan.create(sync.template, editable, rules);
        if (plan.problem() != null) {
            sync.pause(plan.problem() == ContainerSyncPlan.Problem.MISSING_ITEMS ? "missing"
                    : plan.problem() == ContainerSyncPlan.Problem.NO_SPACE ? "space" : "unsupported");
            return;
        }
        final AbstractContainerMenu owned = sync.menu;
        final ContainerSyncLayout ownedLayout = sync.layout;
        var listener = sync.client.getConnection();
        sync.transfer = new ContainerSyncTransfer(new ContainerSyncTransfer.BatchPort() {
            public Object context() {
                return listener != null && listener.getConnection() != null && sync.sameWorld()
                        && sync.client.player != null && sync.client.player.containerMenu == owned ? owned : null;
            }
            public boolean acquire() { return sync.acquire(); }
            // The batch owns the lease across menu changes; pause/discard releases it.
            public void release() { }
            public boolean canSendBatch(List<ContainerSyncPlan.Step> steps) {
                var inventory = sync.client.player.getInventory();
                int selected = me.aleksilassila.litematica.printer.utils.InventoryUtils.getSelectedSlot(inventory);
                int heldSlot = owned.findSlot(inventory, selected).orElse(-1);
                for (var step : steps) {
                    if (step.slot() == heldSlot || step.returnSlot() == heldSlot) return false;
                }
                return true;
            }
            public BooleanSupplier sendBatch(List<ContainerSyncPlan.Step> steps) {
                sync.sentRevision = owned.getStateId();
                for (var step : steps) {
                    QuickShulkerClicks.sendPlannedPickup(owned, step.slot(), step.button(),
                            step.items().get(step.slot()), step.cursor());
                }
                QuickShulkerClicks.requestFullSync(owned);
                var fence = InventorySyncPackets.prepareFence(listener.getConnection());
                listener.send(fence.packet());
                return fence::complete;
            }
            public void click(int slot, int button) {
                sync.sentRevision = owned.getStateId();
                QuickShulkerClicks.sendWithFullSync(owned, slot, button, ContainerInput.PICKUP);
            }
            public void refresh() { sync.sentRevision = owned.getStateId(); QuickShulkerClicks.requestFullSync(owned); }
            public boolean unchanged(List<ItemStack> expected, ItemStack cursor) {
                return ownedLayout.disabledSlots(owned) == disabledSlots
                        && ContainerSyncPlan.matches(expected, ownedLayout.contents(owned.slots.stream().map(slot -> slot.getItem()).toList()))
                        && ItemStack.matches(cursor, owned.getCarried());
            }
        }, plan);
        sync.phase = Phase.TRANSFER;
        sync.message("progress", sync.remaining.size());
    }

    static void data(ContainerSyncController sync, int id, int slot) {
        if (sync.phase != Phase.CONTENT || !sync.sameWorld() || sync.layout == null || !sync.layout.crafter
                || sync.client.player == null || sync.candidate != id || sync.client.player.containerMenu.containerId != id
                || slot < 0 || slot >= 9) return;
        sync.slotStatesSeen |= 1 << slot;
        if (sync.slotStatesSeen != 511 || sync.openingContents == null) return;
        var items = sync.openingContents;
        var carried = sync.openingCursor;
        if (!ContainerSyncPlan.matches(sync.layout.contents(items), sync.layout.contents(sync.menu.slots.stream().map(s -> s.getItem()).toList()))
                || !ItemStack.matches(carried, sync.menu.getCarried())) { sync.pause("changed"); return; }
        sync.content(id, sync.openingContentRevision, items, carried);
    }
}
