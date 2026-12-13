package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.quickshulker.OrderedStorageEntry.WholeReturn;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Keeps the demanded stack in the working hand and stages other reachable materials in empty main slots. */
final class PrintShulkerBatch {
    private record Move(int source, int destination, ItemStack stack) { }
    private record Lane(int hand, int stagingSlot, WholeReturn giveBack, Move take) { }
    private final AbstractContainerMenu menu;
    private final net.minecraft.client.player.LocalPlayer player;
    private final int boxInventorySlot;
    final ConfirmedMenuBatch transaction;
    private final List<Move> draws = new ArrayList<>();
    private final List<WholeReturn> returns = new ArrayList<>();
    private OrderedStorageOrigin returningTo;
    private final List<Move> parked = new ArrayList<>();
    private int hand;

    private PrintShulkerBatch(Minecraft client, AbstractContainerMenu menu, int boxInventorySlot) {
        this.menu = menu;
        this.player = client.player;
        this.boxInventorySlot = boxInventorySlot;
        this.transaction = new ConfirmedMenuBatch(client, menu);
    }

    static PrintShulkerBatch start(Minecraft client, AbstractContainerMenu menu, List<Item> upcoming, int reserve,
                                    int primary, int hand, int reservedSources, int boxInventorySlot, int parking,
                                    boolean mustMakeRoom, Supplier<List<OrderedStorageEntry>> giveBack,
                                    Supplier<List<Integer>> additionalHands) {
        if (upcoming.isEmpty() && !mustMakeRoom || !menu.getCarried().isEmpty()) return null;
        if (menu.getSlot(hand).getContainerSlot() == boxInventorySlot) return null;
        var player = client.player;
        var empty = new ArrayList<Integer>(4);
        boolean handFree = menu.getSlot(hand).getItem().isEmpty();
        if (parking >= 0) {
            var slot = menu.getSlot(parking);
            if (handFree || slot.container != player.getInventory() || slot.getContainerSlot() == boxInventorySlot || slot.getContainerSlot() < 9
                    || slot.getContainerSlot() >= 36 || !slot.getItem().isEmpty()) return null;
            handFree = true;
        } else if (!handFree && !mustMakeRoom) return null;
        boolean perStack = reserve > 0 && Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        var loose = new HashMap<Item, Integer>();
        for (var slot : menu.slots) {
            if (slot.container != player.getInventory()) continue;
            int index = slot.getContainerSlot();
            // Some server plugins hold the carried box until close, leaving its own slot temporarily empty.
            if (index < 0 || index >= 36 || index == boxInventorySlot) continue;
            var stack = slot.getItem();
            if (perStack && !stack.isEmpty() && stack.getCount() <= reserve) continue;
            if (!stack.isEmpty()) loose.merge(stack.getItem(), stack.getCount(), Integer::sum);
            else if (index >= 9 && slot.index != parking && empty.size() < 4) empty.add(slot.index);
        }
        var sources = new HashMap<Item, Integer>();
        for (int i = 0; i < 27; i++) {
            var stock = menu.getSlot(i).getItem();
            if (i != primary && (reservedSources & (1 << i)) == 0 && !stock.isEmpty()
                    && (!perStack || stock.getCount() > reserve)
                    && stock.getMaxStackSize() > 1 && stock.getComponentsPatch().isEmpty()
                    && VoidWarehouseTriggerItem.isUsableAsMaterial(stock)) sources.putIfAbsent(stock.getItem(), i);
        }
        Item demanded = menu.getSlot(primary).getItem().getItem();
        var extraSources = new ArrayList<Integer>(4);
        for (Item item : upcoming) {
            if (extraSources.size() == 4) break;
            Integer source = sources.remove(item);
            int carried = loose.getOrDefault(item, 0);
            if (source == null || item == demanded || carried > reserve) continue;
            var stock = menu.getSlot(source).getItem();
            if (carried + stock.getCount() > reserve) extraSources.add(source);
        }
        var workingSlots = extraSources.isEmpty() ? List.<Integer>of() : additionalHands.get();
        long freeHands = workingSlots.stream().distinct().filter(index -> index != hand && menu.getSlot(index).getItem().isEmpty()).count();
        // Do not clear an occupied inventory slot to prefetch materials in per-stack mode.
        boolean needsReturns = !handFree || extraSources.size() > empty.size() + freeHands;
        var candidates = needsReturns && !perStack ? giveBack.get() : List.<OrderedStorageEntry>of();
        if (workingSlots.stream().anyMatch(index -> index != hand)) {
            var parallel = new PrintShulkerBatch(client, menu, boxInventorySlot);
            if (parallel.planLanes(primary, hand, parking, extraSources, workingSlots, empty, candidates)) return parallel;
        }
        var batch = new PrintShulkerBatch(client, menu, boxInventorySlot);
        batch.hand = hand;
        if (parking >= 0 && !batch.park(hand, parking)) return null;
        if (!handFree || extraSources.size() > empty.size()) {
            if (!batch.planReturns(candidates, empty, handFree, extraSources.size())) return null;
        }
        for (int source : extraSources) {
            if (batch.draws.size() == empty.size()) break;
            var stock = menu.getSlot(source).getItem();
            int destination = empty.get(batch.draws.size());
            if (!batch.transaction.swap(source, hand) || !batch.transaction.swap(destination, hand)) return null;
            batch.draws.add(new Move(source, destination, stock.copy()));
        }
        if (batch.draws.isEmpty() && batch.returns.isEmpty() && batch.parked.isEmpty()
                || !batch.transaction.swap(primary, hand)) return null;
        batch.draws.add(new Move(primary, hand, menu.getSlot(primary).getItem().copy()));
        return batch.transaction.send() ? batch : null;
    }

    private boolean park(int working, int destination) {
        if (!transaction.stagePlayer(destination, working)) return false;
        parked.add(new Move(working, destination, menu.getSlot(working).getItem().copy()));
        return true;
    }

    /** Each permitted hand has an independent, disjoint source, optional return and final draw. */
    private boolean planLanes(int primary, int primaryHand, int parking, List<Integer> extras, List<Integer> hands,
                              List<Integer> freeMain, List<OrderedStorageEntry> candidates) {
        var allowed = new ArrayList<Integer>();
        allowed.add(primaryHand);
        for (int slot : hands) {
            if (allowed.contains(slot)) continue;
            var target = menu.getSlot(slot);
            var held = target.getItem();
            if (target.container == player.getInventory() && target.getContainerSlot() >= 0 && target.getContainerSlot() < 9
                    && target.getContainerSlot() != boxInventorySlot && (held.isEmpty() || held.getItem() instanceof net.minecraft.world.item.BlockItem
                    && held.getMaxStackSize() > 1 && held.getComponentsPatch().isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(held))) allowed.add(slot);
        }
        if (allowed.size() < 2) return false;
        var bySlot = new java.util.LinkedHashMap<Integer, WholeReturn>();
        var reserved = new java.util.HashSet<Integer>();
        for (var entry : candidates) {
            if (entry.playerInventorySlot == boxInventorySlot || entry.origin == null || reserved.contains(entry.sourceContainerSlot)) continue;
            var move = entry.wholeReturn(player.getInventory(), menu);
            if (move == null || bySlot.containsKey(move.playerSlot())) continue;
            if (returningTo == null && entry.origin.matchesOpenBox(player, menu)) returningTo = entry.origin;
            if (entry.origin != returningTo) continue;
            bySlot.put(move.playerSlot(), move);
            reserved.add(entry.sourceContainerSlot);
        }
        // Keep the caller's selected primary hand; fill other empty hands, then direct returns.
        allowed.subList(1, allowed.size()).sort(Comparator.comparingInt(slot ->
                menu.getSlot(slot).getItem().isEmpty() ? 0 : bySlot.containsKey(slot) ? 1 : 2));
        var empty = new ArrayList<>(freeMain);
        var lanes = new ArrayList<Lane>();
        for (int working : allowed) {
            int stage = -1;
            WholeReturn returned = null;
            if (!menu.getSlot(working).getItem().isEmpty()) {
                if (working == primaryHand && parking >= 0) stage = parking;
                else if (!empty.isEmpty()) stage = empty.removeFirst();
                else if (bySlot.containsKey(working)) returned = bySlot.remove(working);
                else {
                    for (var entry : bySlot.values()) {
                        if (entry.entry().playerInventorySlot >= 9) { returned = entry; break; }
                    }
                    if (returned == null) {
                        if (working == primaryHand) return false;
                        continue;
                    }
                    stage = returned.playerSlot();
                    bySlot.remove(stage);
                }
            }
            int source = lanes.isEmpty() ? primary : extras.get(lanes.size() - 1);
            lanes.add(new Lane(working, stage, returned, new Move(source, working, menu.getSlot(source).getItem().copy())));
            if (lanes.size() == extras.size() + 1) break;
        }
        if (lanes.size() < 2) return false;
        // Issue all independent preparations before their consumers. ConfirmedMenuBatch
        // inserts a real receipt before a box can receive anything from a changed hand.
        for (var lane : lanes) {
            if (lane.stagingSlot >= 0 && !park(lane.hand, lane.stagingSlot)) return false;
        }
        for (var lane : lanes) {
            if (lane.giveBack == null) continue;
            if (!transaction.swap(lane.giveBack.entry().sourceContainerSlot, lane.hand)) return false;
            returns.add(lane.giveBack);
        }
        for (var lane : lanes) {
            if (!transaction.swap(lane.take.source, lane.hand)) return false;
        }
        for (int i = 1; i < lanes.size(); i++) draws.add(lanes.get(i).take);
        draws.add(lanes.getFirst().take);
        return (returns.isEmpty() || returningTo.beginReturn(player, menu)) && transaction.send();
    }

    private boolean planReturns(List<OrderedStorageEntry> eligible, List<Integer> empty, boolean handEmpty, int slotsNeeded) {
        var entries = new ArrayList<>(eligible);
        int handIndex = menu.getSlot(hand).getContainerSlot();
        if (!handEmpty) entries.sort(Comparator.comparing(entry -> entry.playerInventorySlot != handIndex));
        for (var entry : entries) {
            // Return only enough to stage material actually present in this menu. With a
            // parked hand, three returns, four extras and the primary fit in sixteen swaps.
            if (returns.size() == 3 || handEmpty && empty.size() >= slotsNeeded) break;
            // Returning the permitted working slot directly is safe. Another hotbar slot
            // cannot serve as parking for the old hand or as a new main-inventory destination.
            if (entry.playerInventorySlot == boxInventorySlot
                    || entry.playerInventorySlot < 9 && (handEmpty || entry.playerInventorySlot != handIndex)) continue;
            var move = entry.wholeReturn(player.getInventory(), menu);
            if (move == null || returns.stream().anyMatch(move::overlaps)) continue;
            if (returningTo == null) {
                if (entry.origin == null || !entry.origin.beginReturn(player, menu)) continue;
                returningTo = entry.origin;
            }
            if (entry.origin != returningTo) continue;
            int from = move.playerSlot();
            if (from != hand) {
                if (!handEmpty) {
                    if (!park(hand, from)) return false;
                } else {
                    if (!transaction.stagePlayer(from, hand)) return false;
                    if (entry.playerInventorySlot >= 9) empty.add(from);
                }
            }
            if (!transaction.swap(entry.sourceContainerSlot, hand)) return false;
            returns.add(move);
            handEmpty = true;
        }
        return handEmpty;
    }

    boolean recordConfirmed(OrderedStorageController storage, ItemStack box, int boxSlot, boolean track) {
        OrderedStorageOrigin origin = returningTo;
        if (origin != null) {
            var confirmed = new ArrayList<OrderedStorageEntry>();
            for (var returned : returns) {
                if (transaction.matchesConfirmed(returned.entry().sourceContainerSlot, returned.stack())
                        && transaction.matchesSent(returned.playerSlot())) confirmed.add(returned.entry());
            }
            if (!confirmed.isEmpty() && origin.confirmReturn(player, menu)) {
                storage.confirmSupplyReturns(confirmed);
            } else origin = null;
        }
        for (var move : parked) {
            if (transaction.matchesConfirmed(move.destination, move.stack) && transaction.matchesSent(move.source)) {
                storage.moveTrackedItem(menu.getSlot(move.source).getContainerSlot(), menu.getSlot(move.destination).getContainerSlot());
            }
        }
        boolean primaryDelivered = false;
        for (var draw : draws) {
            boolean moved = transaction.matchesConfirmed(draw.source, ItemStack.EMPTY)
                    && transaction.matchesConfirmed(draw.destination, draw.stack);
            if (!moved) continue;
            if (track) origin = storage.recordWithdrawal(draw.stack, box, draw.source, boxSlot,
                    menu.getSlot(draw.destination).getContainerSlot(), origin);
            if (draw == draws.getLast()) primaryDelivered = true;
        }
        return primaryDelivered;
    }
}
