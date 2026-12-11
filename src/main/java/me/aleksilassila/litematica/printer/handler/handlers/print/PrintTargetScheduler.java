package me.aleksilassila.litematica.printer.handler.handlers.print;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.handler.scan.StableCandidateMerge;
import me.aleksilassila.litematica.printer.handler.scan.BoundedTargetSet;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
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
import net.minecraft.core.Direction;
import java.util.function.Predicate;
import java.util.function.LongPredicate;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import org.jetbrains.annotations.Nullable;

/** Owns ordinary print candidates and short-lived retries; workflow stages live elsewhere. */
public final class PrintTargetScheduler {
    private static final Item[] EMPTY_HAND = {Items.AIR};
    final SortedSchematicTargetQueue sortedTargets;
    private final Runnable resetScanSources;
    private Predicate<BlockPos> sortedCandidateFilter = this::acceptScanCandidate;
    final Map<BlockPos, Long> retryAfter = new HashMap<>();
    final Map<BlockPos, Item[]> materialWaiting = new HashMap<>();
    private final PrintDispatchRound dispatch = new PrintDispatchRound(this);
    private final Set<BlockPos> ordinaryRetries = new HashSet<>();
    final Set<BlockPos> orderedRetries = new HashSet<>();
    // The inventory coordinator serializes withdrawals. Keep its consumer across scan rounds
    // so another candidate cannot replace the newly delivered stack before its first use.
    private BlockPos withdrawalTarget;
    private Item[] withdrawalItems;
    BlockPos preparedTarget;
    private BlockPos handSwitchTarget;
    private long handSwitchReceipt;
    private long handSwitchTick;
    final Set<BlockPos> retryTargets = new BoundedTargetSet(BoundedTargetSet.DEFAULT_CAPACITY,
            pos -> {
                this.retryAfter.remove(pos);
                this.materialWaiting.remove(pos);
                this.ordinaryRetries.remove(pos);
                this.orderedRetries.remove(pos);
                this.dispatch.clearWakeup(pos);
                this.forgetPreparation(pos);
            }, this::reofferEvictedTarget);
    Boolean sortedMode;
    long generation;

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
        this.dispatch.clearReadyRound();
        this.retryTargets.clear();
        this.sortedTargets.clear();
        this.resetScanSources.run();
    }

    public void clear() {
        this.generation++;
        this.dispatch.clearReadyRound();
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
        return this.dispatch.peekReadyTarget(now, eligible);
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
        return this.dispatch.readyOrdinaryTargets(now, continuation, preparedHandConflicted, consumeContinuationPriority);
    }

    public void deferUntil(BlockPos pos, long retryTick) {
        this.retainUntil(pos, retryTick);
    }

    private boolean retainUntil(BlockPos pos, long retryTick) {
        BlockPos retained = pos.immutable();
        this.forgetPreparation(retained);
        if (!this.retainRetry(retained)) return false;
        this.dispatch.clearWakeup(retained);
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
            this.dispatch.noteOrderedRetry(retained);
        } else this.ordinaryRetries.add(retained);
        return true;
    }

    void promoteReadyMaterials(long now) {
        var entries = this.ordinaryRetries.iterator();
        while (entries.hasNext()) {
            BlockPos pos = entries.next();
            if (this.retryAfter.getOrDefault(pos, Long.MIN_VALUE) > now || pos.equals(this.preparedTarget)
                    || pos.equals(this.withdrawalTarget) || pos.equals(this.handSwitchTarget)) continue;
            if (this.sortedTargets.offerReadyMaterial(pos)) {
                entries.remove();
                this.retryTargets.remove(pos);
                this.dispatch.removeReadyTarget(pos);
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

    void forgetPreparation(BlockPos pos) {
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
            if (!this.dispatch.wakeOrderedRetry(entry.getKey()) && entry.getValue() == EMPTY_HAND) {
                this.dispatch.requestRetryOrderRefresh();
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
            this.dispatch.wakeOrderedRetry(pos);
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
        this.dispatch.requestRetryOrderRefresh();
    }
}
