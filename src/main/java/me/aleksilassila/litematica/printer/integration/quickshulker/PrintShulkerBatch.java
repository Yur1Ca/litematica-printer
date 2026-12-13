package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.integration.quickshulker.OrderedStorageEntry.WholeReturn;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Keeps the demanded stack in the working hand and stages other reachable materials in empty main slots. */
final class PrintShulkerBatch {
    private record Move(int source, int destination, ItemStack stack) { }
    private record Lane(int hand, int stagingSlot, WholeReturn giveBack, Move take) { }
    private final AbstractContainerMenu menu;
    private final LocalPlayer player;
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
        if (upcoming.isEmpty() && !mustMakeRoom) return null;
        return start(client, menu, () -> upcoming, reserve, primary, hand, reservedSources, boxInventorySlot,
                parking, mustMakeRoom, giveBack, additionalHands, null);
    }

    static PrintShulkerBatch start(Minecraft client, AbstractContainerMenu menu, Supplier<List<Item>> findUpcoming, int reserve,
                                    int primary, int hand, int reservedSources, int boxInventorySlot, int parking,
                                    boolean mustMakeRoom, Supplier<List<OrderedStorageEntry>> giveBack,
                                    Supplier<List<Integer>> additionalHands, Supplier<List<Item>> nearby) {
        if (!menu.getCarried().isEmpty()) return null;
        boolean perStack = reserve > 0 && PrintReservePolicy.perStackEnabled();
        if (perStack && (mustMakeRoom || PrintReservePolicy.allowance(menu.getSlot(primary).getItem(), reserve) <= 0)) return null;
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
        int parkingIndex = parking < 0 ? -1 : menu.getSlot(parking).getContainerSlot();
        long emptyMainSlots = 0L;
        for (var slot : menu.slots) {
            if (slot.container != player.getInventory()) continue;
            int index = slot.getContainerSlot();
            // Some server plugins hold the carried box until close, leaving its own slot temporarily empty.
            if (index >= 9 && index < 36 && index != boxInventorySlot && index != parkingIndex
                    && slot.getItem().isEmpty() && (emptyMainSlots & (1L << index)) == 0) {
                emptyMainSlots |= 1L << index;
                if (empty.size() < 4) empty.add(slot.index);
            }
        }
        var hands = additionalHands.get();
        var otherHands = mustMakeRoom ? List.<Integer>of() : hands.stream().distinct().filter(index -> {
            var slot = menu.getSlot(index);
            return index != hand && (parking >= 0 || slot.getItem().isEmpty()) && isWorkingLane(slot, player, boxInventorySlot);
        }).toList();
        // Optional draws use only space left after the primary withdrawal.
        if (!mustMakeRoom && empty.isEmpty() && (parking >= 0 || otherHands.isEmpty())) return null;
        var upcoming = findUpcoming.get();
        var nearbyHands = nearby == null ? List.<Integer>of() : otherHands;
        if (upcoming.isEmpty() && !mustMakeRoom && nearbyHands.size() < (parking >= 0 ? 1 : 2)) return null;
        var loose = new HashMap<Item, Integer>();
        for (var slot : menu.slots) {
            if (slot.container != player.getInventory()) continue;
            int index = slot.getContainerSlot();
            if (index < 0 || index >= 36 || index == boxInventorySlot) continue;
            var stack = slot.getItem();
            if (perStack && PrintReservePolicy.allowance(stack, reserve) <= 0) continue;
            if (!stack.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(stack)) {
                loose.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
        var sources = new HashMap<Item, Integer>();
        Item demanded = menu.getSlot(primary).getItem().getItem();
        for (int i = 0; i < 27; i++) {
            var stock = menu.getSlot(i).getItem();
            if (i != primary && (reservedSources & (1 << i)) == 0 && !stock.isEmpty() && !stock.is(demanded)
                    && stock.getMaxStackSize() > 1 && stock.getComponentsPatch().isEmpty()
                    && (!perStack || stock.getCount() > reserve)
                    && VoidWarehouseTriggerItem.isUsableAsMaterial(stock)) {
                int carried = loose.getOrDefault(stock.getItem(), 0);
                if (carried <= reserve && carried + stock.getCount() > reserve) sources.putIfAbsent(stock.getItem(), i);
            }
        }
        var extraSources = new ArrayList<Integer>(4);
        collectSources(upcoming, sources, extraSources, 4);
        // Reuse the already-open supply box while returning obsolete stock to make room.
        if (mustMakeRoom && nearby != null && extraSources.size() < 4 && !sources.isEmpty()) {
            collectSources(nearby.get(), sources, extraSources, 4);
        }
        // Nearby supplies share the primary's existing stages. Keep one empty slot for the next request.
        int nearbyLimit = Math.min(4, nearbyHands.size() - 1);
        if (parking >= 0) {
            // The primary already owns its parking slot. A second lane needs its own slot plus a spare.
            int availableParking = Long.bitCount(emptyMainSlots) - 1;
            nearbyLimit = extraSources.isEmpty() ? Math.min(4, Math.min(nearbyHands.size(), availableParking)) : 0;
        }
        if (extraSources.size() < nearbyLimit && !sources.isEmpty()) {
            var combined = new ArrayList<>(extraSources);
            collectSources(nearby.get(), sources, combined, nearbyLimit);
            if (combined.size() > extraSources.size()) {
                var parallel = new PrintShulkerBatch(client, menu, boxInventorySlot);
                if (parallel.planLanes(primary, hand, parking, combined, nearbyHands, empty, List.of(), parking >= 0)) return parallel;
            }
        }
        var workingSlots = extraSources.isEmpty() && !mustMakeRoom ? List.<Integer>of() : hands;
        // Only the required withdrawal may make room by returning an existing loan.
        var candidates = handFree ? List.<OrderedStorageEntry>of() : giveBack.get();
        if (workingSlots.stream().anyMatch(index -> index != hand)) {
            var parallel = new PrintShulkerBatch(client, menu, boxInventorySlot);
            if (parallel.planLanes(primary, hand, parking, extraSources, workingSlots, empty, candidates, false)) return parallel;
        }
        var batch = new PrintShulkerBatch(client, menu, boxInventorySlot);
        batch.hand = hand;
        if (parking >= 0 && !batch.park(hand, parking)) return null;
        if (!handFree && !batch.planReturns(candidates, empty, extraSources.size())) return null;
        for (int source : extraSources) {
            if (batch.draws.size() == empty.size()) break;
            var stock = menu.getSlot(source).getItem();
            int destination = empty.get(batch.draws.size());
            if (!batch.transaction.swap(source, hand) || !batch.transaction.swap(destination, hand)) return null;
            batch.draws.add(new Move(source, destination, stock.copy()));
        }
        if (batch.draws.isEmpty() && batch.returns.isEmpty()
                || !batch.transaction.swap(primary, hand)) return null;
        batch.draws.add(new Move(primary, hand, menu.getSlot(primary).getItem().copy()));
        return batch.transaction.send() ? batch : null;
    }

    private static void collectSources(List<Item> upcoming, Map<Item, Integer> sources, List<Integer> selected, int limit) {
        for (Item item : upcoming) {
            if (selected.size() == limit) break;
            Integer source = sources.remove(item);
            if (source != null) selected.add(source);
        }
    }

    private static boolean isWorkingLane(Slot slot, LocalPlayer player, int boxInventorySlot) {
        var held = slot.getItem();
        return slot.container == player.getInventory() && slot.getContainerSlot() >= 0 && slot.getContainerSlot() < 9
                && slot.getContainerSlot() != boxInventorySlot && (held.isEmpty() || held.getItem() instanceof net.minecraft.world.item.BlockItem
                && held.getMaxStackSize() > 1 && held.getComponentsPatch().isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(held));
    }

    private boolean park(int working, int destination) {
        if (!transaction.stagePlayer(destination, working)) return false;
        parked.add(new Move(working, destination, menu.getSlot(working).getItem().copy()));
        return true;
    }

    /** Each permitted hand has an independent, disjoint source, optional return and final draw. */
    private boolean planLanes(int primary, int primaryHand, int parking, List<Integer> extras, List<Integer> hands,
                              List<Integer> freeMain, List<OrderedStorageEntry> candidates, boolean requireAll) {
        var allowed = new ArrayList<Integer>();
        allowed.add(primaryHand);
        for (int slot : hands) {
            if (allowed.contains(slot)) continue;
            if (isWorkingLane(menu.getSlot(slot), player, boxInventorySlot)) allowed.add(slot);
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
        if (lanes.isEmpty() || requireAll && lanes.size() != extras.size() + 1) return false;
        int drawsPlanned = lanes.size();
        if (parking < 0 && freeMain.isEmpty() && !bySlot.isEmpty()
                && lanes.stream().allMatch(lane -> lane.giveBack != null)
                && allowed.stream().noneMatch(slot -> menu.getSlot(slot).getItem().isEmpty())) {
            // Use an existing receipt stage to leave room for the next request in a full pack.
            for (int working : allowed) {
                if (lanes.stream().anyMatch(lane -> lane.hand == working)) continue;
                var spare = bySlot.get(working);
                if (spare == null) {
                    spare = bySlot.values().stream().filter(move -> move.entry().playerInventorySlot >= 9)
                            .findFirst().orElse(null);
                }
                if (spare == null) continue;
                int stage = spare.playerSlot() == working ? -1 : spare.playerSlot();
                lanes.add(new Lane(working, stage, spare, null));
                break;
            }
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
        for (int i = 0; i < drawsPlanned; i++) {
            var lane = lanes.get(i);
            if (!transaction.swap(lane.take.source, lane.hand)) return false;
        }
        for (int i = 1; i < drawsPlanned; i++) draws.add(lanes.get(i).take);
        draws.add(lanes.getFirst().take);
        return (returns.isEmpty() || returningTo.beginReturn(player, menu)) && transaction.send();
    }

    private boolean planReturns(List<OrderedStorageEntry> eligible, List<Integer> empty, int slotsNeeded) {
        var entries = new ArrayList<>(eligible);
        int handIndex = menu.getSlot(hand).getContainerSlot();
        entries.sort(Comparator.comparing(entry -> entry.playerInventorySlot != handIndex));
        boolean handEmpty = false;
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
