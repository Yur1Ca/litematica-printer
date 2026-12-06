package me.aleksilassila.litematica.printer.handler.handlers.print;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.handler.scan.StableCandidateMerge;
import me.aleksilassila.litematica.printer.handler.scan.BoundedTargetSet;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.BufferedPositionIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import java.util.Iterator;
import java.util.NoSuchElementException;
import net.minecraft.core.Direction;
import java.util.function.Predicate;
import java.util.function.LongPredicate;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import org.jetbrains.annotations.Nullable;

/** Owns ordinary print candidates and short-lived retries; workflow stages live elsewhere. */
public final class PrintTargetScheduler {
    private static final Item[] EMPTY_HAND = {Items.AIR};
    private final SortedSchematicTargetQueue sortedTargets;
    private final Runnable resetScanSources;
    private Predicate<BlockPos> sortedCandidateFilter = this::acceptScanCandidate;
    private final Map<BlockPos, Long> retryAfter = new HashMap<>();
    private final Map<BlockPos, Item[]> materialWaiting = new HashMap<>();
    private final Set<BlockPos> ordinaryRetries = new HashSet<>();
    private final Set<BlockPos> orderedRetries = new HashSet<>();
    private final Set<BlockPos> wokenOrderedRetries = new HashSet<>();
    // The inventory coordinator serializes withdrawals. Keep its consumer across scan rounds
    // so another candidate cannot replace the newly delivered stack before its first use.
    private BlockPos withdrawalTarget;
    private Item[] withdrawalItems;
    private BlockPos preparedTarget;
    private BlockPos handSwitchTarget;
    private long handSwitchReceipt;
    private long handSwitchTick;
    private final Set<BlockPos> retryTargets = new BoundedTargetSet(BoundedTargetSet.DEFAULT_CAPACITY,
            pos -> {
                this.retryAfter.remove(pos);
                this.materialWaiting.remove(pos);
                this.ordinaryRetries.remove(pos);
                this.orderedRetries.remove(pos);
                this.wokenOrderedRetries.remove(pos);
                this.forgetPreparation(pos);
            }, this::reofferEvictedTarget);
    private Boolean sortedMode;
    private long generation;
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

    public PrintTargetScheduler(SortedSchematicTargetQueue sortedTargets, Runnable resetScanSources) {
        this.sortedTargets = sortedTargets;
        sortedTargets.useRetryFences(this.orderedRetries);
        this.resetScanSources = resetScanSources;
    }

    private void reofferEvictedTarget(BlockPos pos) {
        this.sortedTargets.reoffer(Boolean.TRUE.equals(this.sortedMode) ? "print_sorted" : "print", pos);
    }

    public boolean setSortedMode(boolean sorted) {
        if (this.sortedMode == null) {
            this.sortedMode = sorted;
            return false;
        }
        if (this.sortedMode == sorted) return false;
        this.sortedMode = sorted;
        this.invalidateCandidates();
        return true;
    }

    public void invalidateCandidates() {
        this.generation++;
        this.clearReadyRound();
        this.retryTargets.clear();
        this.sortedTargets.clear();
        this.resetScanSources.run();
    }

    public void clear() {
        this.generation++;
        this.clearReadyRound();
        this.retryTargets.clear();
        this.sortedTargets.clear();
        this.sortedMode = null;
    }

    public void clearSorted() {
        this.sortedTargets.clear();
    }

    public BlockPos peekReadyTarget(long now) {
        return this.peekReadyTarget(now, pos -> true);
    }

    public BlockPos peekReadyTarget(long now, Predicate<BlockPos> eligible) {
        if (this.preparedTarget != null && eligible.test(this.preparedTarget)) return this.preparedTarget;
        if (this.preparedTarget == null) {
            this.mergeWokenOrderedRetries(now);
            if (this.retryOrderNeedsRefresh(now)) this.startReadyRound(now);
        }
        BlockPos next = this.warmRoundIterator == null ? null : this.warmRoundIterator.peek(this::isFreshWarmTarget);
        if (this.preparedTarget == null && this.sortedTargets.hasNewHeldMaterial(next, this.warmArrivalRevision)) {
            this.captureWarmRound();
            next = this.warmRoundIterator.peek(this::isFreshWarmTarget);
        }
        if (next != null && !eligible.test(next)) {
            next = this.warmRoundIterator.peek(pos -> this.isFreshWarmTarget(pos) && eligible.test(pos));
        }
        var order = this.sortedTargets.targetComparator();
        for (int i = this.readyRoundIndex; i < this.readyRound.size(); i++) {
            BlockPos pos = this.readyRound.get(i);
            if (this.retryTargets.contains(pos) && !this.materialWaiting.containsKey(pos)
                    && this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now
                    && (next == null || order.compare(pos, next) < 0) && eligible.test(pos)) next = pos;
        }
        if (next != null) return next;
        // The current snapshot may predate stopIteration's refill. Only an exhausted
        // round may look into that refill; it must not jump ahead of its remaining tail.
        next = this.sortedTargets.peekPosition(pos -> !this.retryTargets.contains(pos) && eligible.test(pos));
        for (BlockPos pos : this.retryTargets) {
            if (!this.materialWaiting.containsKey(pos) && this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now
                    && (next == null || order.compare(pos, next) < 0) && eligible.test(pos)) next = pos;
        }
        return next;
    }

    public boolean hasPendingWork() {
        return this.sortedTargets.hasPendingWork();
    }

    /** A timed inspection alone has no placement to preview. A prepared hand has a consumer again. */
    public boolean isWaitingForRecheck(BlockPos pos) {
        return this.retryAfter.containsKey(pos) && !pos.equals(this.preparedTarget);
    }

    public boolean hasRunnableWork() {
        return this.hasPendingWork() || !this.retryTargets.isEmpty();
    }

    public int pendingTargetCount() {
        return this.retryTargets.size() + this.sortedTargets.pendingTargetCount();
    }

    public List<BlockPos> retainedTargets() {
        return new ArrayList<>(this.retryTargets);
    }

    public Iterable<BlockPos> mergeOrdinaryTargets(Iterable<BlockPos> source) {
        return this.mergeOrdinaryTargets(source, Long.MAX_VALUE - 1L);
    }

    public Iterable<BlockPos> mergeOrdinaryTargets(Iterable<BlockPos> source, long now) {
        List<BlockPos> ready = this.retryTargets.stream()
                .filter(pos -> this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now).toList();
        return StableCandidateMerge.merge(ready, source, this.sortedTargets.targetComparator(),
                this::retainRetry);
    }

    /** Known ready work does not need a cold source probe before its action can run. */
    public ScanCandidateIterable readyOrdinaryTargets(long now) {
        return this.readyOrdinaryTargets(now, null, false, ignored -> {});
    }

    public ScanCandidateIterable readyOrdinaryTargets(long now, @Nullable BlockPos continuation,
                                                       boolean preparedHandConflicted,
                                                       Consumer<BlockPos> consumeContinuationPriority) {
        this.visitedWarmTarget = null;
        this.sortedTargets.discardDelivery();
        this.promoteReadyMaterials(now);
        this.mergeWokenOrderedRetries(now);
        if (this.retryOrderNeedsRefresh(now) || !this.hasReadyRoundTarget(now)) this.startReadyRound(now);
        this.lastDispatchTick = now;
        long snapshotGeneration = this.generation;
        long roundGeneration = this.readyRoundGeneration;
        return new ScanCandidateIterable() {
            private BlockPos nextContinuation = continuation;

            @Override public boolean isValid() {
                return snapshotGeneration == generation && roundGeneration == readyRoundGeneration;
            }
            @Override public boolean isBuffered() { return true; }
            @Override public ScanAvailability availability() {
                return this.isValid() && (preparedTarget != null || this.nextContinuation != null || hasReadyRoundTarget(now))
                        ? ScanAvailability.READY : ScanAvailability.COMPLETE;
            }
            @Override public Iterator<BlockPos> iterator() {
                return new Iterator<>() {
                    @Override public boolean hasNext() {
                        return isValid() && (preparedTarget != null || nextContinuation != null
                                || !newBarrierPrecedesWarmHead() && hasReadyRoundTarget(now));
                    }
                    @Override public BlockPos next() {
                        if (!this.hasNext()) throw new NoSuchElementException("ready print targets are exhausted");
                        visitedWarmTarget = null;
                        // A conflicted hand needs recovery first. Let the confirmed device register
                        // its continuation without discarding the prepared target.
                        BlockPos pos = preparedTarget != null && (nextContinuation == null || !preparedHandConflicted)
                                ? preparedTarget : nextContinuation;
                        if (pos != null) {
                            if (pos.equals(nextContinuation)) {
                                nextContinuation = null;
                                consumeContinuationPriority.accept(pos);
                            }
                            forgetPreparation(pos);
                            return pos;
                        }
                        if (hasReadyRetry(now)) {
                            BlockPos nextWarmTarget = warmHead();
                            if (nextWarmTarget == null
                                    || sortedTargets.targetComparator().compare(readyRound.get(readyRoundIndex), nextWarmTarget) <= 0) {
                                BlockPos retry = readyRound.get(readyRoundIndex++);
                                forgetPreparation(retry);
                                return retry;
                            }
                        } else if (unclaimedWarmRound() && warmArrivalRevision != sortedTargets.arrivalRevision()) {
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

    private boolean wakeOrderedRetry(BlockPos pos) {
        if (!Boolean.FALSE.equals(this.sortedMode) && this.orderedRetries.contains(pos)) {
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
        this.readyRound.sort(this.sortedTargets.targetComparator());
        this.readyRoundIndex = 0;
        this.readyRoundGeneration++;
    }

    private boolean newBarrierPrecedesWarmHead() {
        BlockPos barrier = this.sortedTargets.newBarrier();
        if (barrier == null || this.warmRoundIterator == null) return false;
        if (!this.warmRound.isValid()) return true;
        BlockPos head = this.warmRoundIterator.peek(this::isFreshWarmTarget);
        return head != null && this.sortedTargets.targetComparator().compare(barrier, head) <= 0;
    }

    private void startReadyRound(long now) {
        this.refreshRetryOrder = false;
        this.readyRound = new ArrayList<>(this.retryTargets.stream()
                .filter(pos -> this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now).toList());
        if (this.readyRound.size() > 1) this.readyRound.sort(this.sortedTargets.targetComparator());
        this.readyRoundIndex = 0;
        this.readyRoundKeys.clear();
        for (BlockPos pos : this.readyRound) this.readyRoundKeys.add(pos.asLong());
        this.wokenOrderedRetries.clear();
        this.captureWarmRound();
        this.sortedTargets.acknowledgeBarriers();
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
        return this.retryTargets.isEmpty() && this.readyRoundKeys.isEmpty();
    }

    private void captureWarmRound() {
        this.warmRound = this.sortedTargets.bufferedPositions();
        this.warmRoundIterator = (BufferedPositionIterator) this.warmRound.iterator();
        this.warmArrivalRevision = this.sortedTargets.arrivalRevision();
    }

    private boolean isFreshWarmTarget(BlockPos pos) {
        // A previous attempt in this round must not claim a newly admitted adjustment.
        return !this.retryTargets.contains(pos);
    }

    private BlockPos warmHead() {
        // Availability at the end of a tick must not commit a different material before a withdrawal arrives.
        while (this.warmRoundIterator != null && this.warmRoundIterator.hasNext()) {
            BlockPos pos = this.warmRoundIterator.peek(ignored -> true);
            if (this.sortedTargets.hasNewHeldMaterial(pos, this.warmArrivalRevision)) {
                this.captureWarmRound();
                continue;
            }
            if (pos == null || this.isFreshWarmTarget(pos)) return pos;
            this.sortedTargets.skipClaimed(this.warmRoundIterator);
        }
        return null;
    }

    private boolean hasReadyRetry(long now) {
        while (this.readyRoundIndex < this.readyRound.size()) {
            BlockPos pos = this.readyRound.get(this.readyRoundIndex);
            if (this.retryTargets.contains(pos)
                    && this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) <= now) return true;
            this.readyRoundIndex++;
        }
        return false;
    }

    private void clearReadyRound() {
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

    public void deferUntil(BlockPos pos, long retryTick) {
        this.retainUntil(pos, retryTick);
    }

    private boolean retainUntil(BlockPos pos, long retryTick) {
        BlockPos retained = pos.immutable();
        this.forgetPreparation(retained);
        if (!this.retainRetry(retained)) return false;
        this.wokenOrderedRetries.remove(retained);
        this.materialWaiting.remove(retained);
        this.retryAfter.put(retained, retryTick);
        return true;
    }

    private boolean retainRetry(BlockPos pos) {
        BlockPos retained = pos.immutable();
        if (this.retryTargets.contains(retained)) return true;
        Item material = Boolean.FALSE.equals(this.sortedMode) ? null : this.sortedTargets.retryMaterial(retained);
        if (material == Items.AIR) return false;
        this.retryTargets.add(retained);
        if (material == null) {
            this.orderedRetries.add(retained);
            // This round already visited the device in order. Only an unseen barrier can invalidate its tail.
            if (!this.readyRoundKeys.contains(retained.asLong())) {
                if (retained.equals(this.visitedWarmTarget)) this.refreshRetryOrder = true;
                else this.sortedTargets.noteBarrier(retained);
            }
        }
        else this.ordinaryRetries.add(retained);
        return true;
    }

    private void promoteReadyMaterials(long now) {
        var entries = this.ordinaryRetries.iterator();
        while (entries.hasNext()) {
            BlockPos pos = entries.next();
            if (this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) > now || pos.equals(this.preparedTarget)
                    || pos.equals(this.withdrawalTarget) || pos.equals(this.handSwitchTarget)) continue;
            if (this.sortedTargets.offerReadyMaterial(pos)) {
                entries.remove();
                this.retryTargets.remove(pos);
                this.readyRoundKeys.remove(pos.asLong());
            }
        }
    }

    public void waitForMaterial(BlockPos pos, long now, boolean submissionPending) {
        this.waitForMaterial(pos, now, submissionPending, null);
    }

    public void waitForEmptyHand(BlockPos pos, long now) {
        if (this.retainUntil(pos, now + 20L)) this.materialWaiting.put(pos.immutable(), EMPTY_HAND);
    }

    public void waitForMaterial(BlockPos pos, long now, boolean submissionPending, Item[] alternatives) {
        this.waitForMaterial(pos, now, submissionPending, alternatives, false);
    }

    public void waitForMaterial(BlockPos pos, long now, boolean submissionPending, Item[] alternatives,
                                boolean queuedWithoutLease) {
        if (!this.retainUntil(pos, now + (submissionPending ? 1L : 20L))) return;
        this.materialWaiting.put(pos.immutable(), alternatives);
        if (!submissionPending && !queuedWithoutLease) this.sortedTargets.markMissing(alternatives);
        if ((submissionPending || queuedWithoutLease) && alternatives != null && alternatives.length > 0) {
            this.withdrawalTarget = pos.immutable();
            this.withdrawalItems = alternatives;
        }
    }

    public void waitForHandSwitch(BlockPos pos, long now, long receipt) {
        if (!this.retainUntil(pos, now + 1L)) return;
        this.handSwitchTarget = pos.immutable();
        this.handSwitchReceipt = receipt;
        this.handSwitchTick = now;
    }

    public boolean hasPendingHandSwitch() { return this.handSwitchTarget != null; }

    public void resumeHandSwitch(long now, LongPredicate receiptMatches) {
        if (this.handSwitchTarget == null || now == this.handSwitchTick) return;
        // Only the consumer of this successful swap gets the first attempt at the new hand.
        // A correction or a later swap leaves its position in the ordinary retry queue.
        if (receiptMatches.test(this.handSwitchReceipt)) this.preparedTarget = this.handSwitchTarget;
        this.handSwitchTarget = null;
    }

    public void wakeMaterials(Predicate<Item[]> gained) {
        if (this.withdrawalItems != null && gained.test(this.withdrawalItems)) this.preparedTarget = this.withdrawalTarget;
        this.wakeMaterialWaits(gained);
    }

    public boolean needsMaterial(Item item) {
        if (this.withdrawalItems != null) {
            for (Item accepted : this.withdrawalItems) if (accepted == item) return true;
        }
        return false;
    }

    public void updateMovement(MovingPrintWindow window) {
        this.sortedTargets.updateMovement(window);
    }

    public List<Item> upcomingOrdinaryMaterials(BiPredicate<BlockPos, Item> eligible) {
        var origin = this.withdrawalTarget;
        if (origin == null || !this.ordinaryRetries.contains(origin) || !this.orderedRetries.isEmpty()) return List.of();
        return this.sortedTargets.upcomingOrdinaryMaterials((pos, item) -> pos.getY() == origin.getY()
                && !this.retryTargets.contains(pos) && eligible.test(pos, item));
    }

    /** The live origin of an existing withdrawal is independent of the batching fences. */
    public BlockPos withdrawalFor(Item item) {
        return this.withdrawalTarget != null && this.needsMaterial(item)
                && (this.withdrawalItems.length == 1 || this.ordinaryRetries.contains(this.withdrawalTarget))
                ? this.withdrawalTarget : null;
    }

    public Item ordinarySupplyRequest() {
        return this.orderedRetries.isEmpty() && this.sortedTargets.allowsLocalMaterials() ? this.activeOrdinarySupplyRequest() : null;
    }

    public Item activeOrdinarySupplyRequest() {
        if (this.withdrawalItems == null || this.withdrawalItems.length != 1) return null;
        return this.ordinaryRetries.contains(this.withdrawalTarget) ? this.withdrawalItems[0] : null;
    }

    private void forgetPreparation(BlockPos pos) {
        if (pos.equals(this.preparedTarget)) this.preparedTarget = null;
        if (pos.equals(this.handSwitchTarget)) this.handSwitchTarget = null;
        if (!pos.equals(this.withdrawalTarget)) return;
        this.withdrawalTarget = null;
        this.withdrawalItems = null;
    }

    /** A warehouse stock update can wake a retry without delivering anything to the player. */
    public void wakeMaterialWaits(Predicate<Item[]> gained) {
        this.sortedTargets.wakeMaterials(gained);
        this.releaseMaterialWaits(items -> items != EMPTY_HAND && gained.test(items));
    }

    public void wakeForInventorySpace(@Nullable Predicate<Item[]> boxed) {
        if (boxed != null) this.sortedTargets.wakeMaterials(boxed);
        this.releaseMaterialWaits(items -> items == EMPTY_HAND || boxed != null && boxed.test(items));
    }

    private void releaseMaterialWaits(Predicate<Item[]> ready) {
        this.materialWaiting.entrySet().removeIf(entry -> {
            if (!ready.test(entry.getValue())) return false;
            this.retryAfter.remove(entry.getKey());
            if (!this.wakeOrderedRetry(entry.getKey()) && entry.getValue() == EMPTY_HAND) {
                this.refreshRetryOrder = true;
            }
            return true;
        });
    }

    /** Local world changes wake timed conditions; material waits require an inventory gain. */
    public void wake(BlockPos pos) {
        this.wakeTimed(pos);
        for (Direction direction : Direction.values()) this.wakeTimed(pos.relative(direction));
    }

    private void wakeTimed(BlockPos pos) {
        Long deadline = this.retryAfter.get(pos);
        if (deadline != null && !this.materialWaiting.containsKey(pos)) {
            this.retryAfter.remove(pos);
            this.wakeOrderedRetry(pos);
        }
    }

    public boolean acceptScanCandidate(BlockPos pos) {
        return !this.retryTargets.contains(pos);
    }

    public void removeRetry(BlockPos pos) {
        this.retryTargets.remove(pos);
    }

    public void retainOutsideReach(BlockPos pos) {
        this.sortedTargets.retainOutsideReach(pos);
    }

    /** An unopened withdrawal has no incoming item to wake this target when the player walks back. */
    public void releaseUnopenedWithdrawal(BlockPos pos) {
        if (this.retryTargets.remove(pos)) this.reofferEvictedTarget(pos);
    }

    public void retainWithin(List<PrinterBox> sourceBoxes, Predicate<BlockPos> permitted) {
        // Ready candidates may be consumed before this tick's source refill runs.
        if (Boolean.TRUE.equals(this.sortedMode) && this.sortedTargets.pendingTargetCount() > 0) {
            this.sortedTargets.updateSourceBoxes(sourceBoxes);
            this.sortedTargets.updateBarrierReach(permitted);
        }
        // Use the same tick's reach and selection for both cold discovery and background refill.
        this.sortedCandidateFilter = permitted.and(this::acceptScanCandidate);
        this.retryTargets.removeIf(pos -> !permitted.test(pos)
                || sourceBoxes.stream().noneMatch(box -> box.contains(pos)));
    }

    public Iterable<BlockPos> sortedPositions(List<PrinterBox> boxes, ClientLevel level,
                                               WorldSchematic schematic, LocalPlayer player, int guardLimit) {
        return this.sortedTargets.iterable(boxes, level, schematic, player, guardLimit,
                false, this.sortedCandidateFilter);
    }

    public void replenishSortedPositions(List<PrinterBox> boxes, ClientLevel level,
                                         WorldSchematic schematic, LocalPlayer player, int guardLimit) {
        this.sortedTargets.iterable(boxes, level, schematic, player, guardLimit,
                true, this.sortedCandidateFilter);
    }

    public void onResult(BlockPos pos, PrintPlacementResult result, boolean multiStage) {
        boolean restored = this.sortedTargets.finishDelivery(pos, !multiStage && result.shouldRetryTarget());
        if (multiStage) return;
        this.retryAfter.remove(pos);
        this.materialWaiting.remove(pos);
        if (restored) {
            this.retryTargets.remove(pos);
            return;
        }
        if (result.taskEvent() == PrintPlacementResult.TaskEvent.SUCCESS) {
            this.retryTargets.remove(pos);
            this.sortedTargets.remove(pos);
        } else if (result.shouldRetryTarget()) {
            this.retainRetry(pos);
            this.sortedTargets.finishDelivery(pos, false);
        } else {
            this.retryTargets.remove(pos);
        }
    }

    public void onDeferredCancelled(BlockPos pos) {
        if (pos == null) return;
        this.retryAfter.remove(pos);
        this.materialWaiting.remove(pos);
        this.retainRetry(pos);
        this.refreshRetryOrder = true;
    }
}
