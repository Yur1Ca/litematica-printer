package me.aleksilassila.litematica.printer.handler.scan;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Comparator;
import java.util.function.Predicate;

public final class ScanCache {
    private final ScanSessionStore sessions;
    private final RuntimeTiming timing;
    private final DirtyRegionTracker dirtyRegions;
    private LocalBlockChanges localChanges;
    private final ScanBudget budget = new ScanBudget();
    private final SectionSnapshotStore snapshots = new SectionSnapshotStore();
    private final LocalSchematicTracker schematicSource = new LocalSchematicTracker();
    private final me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment fluidContainment = new me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment();

    public me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment fluidContainment() { return fluidContainment; }

    private Object levelIdentity;
    private Object schematicIdentity;
    private RuntimeEpoch runtimeEpoch = RuntimeEpoch.INITIAL;
    private long snapshotRevision;
    private long printSourceRevision;
    private long generationSequence;
    private long worldTickTime = Long.MIN_VALUE;
    private long tickTime = Long.MIN_VALUE;

    public ScanCache() {
        this(new DirtyRegionTracker());
    }

    public ScanCache(DirtyRegionTracker dirtyRegions) {
        this(dirtyRegions, RuntimeTiming.disabled());
    }

    public ScanCache(RuntimeTiming timing) {
        this(new DirtyRegionTracker(), timing);
    }

    private ScanCache(DirtyRegionTracker dirtyRegions, RuntimeTiming timing) {
        this.dirtyRegions = dirtyRegions;
        this.timing = timing;
        this.sessions = new ScanSessionStore(timing, this.snapshots);
    }

    public RuntimeTiming timing() { return this.timing; }

    public void clear() {
        this.fluidContainment.clear();
        this.sessions.close();
        this.sessions.clearMetrics();
        this.schematicSource.clear();
        this.levelIdentity = null;
        this.schematicIdentity = null;
        this.snapshotRevision = 0L;
        this.printSourceRevision++;
        this.worldTickTime = Long.MIN_VALUE;
        this.tickTime = Long.MIN_VALUE;
        this.budget.reset();
        this.snapshots.clear();
        this.dirtyRegions.clear();
        if (this.localChanges != null) this.localChanges.clear();
    }

    public record ScanMetrics(
            long scanNanos,
            int scannedBlocks,
            int scannedSections,
            int sourceCandidates,
            int acceptedTargets,
            int budgetPauses,
            int completedPasses
    ) {
        private static final ScanMetrics EMPTY = new ScanMetrics(0L, 0, 0, 0, 0, 0, 0);

        static ScanMetrics empty() {
            return EMPTY;
        }

        public boolean hasActivity() {
            return this.scanNanos > 0L
                    || this.scannedBlocks > 0
                    || this.scannedSections > 0
                    || this.sourceCandidates > 0
                    || this.acceptedTargets > 0
                    || this.budgetPauses > 0
                    || this.completedPasses > 0;
        }
    }

    public static long key(BlockPos pos) {
        return key(pos.getX(), pos.getY(), pos.getZ());
    }

    public static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38
                | ((long) z & 0x3FFFFFFL) << 12
                | ((long) y & 0xFFFL);
    }

    public void beginTick(ClientLevel level, WorldSchematic schematic, long worldTickTime, RuntimeEpoch epoch) {
        boolean scopeChanged = !this.runtimeEpoch.equals(epoch) || this.levelIdentity != level
                || this.schematicIdentity != schematic;
        if (!scopeChanged && this.worldTickTime == worldTickTime) return;
        if (scopeChanged) {
            this.fluidContainment.clear();
            this.sessions.close();
            this.sessions.clearMetrics();
            this.schematicSource.clear();
            this.dirtyRegions.clear();
            if (this.localChanges != null) this.localChanges.clear();
            this.levelIdentity = level;
            this.schematicIdentity = schematic;
            this.runtimeEpoch = epoch;
            this.snapshotRevision++;
            this.printSourceRevision++;
            this.snapshots.clear();
            this.budget.reset();
        }
        // A server time correction is one more scan tick in the same world, not a new pass.
        this.tickTime = scopeChanged || this.worldTickTime == Long.MIN_VALUE ? worldTickTime
                : this.tickTime + (worldTickTime > this.worldTickTime ? worldTickTime - this.worldTickTime : 1L);
        this.worldTickTime = worldTickTime;
        this.sessions.resetMetrics();
        this.sessions.collectComparisons();
        this.budget.beginTick(this.tickTime);
    }

    public ScanMetrics metricsFor(String ownerKey) {
        return this.sessions.metricsFor(normalizeMetricsOwnerKey(ownerKey));
    }

    public void invalidate(BlockPos pos) {
        if (pos == null) {
            return;
        }
        this.snapshotRevision++;
        this.fluidContainment.invalidate(pos);
        this.snapshots.invalidateWorld(pos);
        this.dirtyRegions.markDirty(pos);
        if (this.localChanges != null) this.localChanges.block(pos);
        this.sessions.invalidate(pos);
    }

    public void invalidateChunk(int chunkX, int chunkZ, int minY, int maxY) {
        if (minY > maxY) {
            return;
        }
        this.snapshotRevision++;
        this.fluidContainment.invalidateChunk(chunkX, chunkZ);
        this.snapshots.invalidateChunk(chunkX, chunkZ, minY, maxY);
        this.dirtyRegions.markChunkDirty(chunkX, chunkZ, minY, maxY);
        if (this.localChanges != null) this.localChanges.chunk(chunkX, chunkZ);
        this.sessions.invalidateChunk(chunkX, chunkZ);
    }

    LocalBlockChanges localChanges() {
        if (this.localChanges == null) this.localChanges = new LocalBlockChanges();
        return this.localChanges;
    }

    public long dirtyVersion() {
        return this.dirtyRegions.currentVersion();
    }

    public long printSourceRevision() {
        return this.printSourceRevision;
    }

    public DirtyRegionTracker.DirtySnapshot dirtySnapshotAfter(long lastSeenVersion, @Nullable PrinterBox bounds) {
        return this.dirtyRegions.snapshotAfter(lastSeenVersion, bounds);
    }

    long reusableVersion(long lastSeenVersion, PrinterBox bounds) {
        return this.dirtyRegions.reusableVersion(lastSeenVersion, bounds);
    }

    public void resetOwner(String ownerKey) {
        if (ownerKey == null || ownerKey.isBlank()) {
            return;
        }
        this.sessions.resetOwner(ownerKey);
    }

    public void reoffer(String ownerKey, BlockPos pos) {
        if (ownerKey == null || ownerKey.isBlank() || pos == null) return;
        this.sessions.reoffer(ownerKey, pos);
    }

    public BlockPos peekPosition(String ownerKey) { return this.sessions.peekPosition(ownerKey); }

    public Comparator<BlockPos> targetComparator(String ownerKey) {
        var order = this.sessions.orderFor(ownerKey);
        return (first, second) -> order.compare(first.asLong(), second.asLong());
    }

    public ScanWorkSlice openWorkSlice(String ownerKey) {
        String metricsOwner = normalizeMetricsOwnerKey(ownerKey);
        return this.budget.openSlice(this.sessions.metrics(metricsOwner));
    }

    Predicate<BlockPos> budgetClassification(String ownerKey, Predicate<BlockPos> classify) {
        String owner = normalizeMetricsOwnerKey(ownerKey);
        var metrics = this.sessions.metrics(owner);
        return pos -> {
            long start = this.budget.start();
            try { return classify.test(pos); }
            finally { this.budget.record(metrics, start); }
        };
    }

    public Iterable<BlockPos> rawIterable(
            String ownerKey,
            PrinterBox sourceBox,
            LocalPlayer player,
            int scanGuardLimit,
            Predicate<BlockPos> preFilter
    ) {
        return this.iterable(ownerKey, List.of(sourceBox), null, null, player, scanGuardLimit,
                ScanIntent.CUSTOM, pos -> true, preFilter, false);
    }

    public Iterable<BlockPos> iterable(
            String ownerKey,
            PrinterBox sourceBox,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate
    ) {
        return this.iterable(ownerKey, sourceBox, level, schematic, player, scanGuardLimit, intent, exactPredicate, pos -> true);
    }

    public Iterable<BlockPos> unboundedIterable(
            String ownerKey,
            PrinterBox sourceBox,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate,
            Predicate<BlockPos> preFilter
    ) {
        return this.iterable(ownerKey, List.of(sourceBox), level, schematic, player, Integer.MAX_VALUE,
                intent, exactPredicate, preFilter, true);
    }

    public Iterable<BlockPos> iterable(
            String ownerKey,
            PrinterBox sourceBox,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate,
            Predicate<BlockPos> preFilter
    ) {
        return this.iterable(ownerKey, List.of(sourceBox), level, schematic, player, scanGuardLimit,
                intent, exactPredicate, preFilter, false);
    }

    public Iterable<BlockPos> iterable(
            String ownerKey,
            List<PrinterBox> sourceBoxes,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate
    ) {
        return this.iterable(
                ownerKey,
                sourceBoxes,
                level,
                schematic,
                player,
                scanGuardLimit,
                intent,
                exactPredicate,
                pos -> true
        );
    }

    public Iterable<BlockPos> iterable(
            String ownerKey,
            List<PrinterBox> sourceBoxes,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate,
            Predicate<BlockPos> preFilter
    ) {
        return this.iterable(ownerKey, sourceBoxes, level, schematic, player, scanGuardLimit,
                intent, exactPredicate, preFilter, false);
    }

    private Iterable<BlockPos> iterable(
            String ownerKey,
            List<PrinterBox> sourceBoxes,
            ClientLevel level,
            WorldSchematic schematic,
            LocalPlayer player,
            int scanGuardLimit,
            ScanIntent intent,
            Predicate<BlockPos> exactPredicate,
            Predicate<BlockPos> preFilter,
            boolean unbounded
    ) {
        if (sourceBoxes == null || sourceBoxes.isEmpty()) {
            return List.of();
        }
        String cacheOwnerKey = this.cacheOwnerKey(ownerKey, intent);
        String metricsOwnerKey = normalizeMetricsOwnerKey(ownerKey);
        long budgetStart = this.budget.start();
        long setupStart = this.timing.start();
        try {
            if (intent == ScanIntent.PRINT) {
                this.schematicSource.observe(schematic, sourceBoxes, (chunkX, chunkZ) -> {
                    this.snapshotRevision++;
                    this.printSourceRevision++;
                    this.fluidContainment.invalidateChunk(chunkX, chunkZ);
                    this.snapshots.invalidatePrintChunk(chunkX, chunkZ, -2048, 2047);
                    this.sessions.invalidatePrintChunk(chunkX, chunkZ);
                });
            }
            return new ScanCandidateSourceFactory(
                    this.sessions,
                    this.budget,
                    this.snapshots,
                    this.runtimeEpoch,
                    () -> this.snapshotRevision,
                    () -> ++this.generationSequence,
                    this.tickTime
            ).create(
                    cacheOwnerKey,
                    metricsOwnerKey,
                    sourceBoxes,
                    level,
                    schematic,
                    player,
                    scanGuardLimit,
                    intent,
                    exactPredicate,
                    preFilter,
                    unbounded
            );
        } finally {
            if (!unbounded) this.budget.record(this.sessions.metrics(metricsOwnerKey), budgetStart);
            this.timing.finish(metricsOwnerKey, Stage.CANDIDATE_SETUP, setupStart);
        }
    }

    private String cacheOwnerKey(String ownerKey, ScanIntent intent) {
        if (intent == ScanIntent.PRINT && Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()) {
            return ownerKey + ":breakExtra";
        }
        return ownerKey;
    }

    static String normalizeMetricsOwnerKey(String ownerKey) {
        int separator = ownerKey.length();
        int underscore = ownerKey.indexOf('_');
        if (underscore >= 0) {
            separator = Math.min(separator, underscore);
        }
        int colon = ownerKey.indexOf(':');
        if (colon >= 0) {
            separator = Math.min(separator, colon);
        }
        return ownerKey.substring(0, separator);
    }

}
