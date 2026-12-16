package me.aleksilassila.litematica.printer.handler.scan;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;
import java.util.Comparator;
import java.util.function.Predicate;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;

/**
 * Feature-facing scan middleware.
 *
 * <p>The current implementation is backed by {@link ScanCache}. Keeping this
 * boundary separate lets the scan algorithm evolve without making handlers
 * depend on cache ownership, invalidation storage, or cursor internals.</p>
 */
public final class ScanEngine implements RuntimeComponent {
    private final Supplier<RuntimeEpoch> epoch;
    private final Supplier<ClientLevel> currentLevel;
    private final ScanCache cache;

    public ScanEngine(PrinterRuntime runtime, ScanCache cache) {
        this(runtime::epoch, () -> runtime.client().level, cache);
    }

    public ScanEngine(Supplier<RuntimeEpoch> epoch, Supplier<ClientLevel> currentLevel, ScanCache cache) {
        this.epoch = epoch;
        this.currentLevel = currentLevel;
        this.cache = cache;
    }

    public ScanEngine(PrinterRuntime runtime) {
        this(runtime, new ScanCache(runtime.timing()));
    }

    public RuntimeTiming timing() { return this.cache.timing(); }

    public me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment fluidContainment() { return this.cache.fluidContainment(); }

    public void clear() {
        this.cache.clear();
    }

    @Override
    public void onEpochChanged(RuntimeEvent.EpochChanged event) {
        this.clear();
    }

    public void beginTick(ClientLevel level, WorldSchematic schematic, long tickTime) {
        this.cache.beginTick(level, schematic, tickTime, this.epoch.get());
    }

    public void invalidate(BlockPos pos) {
        this.cache.invalidate(pos);
    }

    public void invalidateChunk(ClientLevel level, LevelChunk chunk) {
        if (level == null || chunk == null || this.currentLevel.get() != level) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        //#if MC >= 260100
        int chunkX = pos.x();
        int chunkZ = pos.z();
        //#else
        //$$ int chunkX = pos.x;
        //$$ int chunkZ = pos.z;
        //#endif
        int minY = level.getMinY();
        this.cache.invalidateChunk(chunkX, chunkZ, minY, minY + level.getHeight() - 1);
    }

    public LocalBlockChanges localChanges() {
        return this.cache.localChanges();
    }

    public long dirtyVersion() {
        return this.cache.dirtyVersion();
    }

    public long printSourceRevision() {
        return this.cache.printSourceRevision();
    }

    public DirtyRegionTracker.DirtySnapshot dirtySnapshotAfter(long lastSeenVersion, PrinterBox bounds) {
        return this.cache.dirtySnapshotAfter(lastSeenVersion, bounds);
    }

    public long reusableVersion(long lastSeenVersion, PrinterBox bounds) {
        return this.cache.reusableVersion(lastSeenVersion, bounds);
    }

    public void resetOwner(String ownerKey) {
        this.cache.resetOwner(ownerKey);
    }

    /** Returns temporary delivery ownership without invalidating reusable world facts. */
    public void reoffer(String ownerKey, BlockPos pos) {
        this.cache.reoffer(ownerKey, pos);
    }

    /** Snapshot of the next scan coordinate; does not advance or classify a block. */
    public BlockPos peekPosition(String ownerKey) { return this.cache.peekPosition(ownerKey); }

    /** The same fixed construction order used by this owner's scan source. */
    public Comparator<BlockPos> targetComparator(String ownerKey) {
        return this.cache.targetComparator(ownerKey);
    }

    public ScanWorkSlice openWorkSlice(String ownerKey) {
        return this.cache.openWorkSlice(ownerKey);
    }

    public Predicate<BlockPos> budgetClassification(String ownerKey, Predicate<BlockPos> classify) {
        return this.cache.budgetClassification(ownerKey, classify);
    }

    public ScanCache.ScanMetrics metricsFor(String ownerKey) {
        return this.cache.metricsFor(ownerKey);
    }

    public static long key(BlockPos pos) {
        return ScanCache.key(pos);
    }

    public Iterable<BlockPos> rawIterable(
            String ownerKey,
            PrinterBox sourceBox,
            LocalPlayer player,
            int scanGuardLimit,
            Predicate<BlockPos> preFilter
    ) {
        return this.cache.rawIterable(ownerKey, sourceBox, player, scanGuardLimit, preFilter);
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
        return this.cache.iterable(
                ownerKey,
                sourceBoxes,
                level,
                schematic,
                player,
                scanGuardLimit,
                intent,
                exactPredicate,
                preFilter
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
            Predicate<BlockPos> exactPredicate
    ) {
        return this.cache.iterable(
                ownerKey,
                sourceBoxes,
                level,
                schematic,
                player,
                scanGuardLimit,
                intent,
                exactPredicate
        );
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
        return this.cache.iterable(
                ownerKey,
                sourceBox,
                level,
                schematic,
                player,
                scanGuardLimit,
                intent,
                exactPredicate
        );
    }
}
