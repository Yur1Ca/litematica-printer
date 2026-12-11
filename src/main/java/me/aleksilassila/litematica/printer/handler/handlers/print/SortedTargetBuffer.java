package me.aleksilassila.litematica.printer.handler.handlers.print;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue.Target;
import me.aleksilassila.litematica.printer.handler.scan.BufferedPositionIterator;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Refills the sorted print buffer and builds finite, revision-guarded views for consumers. */
final class SortedTargetBuffer {
    private SortedTargetBuffer() {}

    private static int refillCapacity(SortedSchematicTargetQueue buffer, int desired) {
        int remaining = SortedSchematicTargetQueue.MAX_SORT_BUFFER - buffer.queue.size();
        if (remaining >= desired || buffer.unreachableBarriers == 0) return Math.min(remaining, desired);
        // Retention for re-entry must not take buffer space away from reachable work.
        var iterator = buffer.barrierReach.entrySet().iterator();
        while (remaining < desired && buffer.unreachableBarriers > 0 && iterator.hasNext()) {
            var barrier = iterator.next();
            if (barrier.getValue()) continue;
            BlockPos pos = barrier.getKey();
            iterator.remove();
            buffer.unreachableBarriers--;
            buffer.queue.remove(pos.asLong());
            buffer.reoffer("print_sorted", pos);
            remaining++;
        }
        return remaining;
    }

    static void fill(SortedSchematicTargetQueue buffer, List<PrinterBox> sourceBoxes, ClientLevel level, WorldSchematic schematic,
                      LocalPlayer player, int scanGuardLimit, boolean fillWhenBuffered,
                      Predicate<BlockPos> candidateFilter) {
        if (!buffer.isValid()) {
            if (buffer.sourceGuard.isScopeCurrent()) {
                buffer.retainTargets(buffer.sourceGuard::isChunkCurrent);
            } else {
                buffer.clearQueue();
            }
            buffer.invalidateViews();
            buffer.hasMoreSource = true;
            buffer.lastFillTick = Long.MIN_VALUE;
        }
        // Observe schematic replacement even after a clean queue has exhausted its old source.
        // Creating the iterable does not consume a candidate or advance its cursor.
        Iterable<BlockPos> candidates = buffer.scanEngine.iterable(
                "print_sorted", sourceBoxes, level, schematic, player, scanGuardLimit,
                ScanIntent.PRINT, pos -> true,
                pos -> !buffer.queue.containsKey(pos.asLong()) && candidateFilter.test(pos)
        );
        buffer.sourceGuard = candidates instanceof ScanCandidateIterable scanSource ? scanSource : null;
        if (buffer.sourceGuard != null) {
            // Owner wakeups and due repair can reopen a completed source without changing the
            // world's dirty revision. Initial availability observes pending work without scanning.
            buffer.hasMoreSource = buffer.sourceGuard.availability() != ScanAvailability.COMPLETE;
        }
        long printSourceRevision = buffer.scanEngine.printSourceRevision();
        if (printSourceRevision != buffer.lastPrintSourceRevision) {
            // Ready retries can predate the first cold scan of this scope. Only a replacement
            // of a previously observed source invalidates those positions and their finite round.
            if (buffer.lastPrintSourceRevision != Long.MIN_VALUE) {
                buffer.clearQueue();
                buffer.invalidateViews();
            }
            buffer.hasMoreSource = true;
            buffer.lastFillTick = Long.MIN_VALUE;
            buffer.lastPrintSourceRevision = printSourceRevision;
        }
        // Source identity changes are observed before returning old work, but ready work does
        // not wait for candidate production. The owner replenishes after its execution slice.
        int runnable = buffer.runnableCount();
        if (!fillWhenBuffered && runnable != 0 && !buffer.collectingPlan) return;
        long currentTick = level.getGameTime();
        long dirtyVersion = buffer.scanEngine.dirtyVersion();
        boolean dirtyChanged = dirtyVersion != buffer.lastDirtyVersion;
        int configuredThroughput = Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
        int targetBufferSize = configuredThroughput > 0
                ? Math.min(SortedSchematicTargetQueue.MAX_SORT_BUFFER, Math.max(256, configuredThroughput * 16))
                : SortedSchematicTargetQueue.MAX_SORT_BUFFER;
        int lowWater = configuredThroughput == 0 ? targetBufferSize : Math.max(configuredThroughput * 4, 16);
        if (!SortedSchematicTargetQueue.shouldRefill(
                currentTick,
                buffer.lastFillTick,
                dirtyChanged,
                buffer.hasMoreSource,
                runnable,
                targetBufferSize,
                lowWater
        )) {
            return;
        }
        buffer.lastFillTick = currentTick;
        buffer.lastDirtyVersion = dirtyVersion;
        int remainingBuffer = Math.max(1, targetBufferSize - runnable);
        if (runnable != 0 && !buffer.collectingPlan) {
            int refillSlice = configuredThroughput > 0 ? Math.max(16, configuredThroughput * 2) : 256;
            remainingBuffer = Math.min(remainingBuffer, refillSlice);
        }
        int collectLimit = refillCapacity(buffer, scanGuardLimit > 0
                ? Math.min(scanGuardLimit, remainingBuffer) : remainingBuffer);
        int collected = 0;
        int firstLayer = runnable == 0 ? Integer.MIN_VALUE : buffer.queue.get(buffer.queue.firstLongKey()).pos().getY();
        boolean anotherLayer = false;
        Comparator<BlockPos> order = buffer.targetComparator();
        // Charge admission before the next lookup, including on the first slice of a cold scan.
        Predicate<BlockPos> admit = buffer.scanEngine.budgetClassification("print_sorted", candidate -> buffer.append(candidate, order));
        buffer.hasMoreSource = false;
        long collectionStart = buffer.scanEngine.timing().start();
        try {
            Iterator<BlockPos> iterator = candidates.iterator();
            // hasNext() can advance the scan session. Check capacity before even probing it,
            // so the first candidate of the next batch remains in the source cursor.
            while (collected < collectLimit && iterator.hasNext()) {
                BlockPos candidate = iterator.next();
                if (admit.test(candidate)) {
                    if (firstLayer == Integer.MIN_VALUE) firstLayer = candidate.getY();
                    else if (candidate.getY() != firstLayer) anotherLayer = true;
                    collected++;
                }
            }
            buffer.hasMoreSource = collected >= collectLimit;
            if (candidates instanceof ScanCandidateIterable scanSource) {
                if (scanSource.availability() == ScanAvailability.PAUSED) buffer.hasMoreSource = true;
                else if (scanSource.availability() == ScanAvailability.COMPLETE) buffer.hasMoreSource = false;
            }
        } finally {
            buffer.scanEngine.timing().finish("print", Stage.PRINT_COLLECTION, collectionStart);
        }
        // A dense, unlimited cold start can span several discovery slices. Seal once, before
        // switching materials, so a partial slice does not scatter a full stack across the inventory.
        if (!buffer.planSealed && buffer.stableGroups.getAsBoolean()) {
            if (!buffer.hasMoreSource || buffer.runnableCount() >= targetBufferSize || anotherLayer
                    || !buffer.barrierReach.isEmpty() || buffer.collectingPlan && collected == 0) {
                buffer.planSealed = true;
                buffer.collectingPlan = false;
            } else if (buffer.runnableCount() >= 16) {
                buffer.collectingPlan = true;
            }
        }
        // The source already has construction order. The bounded iterator snapshot below also
        // merges newly discovered earlier ranks with positions retained from an older slice.
    }

    static BlockPos peekPosition(SortedSchematicTargetQueue buffer, Predicate<BlockPos> eligible) {
        if (buffer.collectingPlan || buffer.sourceGuard != null && !buffer.sourceGuard.isValid()) return null;
        if (buffer.batchMaterial != null) {
            return buffer.previewIterator().peek(eligible);
        }
        BlockPos next = null;
        Comparator<BlockPos> order = buffer.targetComparator();
        for (Target target : buffer.queue.values()) {
            BlockPos pos = target.pos();
            if (!eligible.test(pos)) continue;
            if (buffer.insertionOrdered) return pos;
            if (next == null || order.compare(pos, next) < 0) next = pos;
        }
        return next;
    }

    static BufferedPositionIterator previewIterator(SortedSchematicTargetQueue buffer) {
        if (buffer.preview == null || buffer.previewGeneration != buffer.generation) {
            buffer.preview = buffer.iterator();
            buffer.previewGeneration = buffer.generation;
        }
        return buffer.preview;
    }

    static BufferedPositionIterator iterator(SortedSchematicTargetQueue buffer, ScanCandidateIterable view) {
        List<Target> snapshot = buffer.collectingPlan ? List.of() : new ArrayList<>(buffer.queue.values());
        ScanCandidateIterable guard = buffer.sourceGuard;
        long snapshotGeneration = buffer.generation;
        BooleanSupplier valid = () -> snapshotGeneration == buffer.generation && buffer.validGuard(guard)
                && (view == null || view.isValid());
        if (snapshot.size() > 1 && !buffer.insertionOrdered) {
            long sortStart = buffer.scanEngine.timing().start();
            try {
                snapshot.sort(Comparator.comparing(Target::pos, buffer.targetComparator()));
                // Reorder the same live membership once. Older iterators keep their own
                // finite snapshots; later monotone refills and removals need no repeat sort.
                buffer.queue.clear();
                for (Target target : snapshot) buffer.queue.put(target.pos().asLong(), target);
                buffer.insertionOrdered = true;
            }
            finally { buffer.scanEngine.timing().finish("print", Stage.PRINT_SORT, sortStart); }
        }
        if (buffer.batchMaterial != null && snapshot.size() > 1) {
            return new MaterialBatchIterator(snapshot, buffer.held, buffer.stableGroups.getAsBoolean() ? () -> buffer.activeGroup : null,
                    item -> item == buffer.reservedHand.get() || buffer.missingGroups.contains(item), buffer.carriedMaterials, () -> buffer.movement,
                    valid, buffer::isQueued, buffer::take, buffer.retryFences, buffer.targetComparator());
        }
        return new BufferedPositionIterator() {
            private int index;

            @Override public BlockPos peek(Predicate<BlockPos> eligible) {
                if (!valid.getAsBoolean()) return null;
                for (int i = this.index; i < snapshot.size(); i++) {
                    Target target = snapshot.get(i);
                    if (buffer.isQueued(target) && eligible.test(target.pos())) return target.pos();
                }
                return null;
            }

            @Override
            public boolean hasNext() {
                if (!valid.getAsBoolean()) return false;
                while (this.index < snapshot.size() && !buffer.isQueued(snapshot.get(this.index))) this.index++;
                return this.index < snapshot.size();
            }

            @Override
            public BlockPos next() {
                if (!this.hasNext()) {
                    throw new java.util.NoSuchElementException("sorted schematic target queue is exhausted");
                }
                Target result = snapshot.get(this.index++);
                buffer.take(result);
                return result.pos();
            }
        };
    }
}
