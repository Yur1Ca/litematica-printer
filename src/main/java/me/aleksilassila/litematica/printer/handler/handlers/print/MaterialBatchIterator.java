package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.handler.scan.BufferedPositionIterator;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue.Target;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

import java.util.*;
import java.util.function.*;

/** A finite construction-ordered snapshot. Only consecutive independent targets on one layer can trade places. */
final class MaterialBatchIterator implements BufferedPositionIterator {
    private final List<Target> targets;
    private final Supplier<Item> held;
    private final Supplier<Item> group;
    private final Predicate<Item> unavailable;
    private final Supplier<Set<Item>> carried;
    private final Supplier<MovingPrintWindow> movement;
    private final BooleanSupplier valid;
    private final Predicate<Target> live;
    private final Consumer<Target> remove;
    private final List<BlockPos> fences;
    private final Collection<BlockPos> liveFences;
    private final Comparator<BlockPos> order;
    private final Map<Item, ArrayDeque<Integer>> byItem = new LinkedHashMap<>();
    private int start, end, fenceIndex;

    MaterialBatchIterator(List<Target> targets, Supplier<Item> held, Supplier<Item> group,
                          Predicate<Item> unavailable, Supplier<Set<Item>> carried, Supplier<MovingPrintWindow> movement,
                          BooleanSupplier valid, Predicate<Target> live, Consumer<Target> remove, Collection<BlockPos> fences,
                          Comparator<BlockPos> order) {
        this.targets = targets;
        this.held = held;
        this.group = group;
        this.unavailable = unavailable;
        this.carried = carried;
        this.movement = movement;
        this.valid = valid;
        this.live = live;
        this.remove = remove;
        this.fences = new ArrayList<>(fences);
        this.liveFences = fences;
        this.fences.sort(order);
        this.order = order;
    }

    private void openSegment() {
        this.byItem.clear();
        BlockPos first = this.targets.get(this.start).pos();
        while (this.fenceIndex < this.fences.size()
                && (!this.liveFences.contains(this.fences.get(this.fenceIndex))
                    || this.order.compare(this.fences.get(this.fenceIndex), first) < 0)) this.fenceIndex++;
        BlockPos fence = this.fenceIndex < this.fences.size() ? this.fences.get(this.fenceIndex) : null;
        while (this.end < this.targets.size()) {
            Target target = this.targets.get(this.end);
            if (!this.live.test(target)) {
                this.end++;
                continue;
            }
            if (target.pos().getY() != first.getY() || fence != null && this.order.compare(target.pos(), fence) >= 0) break;
            Item item = target.material();
            if (item == null) break;
            this.byItem.computeIfAbsent(item, ignored -> new ArrayDeque<>()).addLast(this.end++);
        }
        if (this.end == this.start) this.end++; // A device or retry keeps its exact position.
    }

    private boolean available(int index) {
        return this.live.test(this.targets.get(index));
    }

    private void advance() {
        while (this.start < this.targets.size()) {
            if (this.start == this.end) this.openSegment();
            if (this.available(this.start)) break;
            this.start++;
        }
    }

    private int firstMatch(Item item, Predicate<BlockPos> eligible) {
        var matches = this.byItem.get(item);
        if (matches == null) return -1;
        while (!matches.isEmpty() && !this.available(matches.getFirst())) matches.removeFirst();
        for (int index : matches) {
            if (this.available(index) && eligible.test(this.targets.get(index).pos())) return index;
        }
        return -1;
    }

    private int nextIndex(Predicate<BlockPos> eligible) {
        if (!this.hasNext()) return -1;
        Item hand = this.held.get();
        MovingPrintWindow window = this.movement.get();
        if (window != null && !this.byItem.isEmpty()) {
            // A held match beats every other class. Only pay for a separate pass when the
            // segment actually contains that material; recheck live membership and stock.
            if (hand != null && this.byItem.containsKey(hand) && !this.unavailable.test(hand)) {
                int moving = this.movingMatch(window, eligible, hand, null);
                if (moving >= 0) return moving;
            }
            int moving = this.movingMatch(window, eligible, hand, this.carried == null ? Set.of() : this.carried.get());
            if (moving >= 0) return moving;
        }
        Item current = this.group == null ? null : this.group.get();
        int active = current != null && !this.unavailable.test(current) ? this.firstMatch(current, eligible) : -1;
        if (active >= 0 && (current == hand || this.carried == null)) return active;
        if (hand != null && hand != current && (this.group == null || !this.unavailable.test(hand))) {
            int matching = this.firstMatch(hand, eligible);
            if (matching >= 0) return matching;
        }
        if (this.group != null && this.carried != null && this.byItem.size() > 1) {
            Set<Item> stock = this.carried.get();
            if (active >= 0 && stock.contains(current)) return active;
            int first = Integer.MAX_VALUE;
            for (Item item : stock) {
                if (this.unavailable.test(item)) continue;
                int matching = this.firstMatch(item, eligible);
                if (matching == this.start) return matching;
                if (matching >= 0) first = Math.min(first, matching);
            }
            if (first != Integer.MAX_VALUE) return first;
        }
        if (active >= 0) return active;
        if (this.group != null || hand == null) {
            // First discovery defines the order of the remaining groups in this segment.
            for (Item item : this.byItem.keySet()) {
                if (this.unavailable.test(item)) continue;
                int matching = this.firstMatch(item, eligible);
                if (matching >= 0) return matching;
            }
        }
        for (int index = this.start; index < this.targets.size(); index++) {
            if (this.available(index) && eligible.test(this.targets.get(index).pos())) return index;
        }
        return -1;
    }

    /** With no stock supplied, only the selected material participates. */
    private int movingMatch(MovingPrintWindow window, Predicate<BlockPos> eligible, Item hand, Set<Item> stock) {
        int best = -1, bestRank = Integer.MAX_VALUE;
        double bestOrder = Double.POSITIVE_INFINITY;
        int limit = Math.min(this.end, this.start + MovingPrintWindow.MAX_CANDIDATES);
        for (int i = this.start; i < limit; i++) {
            Target target = this.targets.get(i);
            Item item = target.material();
            BlockPos pos = target.pos();
            if (item == null || stock == null && item != hand || !this.live.test(target) || !eligible.test(pos)
                    || this.unavailable.test(item) || !window.inRange(pos, 0)) continue;
            int rank = 0;
            if (item != hand) rank = stock.contains(item) ? 1 : window.inRange(pos, 3) ? 2 : 3;
            if (rank > bestRank) continue;
            // Spend carried stock before it leaves reach. For a withdrawal, the target
            // must still be reachable after the supply arrives.
            double order = window.exitOrder(pos);
            if (rank >= 2) order = -order;
            if (rank < bestRank || order < bestOrder) {
                best = i;
                bestRank = rank;
                bestOrder = order;
            }
        }
        return best;
    }

    List<Item> upcomingMaterials(MovingPrintWindow window, BiPredicate<BlockPos, Item> eligible) {
        if (!this.hasNext() || this.byItem.isEmpty()) return List.of();
        Map<Item, Double> scores = new LinkedHashMap<>();
        int limit = Math.min(this.end, this.start + MovingPrintWindow.MAX_CANDIDATES);
        for (int i = this.start; i < limit; i++) {
            Target target = this.targets.get(i);
            if (!this.live.test(target)) continue;
            BlockPos pos = target.pos();
            double priority = window.supplyOrder(pos);
            if (!Double.isFinite(priority)) continue;
            Item item = target.material();
            if (item != null && priority < scores.getOrDefault(item, Double.POSITIVE_INFINITY) && eligible.test(pos, item)) {
                scores.put(item, priority);
            }
        }
        // The open box applies its own quota after matching these ranked materials to its slots.
        return scores.entrySet().stream().sorted(Map.Entry.comparingByValue()).map(Map.Entry::getKey).toList();
    }

    @Override public BlockPos peek(Predicate<BlockPos> eligible) {
        int index = this.nextIndex(eligible);
        return index < 0 || !this.valid.getAsBoolean() ? null : this.targets.get(index).pos();
    }

    @Override public boolean hasNext() {
        if (!this.valid.getAsBoolean()) return false;
        this.advance();
        return this.start < this.targets.size();
    }

    @Override public BlockPos next() {
        int index = this.nextIndex(pos -> true);
        if (index < 0 || !this.valid.getAsBoolean()) throw new NoSuchElementException();
        Target target = this.targets.get(index);
        this.remove.accept(target);
        return target.pos();
    }
}
