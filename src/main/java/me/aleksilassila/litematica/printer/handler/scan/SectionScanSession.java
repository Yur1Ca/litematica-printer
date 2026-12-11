package me.aleksilassila.litematica.printer.handler.scan;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason;
import me.aleksilassila.litematica.printer.core.scan.ScanGeneration;
import me.aleksilassila.litematica.printer.core.scan.ScanHandle;
import me.aleksilassila.litematica.printer.core.scan.ScanOrderShadow;
import me.aleksilassila.litematica.printer.core.scan.ConstructionOrder;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.List;
import java.util.PriorityQueue;
import java.util.LinkedHashSet;
import java.util.Iterator;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.LongSupplier;

/**
 * Owns resumable construction work and section repair for one scan owner.
 *
 * <p>The cache decides when a session may run and how much time it receives. This class only
 * owns traversal progress, invalidated positions and live world/schematic classification.</p>
 */
final class SectionScanSession {
    static final int BUDGET_CHECK_INTERVAL = 8;
    static final int MAX_DIRTY_POSITIONS = 16_384;
    private static final Direction[] DIRECTIONS = Direction.values();

    final ScanIntent intent;
    final ScanMetricsAccumulator metrics;
    ScanRegion region;
    List<PrinterBox> sourceBoxes;
    PositionCursor distanceCursor;
    private final RuntimeEpoch epoch;
    private final LongSupplier snapshotRevision;
    private final LongSupplier generationSequence;
    final SchematicBlockIndex schematicIndex;
    final ScanOrderShadow shadow;
    final SchematicPositionQuery printCandidates;
    final SectionSnapshotStore snapshots;
    final ConstructionOrder constructionOrder;
    private long eligibilityRevision = Long.MIN_VALUE;
    long nextRepairTick = Long.MAX_VALUE;
    SectionCoverageCursor repairCoverage;
    final BlockPos.MutableBlockPos repairPosition = new BlockPos.MutableBlockPos();
    List<PrinterBox> repairBoxes;
    boolean cursorPrepared;
    final LongSet offeredDirtyPositions = new DirtyPositionKeys();
    private final LinkedHashSet<BlockPos> pendingReoffers = new LinkedHashSet<>();
    private long deliveryGeneration;
    boolean deferredDirtyRescan;
    final BlockPos.MutableBlockPos cursorPosition = new BlockPos.MutableBlockPos();
    long sourceRevision;
    long cursorRevision;
    long exhaustedUntilTick = Long.MIN_VALUE;
    final PriorityQueue<ScanDirtyPosition> dirtyPositions;
    final LongSet dirtyPositionKeys = new DirtyPositionKeys();
    boolean paused;
    private boolean closed;
    ScanHandle scanHandle;
    final BlockPos.MutableBlockPos liveMutable = new BlockPos.MutableBlockPos();
    int lastChunkX = Integer.MIN_VALUE;
    int lastChunkZ = Integer.MIN_VALUE;
    boolean lastChunkLoaded;
    final ChunkCandidateCache chunkCandidateCache = new ChunkCandidateCache();
    final ChunkRechecks chunkRechecks = new ChunkRechecks();
    private BlockPos prefetchedDelivery;

    SectionScanSession(
            ScanRegion region,
            List<PrinterBox> sourceBoxes,
            ScanIntent intent,
            ScanMetricsAccumulator metrics,
            RuntimeEpoch epoch,
            LongSupplier snapshotRevision,
            LongSupplier generationSequence,
            SchematicBlockIndex schematicIndex
    ) {
        this(region, sourceBoxes, intent, metrics, epoch, snapshotRevision, generationSequence, schematicIndex, null);
    }

    SectionScanSession(ScanRegion region, List<PrinterBox> sourceBoxes, ScanIntent intent,
                       ScanMetricsAccumulator metrics, RuntimeEpoch epoch, LongSupplier snapshotRevision,
                       LongSupplier generationSequence, SchematicBlockIndex schematicIndex, ScanOrderShadow shadow) {
        this(region, sourceBoxes, intent, metrics, epoch, snapshotRevision, generationSequence,
                schematicIndex, shadow, schematicIndex);
    }

    SectionScanSession(ScanRegion region, List<PrinterBox> sourceBoxes, ScanIntent intent,
                       ScanMetricsAccumulator metrics, RuntimeEpoch epoch, LongSupplier snapshotRevision,
                       LongSupplier generationSequence, SchematicBlockIndex schematicIndex, ScanOrderShadow shadow,
                       SchematicPositionQuery printCandidates) {
        this(region, sourceBoxes, intent, metrics, epoch, snapshotRevision, generationSequence,
                schematicIndex, shadow, printCandidates, null, null);
    }

    SectionScanSession(ScanRegion region, List<PrinterBox> sourceBoxes, ScanIntent intent,
                        ScanMetricsAccumulator metrics, RuntimeEpoch epoch, LongSupplier snapshotRevision,
                        LongSupplier generationSequence, SchematicBlockIndex schematicIndex, ScanOrderShadow shadow,
                        SchematicPositionQuery printCandidates, SectionSnapshotStore snapshots,
                        ConstructionOrder constructionOrder) {
        this.region = region;
        this.sourceBoxes = List.copyOf(sourceBoxes);
        this.intent = intent;
        this.metrics = metrics;
        this.epoch = epoch;
        this.snapshotRevision = snapshotRevision;
        this.generationSequence = generationSequence;
        this.schematicIndex = schematicIndex;
        this.shadow = shadow;
        this.printCandidates = printCandidates;
        this.snapshots = snapshots;
        this.constructionOrder = constructionOrder;
        if (snapshots != null) this.repairCoverage = new SectionCoverageCursor(this.sourceBoxes);
        this.dirtyPositions = snapshots == null ? new PriorityQueue<>()
                : new PriorityQueue<>((first, second) -> constructionOrder.compare(
                        first.pos().asLong(), second.pos().asLong()));
        this.scanHandle = this.createScanHandle();
        this.distanceCursor = SectionScanPass.createDistanceCursor(this);
    }

    SectionScanSession(
            ScanRegion region,
            List<PrinterBox> sourceBoxes,
            ScanIntent intent,
            ScanMetricsAccumulator metrics
    ) {
        this(region, sourceBoxes, intent, metrics, RuntimeEpoch.INITIAL, () -> 0L, () -> 0L, null);
    }

    boolean isFor(ScanIntent intent) {
        return this.intent == intent;
    }

    boolean canReuse(ScanRegion region) {
        return this.snapshots != null || this.region.sameSectionWindow(region)
                && this.region.maxDistanceBand() == region.maxDistanceBand();
    }

    void updateScope(ScanRegion region, List<PrinterBox> sourceBoxes, long eligibilityRevision) {
        boolean boxesChanged = !this.sourceBoxes.equals(sourceBoxes);
        boolean centerChanged = this.region.centerX() != region.centerX()
                || this.region.centerY() != region.centerY() || this.region.centerZ() != region.centerZ();
        boolean bandChanged = this.region.maxDistanceBand() != region.maxDistanceBand();
        boolean windowChanged = !this.region.sameSectionWindow(region);
        boolean eligibilityChanged = this.eligibilityRevision != Long.MIN_VALUE
                && this.eligibilityRevision != eligibilityRevision;
        this.region = region;
        this.eligibilityRevision = eligibilityRevision;
        if (boxesChanged) {
            this.sourceBoxes = List.copyOf(sourceBoxes);
            this.pendingReoffers.removeIf(pos -> !ScanGeometry.containsAny(this.sourceBoxes, pos));
            if (this.snapshots != null) this.repairCoverage = new SectionCoverageCursor(this.sourceBoxes);
        }
        // Update reach and geometry together before waking a sleeping cursor. Otherwise the same
        // movement can immediately stale the cursor we just created for the new window.
        if (boxesChanged || windowChanged || this.snapshots != null && (centerChanged || bandChanged || eligibilityChanged)) {
            this.sourceRevision++;
        }
        if (this.snapshots != null && this.cursorRevision != this.sourceRevision
                && (this.exhaustedUntilTick == Long.MAX_VALUE
                    || boxesChanged && this.distanceCursor instanceof ConstructionPositionCursor cursor
                        && (!this.cursorPrepared || !ScanGeometry.containsAny(this.sourceBoxes, this.cursorPosition))
                        && !cursor.mayOverlap(this.sourceBoxes))) {
            // The old traversal may only intersect in already visited coordinates.
            this.resetProgress();
        }
        // An active cursor with work in this window finishes before replacing its traversal.
    }

    boolean canScan(long tickTime) {
        if (this.snapshots != null) this.paused = false;
        if (this.closed) {
            return false;
        }
        if (this.exhaustedUntilTick == Long.MIN_VALUE) {
            return true;
        }
        if (this.snapshots != null && this.exhaustedUntilTick == Long.MAX_VALUE) {
            if (tickTime >= this.nextRepairTick && SectionScanPass.startRepair(this, tickTime)) return true;
            // Reoffers belong to a new delivery iterator, never to the one that evicted them.
            if (!this.pendingReoffers.isEmpty()) this.paused = true;
            return false;
        }
        if (tickTime < this.exhaustedUntilTick) {
            return false;
        }
        this.resetProgress();
        return true;
    }

    private void resetProgress() {
        this.recordReason(Reason.PASS_RESTART);
        this.chunkRechecks.resetPass();
        this.repairBoxes = null;
        SectionScanPass.rebuildDistanceCursor(this);
        this.dirtyPositions.clear();
        this.dirtyPositionKeys.clear();
    }

    void recordReason(Reason reason) { this.metrics.timing.count(this.metrics.owner, reason, 1); }

    boolean hasPendingSource(long tickTime) {
        if (this.snapshots != null) {
            if (this.closed) return false;
            if (!this.pendingReoffers.isEmpty()) return true;
            if (this.exhaustedUntilTick == Long.MAX_VALUE) {
                return tickTime >= this.nextRepairTick;
            }
            return this.cursorRevision != this.sourceRevision || this.deferredDirtyRescan || this.cursorPrepared
                    || !this.dirtyPositions.isEmpty() || !this.distanceCursor.isComplete();
        }
        return this.canScan(tickTime)
                && (this.cursorRevision != this.sourceRevision
                || !this.dirtyPositions.isEmpty() || !this.distanceCursor.isComplete());
    }

    boolean wasPaused() {
        return this.paused;
    }

    boolean belongsTo(RuntimeEpoch epoch) {
        return !this.closed && this.epoch.equals(epoch) && this.scanHandle.accepts(this.scanHandle.generation());
    }

    long sourceRevision() { return this.sourceRevision; }

    boolean contains(BlockPos pos) {
        return ScanGeometry.containsAny(this.sourceBoxes, pos);
    }

    boolean intersectsChunkAndNeighbors(int chunkX, int chunkZ) {
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        int maxX = minX + 15;
        int maxZ = minZ + 15;
        for (PrinterBox box : this.sourceBoxes) {
            boolean overlapsX = box.minX <= maxX && box.maxX >= minX;
            boolean overlapsZ = box.minZ <= maxZ && box.maxZ >= minZ;
            if ((overlapsX && box.minZ <= maxZ + 1 && box.maxZ >= minZ - 1)
                    || (overlapsZ && box.minX <= maxX + 1 && box.maxX >= minX - 1)) {
                return true;
            }
        }
        return false;
    }

    void invalidate(BlockPos pos) {
        this.chunkCandidateCache.invalidate(
                ScanGeometry.sectionCoord(pos.getX()),
                ScanGeometry.sectionCoord(pos.getZ())
        );
        if (this.lastChunkX == ScanGeometry.sectionCoord(pos.getX())
                && this.lastChunkZ == ScanGeometry.sectionCoord(pos.getZ())) this.lastChunkX = Integer.MIN_VALUE;
        this.addDirtyPosition(pos);
        if (this.intent == ScanIntent.FILL
                || this.intent == ScanIntent.PRINT
                || this.intent == ScanIntent.FLUID
                || this.intent == ScanIntent.BEDROCK) {
            // Support, fluid drainage and bedrock-machine exposure are neighbor-dependent.
            // Revisit exactly the six affected targets rather than restarting the selection.
            for (Direction direction : DIRECTIONS) {
                this.addDirtyPosition(pos.relative(direction));
            }
        }
        this.paused = false;
    }

    boolean refreshChunk(int chunkX, int chunkZ) {
        if (!(distanceCursor instanceof ConstructionPositionCursor cursor)) return false;
        chunkCandidateCache.invalidate(chunkX, chunkZ);
        lastChunkX = Integer.MIN_VALUE;
        long previous = chunkRechecks.version();
        if (chunkRechecks.record(chunkX, chunkZ, sourceBoxes, cursor) && cursorPrepared) {
            cursor.addBox(new PrinterBox(cursorPosition));
            cursorPrepared = false;
        }
        if (prefetchedDelivery != null && chunkRechecks.current(prefetchedDelivery, previous)) {
            // hasNext advanced the cursor but the consumer never received this unaffected position.
            this.reoffer(prefetchedDelivery);
        }
        prefetchedDelivery = null;
        exhaustedUntilTick = Long.MIN_VALUE;
        paused = false;
        return true;
    }

    void prefetch(BlockPos pos) { prefetchedDelivery = pos; }

    /** Stages unowned deliveries beyond the current iterator's duplicate-suppression lifetime. */
    void reoffer(BlockPos pos) {
        if (this.closed || pos == null || !ScanGeometry.containsAny(this.sourceBoxes, pos)) return;
        if (this.pendingReoffers.size() < MAX_DIRTY_POSITIONS) {
            this.pendingReoffers.add(pos.immutable());
        } else if (!this.pendingReoffers.contains(pos)) {
            // Invalidate this delivery stream so overflow recovery starts in another iterator.
            // A finite full follow-up covers the unretained key without invalidating facts.
            this.sourceRevision++;
            this.deferredDirtyRescan = true;
            this.exhaustedUntilTick = Long.MIN_VALUE;
        }
        this.paused = false;
    }

    long beginDeliveryIterator() {
        if (prefetchedDelivery != null) this.reoffer(prefetchedDelivery);
        prefetchedDelivery = null;
        int remaining = Configs.Core.WORK_PER_TICK.getIntegerValue();
        for (Iterator<BlockPos> iterator = this.pendingReoffers.iterator(); remaining > 0 && iterator.hasNext(); remaining--) {
            BlockPos pos = iterator.next();
            iterator.remove();
            // An explicit ownership release starts a new delivery lifetime. Unlike a repeated
            // world notification, it must not wait for the unscanned tail of this pass.
            this.offeredDirtyPositions.remove(ScanCache.key(pos));
            this.addDirtyPosition(pos, true);
        }
        return ++this.deliveryGeneration;
    }

    boolean acceptsDeliveryIterator(long generation) { return this.deliveryGeneration == generation; }

    private void addDirtyPosition(BlockPos pos) {
        this.addDirtyPosition(pos, false);
    }

    private void addDirtyPosition(BlockPos pos, boolean releasedDelivery) {
        if (pos == null || !ScanGeometry.containsAny(this.sourceBoxes, pos)) {
            return;
        }
        this.exhaustedUntilTick = Long.MIN_VALUE;
        long key = ScanCache.key(pos);
        if (!releasedDelivery && this.snapshots != null && (this.offeredDirtyPositions.contains(key)
                || this.offeredDirtyPositions.size() >= MAX_DIRTY_POSITIONS)) {
            // Repeated notifications invalidate shared facts immediately, but may only
            // offer this position again after the finite current pass advances to its end.
            this.deferredDirtyRescan = true;
            return;
        }
        if (this.snapshots != null && this.dirtyPositionKeys.size() >= MAX_DIRTY_POSITIONS
                && !this.dirtyPositionKeys.contains(key)) {
            // A burst becomes one resumable coverage revision; shared facts were invalidated
            // by the event router, so dropping individual offers cannot mark them complete.
            this.dirtyPositions.clear();
            this.dirtyPositionKeys.clear();
            this.sourceRevision++;
        }
        if (this.dirtyPositionKeys.add(key)) {
            this.dirtyPositions.add(new ScanDirtyPosition(
                    pos.immutable(),
                    ScanGeometry.distanceSqr(pos, this.region.centerX(), this.region.centerY(), this.region.centerZ())
            ));
        }
    }

    Candidate next(
            WorldObservationPort observation,
            long tickTime,
            BooleanSupplier shouldPause,
            Predicate<BlockPos> preFilter,
            boolean unbounded
    ) {
        return this.next(observation, tickTime, shouldPause, preFilter, unbounded, () -> true);
    }

    Candidate next(
            WorldObservationPort observation,
            long tickTime,
            BooleanSupplier shouldPause,
            Predicate<BlockPos> preFilter,
            boolean unbounded,
            BooleanSupplier tryAdvance
    ) {
        this.paused = false;
        if (!this.canScan(tickTime)) {
            return null;
        }
        return SectionScanPass.nextByPlayerDistance(this, observation, tickTime, shouldPause, preFilter, unbounded, tryAdvance);
    }

    BlockPos peekPosition() {
        if (this.closed || !this.pendingReoffers.isEmpty()) return null;
        BlockPos next = this.cursorPrepared ? this.cursorPosition.immutable() : this.distanceCursor.peekPosition();
        ScanDirtyPosition dirty = this.dirtyPositions.peek();
        if (dirty != null && (next == null
                || this.constructionOrder.compare(dirty.pos().asLong(), next.asLong()) <= 0)) {
            next = dirty.pos();
        }
        return next != null && this.contains(next) ? next.immutable() : null;
    }

    void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.scanHandle.close();
        this.distanceCursor.close();
        this.dirtyPositions.clear();
        this.dirtyPositionKeys.clear();
        this.offeredDirtyPositions.clear();
        this.pendingReoffers.clear();
        this.deferredDirtyRescan = false;
        this.chunkCandidateCache.clear();
    }

    ScanHandle createScanHandle() {
        return new ScanHandle(new ScanGeneration(
                this.epoch,
                this.sourceRevision,
                this.snapshotRevision.getAsLong(),
                this.generationSequence.getAsLong()
        ));
    }

    record Candidate(BlockPos pos, byte flags) {
        boolean acceptedByFlags(ScanIntent intent) {
            return intent.acceptsByFlags(this.flags);
        }
    }

    /** Reuse the active burst's table; release its peak capacity on pass reset or close. */
    private static final class DirtyPositionKeys extends LongOpenHashSet {
        @Override
        protected void rehash(int newSize) {
            // Removing a batch must not shrink the table that the next update batch will grow again.
            if (newSize > this.n) super.rehash(newSize);
        }

        @Override
        public void clear() {
            super.clear();
            if (this.n > this.minN) super.rehash(this.minN);
        }
    }
}
