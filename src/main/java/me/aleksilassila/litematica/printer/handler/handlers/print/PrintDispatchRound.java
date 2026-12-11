package me.aleksilassila.litematica.printer.handler.handlers.print;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.aleksilassila.litematica.printer.handler.scan.BufferedPositionIterator;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Merges a finite sorted snapshot with due retries without letting new arrivals starve its tail. */
final class PrintDispatchRound {
    private final PrintTargetScheduler targets;
    private final Set<BlockPos> wokenOrderedRetries = new HashSet<>();
    private List<BlockPos> readyRound = List.of();
    private int readyRoundIndex;
    private long readyRoundGeneration;
    private final LongOpenHashSet readyRoundKeys = new LongOpenHashSet();
    private ScanCandidateIterable warmRound;
    private BufferedPositionIterator warmRoundIterator;
    private BlockPos visitedWarmTarget;
    private long lastDispatchTick;
    private boolean refreshRetryOrder;
    private long warmArrivalRevision;

    PrintDispatchRound(PrintTargetScheduler targets) {
        this.targets = targets;
    }

    void noteOrderedRetry(BlockPos retained) {
        // This round already visited the device in order. Only an unseen barrier can invalidate its tail.
        if (!this.readyRoundKeys.contains(retained.asLong())) {
            if (retained.equals(this.visitedWarmTarget)) this.refreshRetryOrder = true;
            else this.targets.sortedTargets.noteBarrier(retained);
        }
    }

    void clearWakeup(BlockPos pos) {
        this.wokenOrderedRetries.remove(pos);
    }

    void removeReadyTarget(BlockPos pos) {
        this.readyRoundKeys.remove(pos.asLong());
    }

    void requestRetryOrderRefresh() {
        this.refreshRetryOrder = true;
    }

    BlockPos peekReadyTarget(long now, Predicate<BlockPos> eligible) {
        if (targets.preparedTarget != null && eligible.test(targets.preparedTarget)) return targets.preparedTarget;
        if (targets.preparedTarget == null) {
            this.mergeWokenOrderedRetries(now);
            if (this.retryOrderNeedsRefresh(now)) this.startReadyRound(now);
        }
        BlockPos next = this.warmRoundIterator == null ? null : this.warmRoundIterator.peek(this::isFreshWarmTarget);
        if (targets.preparedTarget == null && targets.sortedTargets.hasNewHeldMaterial(next, this.warmArrivalRevision)) {
            this.captureWarmRound();
            next = this.warmRoundIterator.peek(this::isFreshWarmTarget);
        }
        if (next != null && !eligible.test(next)) {
            next = this.warmRoundIterator.peek(pos -> this.isFreshWarmTarget(pos) && eligible.test(pos));
        }
        var order = targets.sortedTargets.targetComparator();
        for (int i = this.readyRoundIndex; i < this.readyRound.size(); i++) {
            BlockPos pos = this.readyRound.get(i);
            if (targets.retryTargets.contains(pos) && !targets.materialWaiting.containsKey(pos)
                    && targets.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now
                    && (next == null || order.compare(pos, next) < 0) && eligible.test(pos)) next = pos;
        }
        if (next != null) return next;
        // The current snapshot may predate stopIteration's refill. Only an exhausted
        // round may look into that refill; it must not jump ahead of its remaining tail.
        next = targets.sortedTargets.peekPosition(pos -> !targets.retryTargets.contains(pos) && eligible.test(pos));
        for (BlockPos pos : targets.retryTargets) {
            if (!targets.materialWaiting.containsKey(pos) && targets.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now
                    && (next == null || order.compare(pos, next) < 0) && eligible.test(pos)) next = pos;
        }
        return next;
    }

    ScanCandidateIterable readyOrdinaryTargets(long now, @Nullable BlockPos continuation,
                                                       boolean preparedHandConflicted,
                                                       Consumer<BlockPos> consumeContinuationPriority) {
        this.visitedWarmTarget = null;
        targets.sortedTargets.discardDelivery();
        targets.promoteReadyMaterials(now);
        this.mergeWokenOrderedRetries(now);
        if (this.retryOrderNeedsRefresh(now) || !this.hasReadyRoundTarget(now)) this.startReadyRound(now);
        this.lastDispatchTick = now;
        long snapshotGeneration = targets.generation;
        long roundGeneration = this.readyRoundGeneration;
        return new ScanCandidateIterable() {
            private BlockPos nextContinuation = continuation;

            @Override public boolean isValid() {
                return snapshotGeneration == targets.generation && roundGeneration == readyRoundGeneration;
            }
            @Override public boolean isBuffered() { return true; }
            @Override public ScanAvailability availability() {
                return this.isValid() && (targets.preparedTarget != null || this.nextContinuation != null || hasReadyRoundTarget(now))
                        ? ScanAvailability.READY : ScanAvailability.COMPLETE;
            }
            @Override public Iterator<BlockPos> iterator() {
                return new Iterator<>() {
                    @Override public boolean hasNext() {
                        return isValid() && (targets.preparedTarget != null || nextContinuation != null
                                || !newBarrierPrecedesWarmHead() && hasReadyRoundTarget(now));
                    }
                    @Override public BlockPos next() {
                        if (!this.hasNext()) throw new NoSuchElementException("ready print targets are exhausted");
                        visitedWarmTarget = null;
                        // A conflicted hand needs recovery first. Let the confirmed device register
                        // its continuation without discarding the prepared target.
                        BlockPos pos = targets.preparedTarget != null && (nextContinuation == null || !preparedHandConflicted)
                                ? targets.preparedTarget : nextContinuation;
                        if (pos != null) {
                            if (pos.equals(nextContinuation)) {
                                nextContinuation = null;
                                consumeContinuationPriority.accept(pos);
                            }
                            targets.forgetPreparation(pos);
                            return pos;
                        }
                        if (hasReadyRetry(now)) {
                            BlockPos nextWarmTarget = warmHead();
                            if (nextWarmTarget == null
                                    || targets.sortedTargets.targetComparator().compare(readyRound.get(readyRoundIndex), nextWarmTarget) <= 0) {
                                BlockPos retry = readyRound.get(readyRoundIndex++);
                                targets.forgetPreparation(retry);
                                return retry;
                            }
                        } else if (unclaimedWarmRound() && warmArrivalRevision != targets.sortedTargets.arrivalRevision()) {
                            // A round without retries checked only membership in hasNext().
                            warmHead();
                        }
                        visitedWarmTarget = warmRoundIterator.next();
                        return visitedWarmTarget;
                    }
                };
            }
        };
    }

    private boolean retryOrderNeedsRefresh(long now) {
        return this.refreshRetryOrder && now != this.lastDispatchTick || this.newBarrierPrecedesWarmHead();
    }

    boolean wakeOrderedRetry(BlockPos pos) {
        if (!Boolean.FALSE.equals(targets.sortedMode) && targets.orderedRetries.contains(pos)) {
            this.wokenOrderedRetries.add(pos.immutable());
            return true;
        }
        return false;
    }

    private void mergeWokenOrderedRetries(long now) {
        if (this.wokenOrderedRetries.isEmpty() || this.warmRound == null || now == this.lastDispatchTick) return;
        // Only a changed prerequisite can interrupt the warm material group. Timers rejoin at the next round.
        Set<BlockPos> remaining = new HashSet<>(this.readyRound.subList(this.readyRoundIndex, this.readyRound.size()));
        remaining.addAll(this.wokenOrderedRetries);
        for (BlockPos pos : this.wokenOrderedRetries) this.readyRoundKeys.add(pos.asLong());
        this.wokenOrderedRetries.clear();
        this.readyRound = new ArrayList<>(remaining);
        this.readyRound.sort(targets.sortedTargets.targetComparator());
        this.readyRoundIndex = 0;
        this.readyRoundGeneration++;
    }

    private boolean newBarrierPrecedesWarmHead() {
        BlockPos barrier = targets.sortedTargets.newBarrier();
        if (barrier == null || this.warmRoundIterator == null) return false;
        if (!this.warmRound.isValid()) return true;
        BlockPos head = this.warmRoundIterator.peek(this::isFreshWarmTarget);
        return head != null && targets.sortedTargets.targetComparator().compare(barrier, head) <= 0;
    }

    private void startReadyRound(long now) {
        this.refreshRetryOrder = false;
        this.readyRound = new ArrayList<>(targets.retryTargets.stream()
                .filter(pos -> targets.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now).toList());
        if (this.readyRound.size() > 1) this.readyRound.sort(targets.sortedTargets.targetComparator());
        this.readyRoundIndex = 0;
        this.readyRoundKeys.clear();
        for (BlockPos pos : this.readyRound) this.readyRoundKeys.add(pos.asLong());
        this.wokenOrderedRetries.clear();
        this.captureWarmRound();
        targets.sortedTargets.acknowledgeBarriers();
        this.readyRoundGeneration++;
    }

    private boolean hasReadyRoundTarget(long now) {
        if (this.warmRound != null && !this.warmRound.isValid()) this.captureWarmRound();
        // With no competing retry, readiness needs only membership. Rank at delivery,
        // after any change to movement or the player's hand since the previous peek.
        if (this.unclaimedWarmRound()) return this.warmRoundIterator != null && this.warmRoundIterator.hasNext();
        return this.hasReadyRetry(now) || this.warmHead() != null;
    }

    private boolean unclaimedWarmRound() {
        return targets.retryTargets.isEmpty() && this.readyRoundKeys.isEmpty();
    }

    private void captureWarmRound() {
        this.warmRound = targets.sortedTargets.bufferedPositions();
        this.warmRoundIterator = (BufferedPositionIterator) this.warmRound.iterator();
        this.warmArrivalRevision = targets.sortedTargets.arrivalRevision();
    }

    private boolean isFreshWarmTarget(BlockPos pos) {
        // A previous attempt in this round must not claim a newly admitted adjustment.
        return !targets.retryTargets.contains(pos);
    }

    private BlockPos warmHead() {
        // Availability at the end of a tick must not commit a different material before a withdrawal arrives.
        while (this.warmRoundIterator != null && this.warmRoundIterator.hasNext()) {
            BlockPos pos = this.warmRoundIterator.peek(ignored -> true);
            if (targets.sortedTargets.hasNewHeldMaterial(pos, this.warmArrivalRevision)) {
                this.captureWarmRound();
                continue;
            }
            if (pos == null || this.isFreshWarmTarget(pos)) return pos;
            targets.sortedTargets.skipClaimed(this.warmRoundIterator);
        }
        return null;
    }

    private boolean hasReadyRetry(long now) {
        while (this.readyRoundIndex < this.readyRound.size()) {
            BlockPos pos = this.readyRound.get(this.readyRoundIndex);
            if (targets.retryTargets.contains(pos)
                    && targets.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now) return true;
            this.readyRoundIndex++;
        }
        return false;
    }

    void clearReadyRound() {
        this.readyRound = List.of();
        this.readyRoundIndex = 0;
        this.readyRoundKeys.clear();
        this.warmRound = null;
        this.warmRoundIterator = null;
        this.visitedWarmTarget = null;
        this.wokenOrderedRetries.clear();
        this.refreshRetryOrder = false;
        this.readyRoundGeneration++;
    }
}
