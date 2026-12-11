package me.aleksilassila.litematica.printer.handler;

import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.util.ReplaceBehavior;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import me.aleksilassila.litematica.printer.config.ProgressHudConfig;
import me.aleksilassila.litematica.printer.integration.litematica.ProgressPlacement;
import me.aleksilassila.litematica.printer.integration.litematica.ProgressPlacement.Region;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class SchematicProgressTracker {
    public static final SchematicProgressTracker INSTANCE = new SchematicProgressTracker();
    private static final long TICK_BUDGET_NS = 1_500_000L;
    private static final int MAX_INDEX_STEPS = 512;
    private static final int MAX_SCAN_STEPS = 8;

    private Session session;
    private SchematicProgress snapshot;

    private SchematicProgressTracker() {
    }

    public void tick(Minecraft client) {
        if (!ProgressHudConfig.ENABLED.getBooleanValue() || client.player == null || client.level == null) {
            clear();
            return;
        }
        var placement = ProgressPlacement.selected();
        if (placement == null) {
            clear();
            return;
        }
        var replace = ProgressPlacement.replaceBehavior();
        long revision = placement.getSchematic().getMetadata().getTimeModified();
        if (session == null || session.level != client.level || session.placement != placement
                || session.replace != replace || session.revision != revision) {
            session = new Session(client.level, placement, replace, revision);
            snapshot = null;
        }
        session.advance();
        if (session.ready()) {
            int interval = ProgressHudConfig.UPDATE_INTERVAL.getIntegerValue();
            if (snapshot == null || ++session.ticksSincePublish >= interval) {
                var updated = session.counter.snapshot();
                if (!updated.equals(snapshot)) {
                    snapshot = updated;
                }
                session.ticksSincePublish = 0;
            }
        }
    }

    public boolean hasPlacement(ClientLevel level) {
        return session != null && session.level == level;
    }

    public SchematicProgress snapshot() {
        return snapshot;
    }

    public void placementChanged(SchematicPlacement placement) {
        if (session != null && session.placement == placement) {
            clear();
        }
    }

    public void blockChanged(ClientLevel level, BlockPos position) {
        if (session == null || session.level != level) {
            return;
        }
        Column column = session.columns.get(columnKey(position.getX() >> 4, position.getZ() >> 4));
        if (column != null) {
            Section section = column.sections.get(position.getY() >> 4);
            if (section != null && section.counts.total > 0) {
                session.dirty.add(section);
            }
        }
    }

    public void chunkLoaded(ClientLevel level, LevelChunk chunk) {
        chunkChanged(level, chunk, true);
    }

    public void chunkUnloaded(ClientLevel level, LevelChunk chunk) {
        chunkChanged(level, chunk, false);
    }

    private void chunkChanged(ClientLevel level, LevelChunk chunk, boolean loaded) {
        if (session == null || session.level != level) {
            return;
        }
        var position = chunk.getPos();
        //#if MC >= 260100
        Column column = session.columns.get(columnKey(position.x(), position.z()));
        //#else
        //$$ Column column = session.columns.get(columnKey(position.x, position.z));
        //#endif
        if (column == null) {
            return;
        }
        for (Section section : column.sections.values()) {
            session.counter.markCached(section.counts);
            if (loaded && section.counts.total > 0) {
                session.dirty.add(section);
            } else {
                session.dirty.remove(section);
            }
        }
    }

    private void clear() {
        session = null;
        snapshot = null;
    }

    private static long columnKey(int x, int z) {
        return ((long) z << 32) | Integer.toUnsignedLong(x);
    }

    private static final class Session {
        private final ClientLevel level;
        private final SchematicPlacement placement;
        private final ReplaceBehavior replace;
        private final long revision;
        private final Map<String, Region> regions;
        private final Iterator<Map.Entry<String, Region>> regionsToIndex;

        private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
        private final ArrayDeque<Section> initialScan = new ArrayDeque<>();
        private final Set<Section> dirty = new LinkedHashSet<>();
        private final BlockState[] expected = new BlockState[4096];
        private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();

        private Iterator<BlockPos> indexing = Collections.emptyIterator();
        private String indexingRegion;
        private boolean indexed;
        private Section scanning;
        private Iterator<String> scanningRegions;
        private boolean preferDirty = true;
        private int ticksSincePublish;
        private final SchematicProgress.Counter counter = new SchematicProgress.Counter();

        private Session(ClientLevel level, SchematicPlacement placement, ReplaceBehavior replace, long revision) {
            this.level = level;
            this.placement = placement;
            this.replace = replace;
            this.revision = revision;
            this.regions = ProgressPlacement.regions(placement);
            this.regionsToIndex = regions.entrySet().iterator();
        }

        private void advance() {
            long deadline = System.nanoTime() + TICK_BUDGET_NS;
            for (int i = 0; !indexed && i < MAX_INDEX_STEPS; i++) {
                indexNextSection();
                if (System.nanoTime() >= deadline) {
                    return;
                }
            }
            for (int i = 0; indexed && i < MAX_SCAN_STEPS && scanStep(); i++) {
                if (System.nanoTime() >= deadline) {
                    break;
                }
            }
        }

        private void indexNextSection() {
            if (!indexing.hasNext()) {
                if (!regionsToIndex.hasNext()) {
                    indexed = true;
                    return;
                }
                var entry = regionsToIndex.next();
                indexingRegion = entry.getKey();
                BlockPos first = entry.getValue().box().getPos1();
                BlockPos last = entry.getValue().box().getPos2();
                indexing = BlockPos.betweenClosed(Math.min(first.getX(), last.getX()) >> 4,
                        Math.min(first.getY(), last.getY()) >> 4, Math.min(first.getZ(), last.getZ()) >> 4,
                        Math.max(first.getX(), last.getX()) >> 4, Math.max(first.getY(), last.getY()) >> 4,
                        Math.max(first.getZ(), last.getZ()) >> 4).iterator();
            }
            BlockPos sectionPos = indexing.next();
            int x = sectionPos.getX();
            int y = sectionPos.getY();
            int z = sectionPos.getZ();
            long key = columnKey(x, z);
            Column column = columns.get(key);
            if (column == null) {
                column = new Column(x, z);
                columns.put(key, column);
            }
            column.regions.add(indexingRegion);
            Section section = column.sections.get(y);
            if (section == null) {
                section = new Section(column, y, indexingRegion);
                column.sections.put(y, section);
                initialScan.add(section);
            } else {
                section.onlyRegion = null;
            }
        }

        private boolean scanStep() {
            if (scanning == null) {
                if (!dirty.isEmpty() && (preferDirty || initialScan.isEmpty())) {
                    Iterator<Section> pending = dirty.iterator();
                    scanning = pending.next();
                    pending.remove();
                    preferDirty = false;
                } else {
                    scanning = initialScan.poll();
                    preferDirty = true;
                }
                if (scanning == null) {
                    return false;
                }
                Arrays.fill(expected, null);
                scanningRegions = scanning.onlyRegion == null
                        ? scanning.column.regions.iterator() : Collections.singleton(scanning.onlyRegion).iterator();
            }
            if (scanningRegions.hasNext()) {
                Region region = regions.get(scanningRegions.next());
                region.readSection(expected, scanning.column.x << 4, scanning.y << 4, scanning.column.z << 4, replace);
            } else {
                finishSection(scanning);
                scanning = null;
            }
            return true;
        }

        private void finishSection(Section section) {
            // false keeps unloaded chunks out of the scan, including the empty fallback chunk.
            LevelChunk chunk = level.getChunkSource().getChunk(section.column.x, section.column.z, ChunkStatus.FULL, false);
            if (chunk == null && section.counts.total >= 0) {
                counter.markCached(section.counts);
                return;
            }

            int required = 0;
            int matches = 0;
            for (int index = 0; index < expected.length; index++) {
                BlockState state = expected[index];
                if (state == null) {
                    continue;
                }
                required++;
                if (chunk != null) {
                    position.set((section.column.x << 4) + (index & 15), (section.y << 4) + (index >> 8),
                            (section.column.z << 4) + ((index >> 4) & 15));
                    if (chunk.getBlockState(position) == state) {
                        matches++;
                    }
                }
            }

            counter.update(section.counts, required, chunk == null ? -1 : matches);
        }

        private boolean ready() {
            return indexed && initialScan.isEmpty() && (scanning == null || scanning.counts.total >= 0);
        }
    }

    private static final class Column {
        private final int x;
        private final int z;
        private final Int2ObjectOpenHashMap<Section> sections = new Int2ObjectOpenHashMap<>();
        // Match SchematicPlacement#getRegionsTouchingChunk's iteration order for overlapping regions.
        private final Set<String> regions = new HashSet<>();

        private Column(int x, int z) {
            this.x = x;
            this.z = z;
        }
    }

    private static final class Section {
        private final Column column;
        private final int y;
        private String onlyRegion;
        private final SchematicProgress.Counter.Section counts = new SchematicProgress.Counter.Section();

        private Section(Column column, int y, String region) {
            this.column = column;
            this.y = y;
            this.onlyRegion = region;
        }
    }
}
