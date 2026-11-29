package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        ItemStack planned, sent;
        boolean receiptMatches, confirmed;

        BatchSlot(int index, ItemStack initial) {
            this.index = index;
            this.initial = initial.copy();
            this.planned = this.initial;
        }

        ItemStack expected() { return sent == null ? initial : sent; }

        void sent(ItemStack stack) {
            sent = stack;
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
        while (sentSwaps < swaps.size()) {
            var s = swaps.get(sentSwaps);
            var slot = menu.getSlot(s.slot());
            int hand = 1 << s.button();
            if (slot.container != player.getInventory() && (changedHotbars & hand) != 0) break;
            sendSwap(s, s.slotAfter(), s.handAfter());
            stagedHands.remove(s.slot());
            if (s.staging()) stagedHands.put(s.handSlot(), s);
            else stagedHands.remove(s.handSlot());
            changedHotbars |= hand;
            if (slot.container == player.getInventory() && slot.getContainerSlot() >= 0 && slot.getContainerSlot() < 9) {
                changedHotbars |= 1 << slot.getContainerSlot();
            }
            sentSwaps++;
        }
        waitForReceipt();
    }

    private void sendSwap(Swap swap, ItemStack left, ItemStack hand) {
        // Evidence for untouched earlier moves survives a timeout in a later stage.
        slots.get(swap.slot()).sent(left);
        slots.get(swap.handSlot()).sent(hand);
        QuickShulkerClicks.sendPlannedSwap(menu, swap.slot(), swap.handSlot(), swap.button(), left, hand);
    }

    private void waitForReceipt() {
        received = false;
        refreshed = false;
        sentAt = System.nanoTime();
        fence = requestReceipt();
    }

    void cancelRemaining() { cancelled = true; }

    private InventorySyncPackets.SyncFence requestReceipt() {
        QuickShulkerClicks.requestFullSync(menu);
        var next = InventorySyncPackets.prepareFence(listener.getConnection());
        listener.send(next.packet());
        return next;
    }

    void observe(int id, List<ItemStack> items, ItemStack cursor) {
        if (fence == null || !current() || id != menu.containerId || items.size() != menu.slots.size()) return;
        // A newer full reply may supersede a partial batch before the ordered marker arrives.
        for (var slot : slots.values()) {
            slot.receiptMatches = ItemStack.matches(items.get(slot.index), slot.expected());
        }
        received = true;
        emptyCursor = cursor.isEmpty();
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
                requestReceipt(); // Both markers follow all swaps. A late original acknowledgement still counts.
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
        // A player-to-player staging swap may have succeeded before its box move was sent.
        // Undo only a verified pair, without touching the box or undoing completed draws.
        boolean restored = false;
        for (var s : stagedHands.values()) {
            if (!matchesConfirmed(s.slot(), s.slotAfter()) || !matchesConfirmed(s.handSlot(), s.handAfter())) continue;
            sendSwap(s, s.handAfter(), s.slotAfter());
            restored = true;
        }
        if (!restored) return Result.CHANGED;
        recovering = true;
        waitForReceipt();
        return Result.WAITING;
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
