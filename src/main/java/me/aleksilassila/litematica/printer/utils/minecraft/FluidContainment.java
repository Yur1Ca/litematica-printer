package me.aleksilassila.litematica.printer.utils.minecraft;

import fi.dy.masa.litematica.world.ChunkSchematicState;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

import java.util.*;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Predicate;

/** Incremental downstream dependency check, shared by bucket actions only. */
public final class FluidContainment {
    static final int CELLS_PER_TICK = 256;
    private static final int RETAINED_REGIONS = 4;
    private static final int BLOCKED_POLLS_PER_REGION = 32;
    private static final Direction[] FLOW_DIRECTIONS = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };
    private static final Object UNREADABLE = new Object();
    private final List<Region> regions = new ArrayList<>();
    private Object levelIdentity, schematicIdentity;
    private boolean breakExtra;
    private boolean ordinarySurvivalLeaves;
    private long tick = Long.MIN_VALUE;
    private int remaining;

    public void clear() {
        regions.clear();
        levelIdentity = schematicIdentity = null;
        tick = Long.MIN_VALUE;
        remaining = 0;
    }

    /** Recheck affected observations without rediscovering unchanged topology. */
    public void invalidate(BlockPos pos) {
        if (regions.isEmpty()) return;
        for (Region region : regions) {
            if (region.expected.containsKey(pos)) region.dirty.add(pos.immutable());
        }
    }

    public void invalidateChunk(int x, int z) {
        if (regions.isEmpty()) return;
        long key = chunkKey(x, z);
        regions.removeIf(region -> region.chunks.containsKey(key));
    }

    public boolean isReady(SchematicBlockContext context, Predicate<BlockPos> pending) {
        if (context.client.level != context.level) return false;
        setOrdinarySurvivalLeaves(BucketPlacement.usesOrdinarySurvivalLeaves(context.client.player));
        boolean removeExtras = Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue();
        if (levelIdentity != context.level || schematicIdentity != context.schematic || breakExtra != removeExtras) {
            clear();
            levelIdentity = context.level;
            schematicIdentity = context.schematic;
            breakExtra = removeExtras;
        }
        LongFunction<Object> stamp = key -> {
            int x = (int) (key >> 32), z = (int) key;
            if (!context.level.hasChunk(x, z)) return UNREADABLE;
            var chunk = context.schematic.getChunk(x, z);
            if (chunk != null && !chunk.getState().atLeast(ChunkSchematicState.FILLED)) return UNREADABLE;
            return chunk; // null denotes an empty schematic chunk
        };
        return check(context.level.getGameTime(), context.blockPos, context.requiredState,
                context.schematic::getBlockState, context.level::getBlockState,
                pos -> stamp.apply(chunkKey(pos)) != UNREADABLE, pending, stamp);
    }

    /** Test seam; notify position/chunk changes using the same invalidation methods. */
    public boolean isReady(long now, BlockPos origin, BlockState goal,
                           Function<BlockPos, BlockState> planned, Function<BlockPos, BlockState> actual,
                           Predicate<BlockPos> readable, Predicate<BlockPos> pending) {
        return isReady(now, origin, goal, planned, actual, readable, pending, false);
    }

    boolean isReady(long now, BlockPos origin, BlockState goal,
                    Function<BlockPos, BlockState> planned, Function<BlockPos, BlockState> actual,
                    Predicate<BlockPos> readable, Predicate<BlockPos> pending, boolean ordinarySurvivalLeaves) {
        setOrdinarySurvivalLeaves(ordinarySurvivalLeaves);
        return check(now, origin, goal, planned, actual, readable, pending, key -> Boolean.TRUE);
    }

    private void setOrdinarySurvivalLeaves(boolean allow) {
        if (ordinarySurvivalLeaves == allow) return;
        // A permission/mode change cannot reuse a region accepted with the Survival fallback.
        clear();
        ordinarySurvivalLeaves = allow;
    }

    private boolean check(long now, BlockPos origin, BlockState goal,
                          Function<BlockPos, BlockState> planned, Function<BlockPos, BlockState> actual,
                          Predicate<BlockPos> readable, Predicate<BlockPos> pending,
                          LongFunction<Object> stamp) {
        if (BucketPlacement.bucketFor(goal) == null || goal.getFluidState().isEmpty()) return true;
        if (now < tick) clear();
        if (tick != now) { tick = now; remaining = CELLS_PER_TICK; }
        regions.removeIf(r -> r.retryAt <= now || !r.chunksCurrent(now, stamp));
        if (!readable.test(origin) || !goal.equals(planned.apply(origin))) return false;
        Fluid fluid = goal.getFluidState().getType();
        Region selected = null, discovering = null;
        for (Region r : regions) {
            if (!sameFluid(fluid, r.fluid)) continue;
            if (r.reached.contains(origin)) { selected = r; break; }
            if (r.retryAt == Long.MAX_VALUE && !r.frontier.isEmpty()) discovering = r;
        }
        if (selected == null && discovering != null) {
            advance(discovering, planned, actual, readable, pending, stamp);
            if (discovering.reached.contains(origin)) selected = discovering;
            else if (!discovering.frontier.isEmpty()) return false;
        }
        if (selected == null) {
            if (remaining <= 0) return false;
            if (regions.size() >= RETAINED_REGIONS) {
                int victim = 0;
                for (int i = 0; i < regions.size(); i++) {
                    if (regions.get(i).frontier.isEmpty()) { victim = i; break; }
                }
                regions.remove(victim);
            }
            selected = new Region(origin, fluid);
            regions.add(selected);
        }
        regions.remove(selected);
        regions.add(selected);
        advance(selected, planned, actual, readable, pending, stamp);
        return selected.ready();
    }

    private void advance(Region r, Function<BlockPos, BlockState> planned,
                         Function<BlockPos, BlockState> actual, Predicate<BlockPos> readable,
                         Predicate<BlockPos> pending, LongFunction<Object> stamp) {
        if (r.retryAt != Long.MAX_VALUE) return;
        while (remaining > 0 && !r.dirty.isEmpty()) {
            remaining--;
            BlockPos pos = take(r.dirty);
            if (!observe(r, pos, planned, actual, readable, pending, stamp)) return;
        }
        while (remaining > 0 && !r.frontier.isEmpty()) {
            remaining--;
            BlockPos pos = r.frontier.removeFirst();
            if (!r.expected.containsKey(pos) && !observe(r, pos, planned, actual, readable, pending, stamp)) return;
            for (Direction side : FLOW_DIRECTIONS) {
                BlockPos neighbor = pos.relative(side);
                if (!r.expected.containsKey(neighbor)
                        && !observe(r, neighbor, planned, actual, readable, pending, stamp)) return;
                var fluid = r.expected.get(neighbor).getFluidState();
                if (!fluid.isEmpty() && sameFluid(r.fluid, fluid.getType()) && r.reached.add(neighbor)) {
                    r.frontier.addLast(neighbor);
                }
            }
        }
        if (r.lastBlockedPoll != tick && r.frontier.isEmpty() && r.dirty.isEmpty()) {
            r.lastBlockedPoll = tick;
            int checks = Math.min(Math.min(remaining, BLOCKED_POLLS_PER_REGION), r.blocked.size());
            for (int i = 0; i < checks; i++) {
                remaining--;
                if (!observe(r, take(r.blocked), planned, actual, readable, pending, stamp)) return;
            }
        }
    }

    private boolean observe(Region r, BlockPos pos, Function<BlockPos, BlockState> planned,
                            Function<BlockPos, BlockState> actual, Predicate<BlockPos> readable,
                            Predicate<BlockPos> pending, LongFunction<Object> stamp) {
        long key = chunkKey(pos);
        if (!r.chunks.containsKey(key)) r.chunks.put(key, stamp.apply(key));
        if (!readable.test(pos)) { r.fail(tick + 20L); return false; }
        BlockState expected = planned.apply(pos);
        BlockState previous = r.expected.putIfAbsent(pos.immutable(), expected);
        if (previous != null && !previous.equals(expected)) { r.fail(tick + 1L); return false; }
        BlockState current = actual.apply(pos);
        var existingFluid = current.getFluidState();
        var plannedFluid = expected.getFluidState();
        boolean samePlanned = !plannedFluid.isEmpty() && sameFluid(r.fluid, plannedFluid.getType());
        boolean compatible = existingFluid.isEmpty() || sameFluid(r.fluid, existingFluid.getType());
        // Pure fluid cells may be filled later. A waterlogged solid must already
        // exist (dry is sufficient), and its placement must be confirmed.
        boolean ordinaryFluid = samePlanned && expected.getBlock() instanceof LiquidBlock;
        BlockState structuralGoal = expected;
        if (samePlanned && expected.hasProperty(BlockStateProperties.WATERLOGGED)
                && current.hasProperty(BlockStateProperties.WATERLOGGED)) {
            structuralGoal = BucketPlacement.waterloggedGoalForPlacement(expected, current, ordinarySurvivalLeaves)
                    .setValue(BlockStateProperties.WATERLOGGED, current.getValue(BlockStateProperties.WATERLOGGED));
        }
        boolean builtBoundary = !current.isAir() && !(current.getBlock() instanceof LiquidBlock)
                && expected.getBlock() == current.getBlock() && !pending.test(pos)
                && BlockMatchResult.matchesPlacementConfirmation(structuralGoal, current);
        // A planned flow path is not permission to wash away existing blocks.
        // Unplanned air and non-solid edges cannot contain a bucket spill.
        boolean acceptable;
        if (ordinaryFluid) {
            acceptable = compatible && !pending.test(pos)
                    && (current.isAir() || current.getBlock() instanceof LiquidBlock);
        } else if (samePlanned) {
            acceptable = compatible && builtBoundary;
        } else {
            acceptable = plannedFluid.isEmpty() && existingFluid.isEmpty()
                    && current.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, pos)
                    && (builtBoundary || expected.isAir() && canReuseWall(current, pos, r.fluid, pending));
        }
        if (acceptable) r.blocked.remove(pos);
        else r.blocked.add(pos.immutable());
        return true;
    }

    // A source-only schematic can reuse a sealed basin that will remain in the world.
    private boolean canReuseWall(BlockState state, BlockPos pos, Fluid fluid, Predicate<BlockPos> pending) {
        return !state.isAir() && !state.canBeReplaced() && !pending.test(pos)
                && !(state.getBlock() instanceof FallingBlock) && !(state.getBlock() instanceof IceBlock)
                && !state.is(BlockTags.LEAVES) && !(sameFluid(fluid, Fluids.LAVA) && state.ignitedByLava())
                && !(breakExtra && LitematicaUtils.isSchematicBlock(pos));
    }

    private static boolean sameFluid(Fluid first, Fluid second) {
        //#if MC >= 260400
        // Source and flowing states share a single fluid type from 26.4 onward.
        //$$ return first == second;
        //#else
        return first.isSame(second);
        //#endif
    }

    private static BlockPos take(Set<BlockPos> set) {
        Iterator<BlockPos> it = set.iterator();
        BlockPos pos = it.next();
        it.remove();
        return pos;
    }

    private static long chunkKey(BlockPos pos) { return chunkKey(pos.getX() >> 4, pos.getZ() >> 4); }
    private static long chunkKey(int x, int z) { return (long) x << 32 | z & 0xFFFFFFFFL; }

    private static final class Region {
        final Fluid fluid;
        final Set<BlockPos> reached = new HashSet<>();
        final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
        final Map<BlockPos, BlockState> expected = new HashMap<>();
        final Map<Long, Object> chunks = new HashMap<>();
        final Set<BlockPos> dirty = new LinkedHashSet<>(), blocked = new LinkedHashSet<>();
        long retryAt = Long.MAX_VALUE, lastBlockedPoll = Long.MIN_VALUE, lastChunkCheck = Long.MIN_VALUE;

        Region(BlockPos origin, Fluid fluid) {
            this.fluid = fluid;
            reached.add(origin.immutable());
            frontier.add(origin.immutable());
        }

        boolean chunksCurrent(long now, LongFunction<Object> stamp) {
            if (lastChunkCheck == now || retryAt != Long.MAX_VALUE) return true;
            lastChunkCheck = now;
            for (var entry : chunks.entrySet()) {
                Object current = stamp.apply(entry.getKey());
                if (current == UNREADABLE || current != entry.getValue()) return false;
            }
            return true;
        }

        void fail(long retryAt) { this.retryAt = retryAt; frontier.clear(); }
        boolean ready() {
            return retryAt == Long.MAX_VALUE && frontier.isEmpty() && dirty.isEmpty() && blocked.isEmpty();
        }
    }
}
