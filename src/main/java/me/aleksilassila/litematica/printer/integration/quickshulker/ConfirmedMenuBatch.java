package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.aleksilassila.litematica.printer.utils.PrintInventorySync;
import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** A bounded sequence of vanilla number-key swaps, with no local inventory or cursor prediction. */
final class ConfirmedMenuBatch {
    enum Result { WAITING, CONFIRMED, CHANGED, UNCONFIRMED, SCOPE_LOST }
    private static final int MAX_SWAPS = 16;
    private static final long REFRESH_AFTER_NS = 5_000_000_000L;
    private static final long TIMEOUT_NS = 30_000_000_000L;
    private record Swap(int slot, int handSlot, int button, ItemStack slotAfter, ItemStack handAfter, boolean staging) { }
    private static final class BatchSlot {
        final int index;
        final ItemStack initial;
        ItemStack planned, sent, confirmedBeforeSend;
        ItemStack unexpected = ItemStack.EMPTY;
        Swap lastSwap;
        boolean receiptMatches, confirmed;

        BatchSlot(int index, ItemStack initial) {
            this.index = index;
            this.initial = initial.copy();
            this.planned = this.initial;
        }

        ItemStack expected() { return sent == null ? initial : sent; }

        void sent(ItemStack stack, Swap swap) {
            if (confirmed) confirmedBeforeSend = sent;
            sent = stack;
            lastSwap = swap;
            confirmed = false;
        }
    }
    private final Minecraft client;
    private final LocalPlayer player;
    private final ClientPacketListener listener;
    private final AbstractContainerMenu menu;
    private final List<Swap> swaps = new ArrayList<>();
    private final Map<Integer, BatchSlot> slots = new LinkedHashMap<>();
    private final Map<Integer, Swap> stagedHands = new LinkedHashMap<>();
    private int sentSwaps;
    private boolean cancelled, recovering;
    private InventorySyncPackets.SyncFence fence;
    private long sentAt;
    private boolean refreshed, expired;
    private boolean received, emptyCursor;
    private PrintInventorySync printInventory;
    private long printConflictGeneration = -1;
    private List<ItemStack> printInventoryReceipt;
    private boolean stageChangesStock;

    ConfirmedMenuBatch(Minecraft client, AbstractContainerMenu menu) {
        this.client = client;
        this.player = client.player;
        this.listener = client.getConnection();
        this.menu = menu;
    }

    private boolean current() {
        return player != null && client.player == player && client.getConnection() == listener && player.containerMenu == menu;
    }

    private BatchSlot planned(int index, Slot slot) {
        var existing = slots.get(index);
        return existing != null ? existing : new BatchSlot(index, slot.getItem());
    }

    private boolean canSwap(Slot slot, ItemStack from, ItemStack to) {
        return (from.isEmpty() || slot.mayPickup(player))
                && (to.isEmpty() || slot.mayPlace(to) && slot.getMaxStackSize(to) >= to.getCount());
    }

    boolean swap(int clickedMenuSlot, int hotbarMenuSlot) {
        return swap(clickedMenuSlot, hotbarMenuSlot, false);
    }

    boolean stagePlayer(int clickedMenuSlot, int hotbarMenuSlot) {
        return swap(clickedMenuSlot, hotbarMenuSlot, true);
    }

    private boolean swap(int clickedMenuSlot, int hotbarMenuSlot, boolean staging) {
        if (fence != null || swaps.size() == MAX_SWAPS || !current() || clickedMenuSlot == hotbarMenuSlot
                || clickedMenuSlot < 0 || clickedMenuSlot >= menu.slots.size()
                || hotbarMenuSlot < 0 || hotbarMenuSlot >= menu.slots.size()) return false;
        Slot clicked = menu.getSlot(clickedMenuSlot), hand = menu.getSlot(hotbarMenuSlot);
        if (staging && clicked.container != player.getInventory()) return false;
        int button = hand.getContainerSlot();
        if (hand.container != player.getInventory() || button < 0 || button >= 9) return false;
        var left = planned(clickedMenuSlot, clicked);
        var right = planned(hotbarMenuSlot, hand);
        if (!canSwap(clicked, left.planned, right.planned) || !canSwap(hand, right.planned, left.planned)) return false;
        var swap = new Swap(clickedMenuSlot, hotbarMenuSlot, button, right.planned, left.planned, staging);
        left.planned = swap.slotAfter();
        right.planned = swap.handAfter();
        slots.putIfAbsent(clickedMenuSlot, left);
        slots.putIfAbsent(hotbarMenuSlot, right);
        swaps.add(swap);
        return true;
    }

    boolean send() {
        if (fence != null || swaps.isEmpty() || !current() || listener == null || listener.getConnection() == null
                || !menu.getCarried().isEmpty()) return false;
        for (var slot : slots.values()) {
            if (!ItemStack.matches(menu.getSlot(slot.index).getItem(), slot.initial)) return false;
        }
        sendStage();
        return true;
    }

    private void sendStage() {
        // No box may receive a working stack staged by unconfirmed clicks. A server-side
        // pickup into a supposedly empty player slot can leave a different item in that hand.
        int changedHotbars = 0;
        stageChangesStock = false;
        while (sentSwaps < swaps.size()) {
            var s = swaps.get(sentSwaps);
            var slot = menu.getSlot(s.slot());
            int hand = 1 << s.button();
            var source = slots.get(s.slot());
            if (slot.container != player.getInventory() && !s.handAfter().isEmpty()
                    && !ItemStack.matches(s.slotAfter(), source.expected())
                    && !ItemStack.matches(s.slotAfter(), source.initial)) stageChangesStock = true;
            stagedHands.remove(s.slot());
            if (s.staging()) stagedHands.put(s.handSlot(), s);
            else stagedHands.remove(s.handSlot());
            changedHotbars |= hand;
            if (slot.container == player.getInventory() && slot.getContainerSlot() >= 0 && slot.getContainerSlot() < 9) {
                changedHotbars |= 1 << slot.getContainerSlot();
            }
            sentSwaps++;
            var next = sentSwaps < swaps.size() ? swaps.get(sentSwaps) : null;
            boolean last = next == null || (changedHotbars & (1 << next.button())) != 0
                    && menu.getSlot(next.slot()).container != player.getInventory();
            expectSwap(s);
            sendSwap(s, last);
            if (last) break;
        }
        waitForReceipt();
    }

    private void expectSwap(Swap swap) {
        // Evidence for untouched earlier moves survives a timeout in a later stage.
        slots.get(swap.slot()).sent(swap.slotAfter(), swap);
        slots.get(swap.handSlot()).sent(swap.handAfter(), swap);
    }

    private void sendSwap(Swap swap, boolean fullSync) {
        QuickShulkerClicks.sendPlannedSwap(menu, swap.slot(), swap.handSlot(), swap.button(),
                swap.slotAfter(), swap.handAfter(), fullSync);
    }

    private void waitForReceipt() {
        received = false;
        printInventoryReceipt = null;
        refreshed = false;
        sentAt = System.nanoTime();
        fence = sendReceiptMarker();
    }

    void cancelRemaining() { cancelled = true; }

    /** The starting stack is usable only for a submitted swap that still owns its menu. */
    ItemStack playerStackBeforeSentSwap(int inventorySlot) {
        if (fence == null || !current() || !fence.inputUnchanged()) return null;
        var state = slots.get(menu.findSlot(player.getInventory(), inventorySlot).orElse(-1));
        if (state == null || state.sent == null) return null;
        var actual = menu.getSlot(state.index).getItem();
        // The next stage may already be on the wire while the client still shows its last receipt.
        boolean known = ItemStack.matches(actual, state.initial) || ItemStack.matches(actual, state.sent)
                || state.confirmedBeforeSend != null && ItemStack.matches(actual, state.confirmedBeforeSend);
        return known ? state.initial : null;
    }

    private InventorySyncPackets.SyncFence sendReceiptMarker() {
        var next = InventorySyncPackets.prepareFence(listener.getConnection());
        listener.send(next.packet());
        return next;
    }

    void observe(int id, List<ItemStack> items, ItemStack cursor) {
        if (fence == null || !current() || id != menu.containerId || items.size() != menu.slots.size()) return;
        // A newer full reply may supersede a partial batch before the ordered marker arrives.
        for (var slot : slots.values()) {
            var receivedStack = items.get(slot.index);
            var expected = slot.expected();
            slot.receiptMatches = ItemStack.matches(receivedStack, expected);
            slot.unexpected = !slot.receiptMatches && expected.isEmpty() ? receivedStack.copy() : ItemStack.EMPTY;
        }
        received = true;
        emptyCursor = cursor.isEmpty();
        if (printInventory != null && stageChangesStock && sentSwaps == swaps.size()) {
            printInventoryReceipt = emptyCursor && fence.inputUnchanged()
                    && slots.values().stream().allMatch(slot -> slot.receiptMatches)
                    ? items.stream().map(ItemStack::copy).toList() : null;
        }
    }

    void watchPrintInventoryConflict(PrintInventorySync sync) {
        long generation = sync.conflictGeneration();
        if (generation >= 0) {
            printInventory = sync;
            printConflictGeneration = generation;
        }
    }

    /** Called before closing an owned menu, with the final result of this batch. */
    boolean reusePrintInventoryReceipt(Result result) {
        if (result != Result.CONFIRMED || printInventoryReceipt == null || !current()
                || !fence.isForConnection(listener.getConnection()) || !fence.inputUnchanged()) return false;
        return printInventory.acceptConfirmedMenuSnapshot(printConflictGeneration, menu, printInventoryReceipt, index -> {
            var slot = slots.get(index);
            return slot != null && slot.confirmed && !ItemStack.matches(slot.initial, slot.sent) ? slot.initial : null;
        });
    }

    Result result() {
        if (!current()) return Result.SCOPE_LOST;
        if (expired) return Result.UNCONFIRMED;
        if (fence == null) return Result.WAITING;
        if (!received || !fence.complete()) {
            long elapsed = System.nanoTime() - sentAt;
            if (elapsed >= TIMEOUT_NS) {
                expired = true;
                return Result.UNCONFIRMED;
            }
            if (elapsed >= REFRESH_AFTER_NS && !refreshed) {
                refreshed = true;
                QuickShulkerClicks.requestFullSync(menu);
                sendReceiptMarker(); // Both markers follow all swaps. A late original acknowledgement still counts.
            }
            return Result.WAITING;
        }
        if (!emptyCursor || !menu.getCarried().isEmpty()) return Result.CHANGED;
        boolean unchanged = true;
        for (var slot : slots.values()) {
            boolean matches = slot.receiptMatches && ItemStack.matches(menu.getSlot(slot.index).getItem(), slot.expected());
            slot.confirmed = slot.sent != null && matches;
            if (!matches) unchanged = false; // Other moves in the same reply may still have completed.
        }
        if (recovering) return Result.CHANGED;
        if (!unchanged) return stopAtReceipt();
        if (sentSwaps == swaps.size()) return Result.CONFIRMED;
        if (cancelled) return stopAtReceipt();
        sendStage();
        return Result.WAITING;
    }

    private Result stopAtReceipt() {
        Swap last = null;
        if (fence.inputUnchanged()) {
            for (var slot : slots.values()) {
                for (var reverse : reverseUnexpectedWithdrawal(slot)) {
                    if (last != null) sendSwap(last, false);
                    last = reverse;
                    expectSwap(last);
                }
            }
        }
        // A player-to-player staging swap may have succeeded before its box move was sent.
        // Undo only a verified pair, without touching the box or undoing completed draws.
        for (var s : stagedHands.values()) {
            if (!matchesConfirmed(s.slot(), s.slotAfter()) || !matchesConfirmed(s.handSlot(), s.handAfter())) continue;
            if (last != null) sendSwap(last, false);
            last = new Swap(s.slot(), s.handSlot(), s.button(), s.handAfter(), s.slotAfter(), false);
            expectSwap(last);
        }
        if (last == null) return Result.CHANGED;
        sendSwap(last, true);
        recovering = true;
        waitForReceipt();
        return Result.WAITING;
    }

    private List<Swap> reverseUnexpectedWithdrawal(BatchSlot source) {
        // A pickup can fill an empty hand ahead of the server's swap. Recover it only
        // when the receipt still proves where the entire original box stack went.
        var take = source.lastSwap;
        if (take == null || take.slot() != source.index || !take.slotAfter().isEmpty() || source.unexpected.isEmpty()
                || menu.getSlot(source.index).container == player.getInventory()
                || !ItemStack.matches(source.initial, take.handAfter())
                || ItemStack.isSameItemSameComponents(source.unexpected, take.handAfter())
                || !ItemStack.matches(menu.getSlot(source.index).getItem(), source.unexpected)) return List.of();
        var undoTake = new Swap(take.slot(), take.handSlot(), take.button(), take.handAfter(), source.unexpected, false);
        var hand = slots.get(take.handSlot());
        if (hand.lastSwap == take) {
            return matchesConfirmed(take.handSlot(), take.handAfter()) ? List.of(undoTake) : List.of();
        }
        // The same receipt can cover a draw and its move into the backpack.
        var stow = hand.lastSwap;
        if (stow.handSlot() != take.handSlot() || !stow.handAfter().isEmpty()
                || menu.getSlot(stow.slot()).container != player.getInventory()
                || slots.get(stow.slot()).lastSwap != stow
                || !ItemStack.matches(stow.slotAfter(), take.handAfter())
                || !matchesConfirmed(stow.slot(), take.handAfter())
                || !matchesConfirmed(stow.handSlot(), ItemStack.EMPTY)) return List.of();
        var undoStow = new Swap(stow.slot(), stow.handSlot(), stow.button(), ItemStack.EMPTY, take.handAfter(), false);
        return List.of(undoStow, undoTake);
    }

    boolean matchesConfirmed(int slot, ItemStack expected) {
        var state = slots.get(slot);
        return state != null && state.confirmed && current() && menu.getCarried().isEmpty()
                && ItemStack.matches(state.sent, expected) && ItemStack.matches(menu.getSlot(slot).getItem(), expected);
    }

    boolean matchesSent(int slot) {
        var state = slots.get(slot);
        return state != null && matchesConfirmed(slot, state.sent);
    }
}
