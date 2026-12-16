package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class FluidContainmentTest {
    private static final BlockPos SOURCE = new BlockPos(0, 64, 0);
    private final Map<BlockPos, BlockState> planned = new HashMap<>();
    private final Map<BlockPos, BlockState> actual = new HashMap<>();

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // Unspecified cells form a sealed stone basin. Explicit planned cells start empty.
    private boolean ready(BlockState source, Predicate<BlockPos> readable, Predicate<BlockPos> pending) {
        planned.put(SOURCE, source);
        return new FluidContainment().isReady(0L, SOURCE, source,
                pos -> planned.getOrDefault(pos, Blocks.STONE.defaultBlockState()),
                pos -> actual.getOrDefault(pos, planned.containsKey(pos) ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState()), readable, pending);
    }

    private boolean ready(FluidContainment cache, long tick, BlockPos source, BlockState goal) {
        return cache.isReady(tick, source, goal,
                pos -> planned.getOrDefault(pos, Blocks.STONE.defaultBlockState()),
                pos -> actual.getOrDefault(pos, planned.containsKey(pos) ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState()), pos -> true, pos -> false);
    }

    @ParameterizedTest
    @ValueSource(ints = {4096, 4097, 8193})
    void largeFootprintCompletesAcrossTicksAndSharesItsResult(int size) {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        for (int i = 0; i < size; i++) {
            BlockPos pos = SOURCE.offset(i % 96, 0, i / 96);
            planned.put(pos, water);
            planned.put(pos.below(), stone);
            actual.put(pos.below(), stone);
        }
        var cache = new FluidContainment();
        assertFalse(ready(cache, 0, SOURCE, water));
        for (int i = 0; i < 100; i++) assertFalse(ready(cache, 0, SOURCE, water));
        long tick = 1;
        while (tick < 100 && !ready(cache, tick, SOURCE, water)) tick++;
        assertTrue(tick < 100, "No hard 4096-cell cap");
        BlockPos remote = SOURCE.offset((size - 1) % 96, 0, (size - 1) / 96);
        assertTrue(ready(cache, tick, remote, water));
        BlockPos remoteFloor = remote.below();
        actual.remove(remoteFloor);
        cache.invalidate(remoteFloor);
        assertFalse(ready(cache, tick + 1, SOURCE, water));
        actual.put(remoteFloor, stone);
        cache.invalidate(remoteFloor);
        assertTrue(ready(cache, tick + 2, SOURCE, water));
        cache.invalidateChunk(remoteFloor.getX() >> 4, remoteFloor.getZ() >> 4);
        assertFalse(ready(cache, tick + 3, SOURCE, water));
    }

    @Test
    void fluidUpdatesReuseTopologyButOppositeFluidRevokesReady() {
        var water = Blocks.WATER.defaultBlockState();
        planned.put(SOURCE, water);
        planned.put(SOURCE.east(), water);
        var cache = new FluidContainment();
        assertTrue(ready(cache, 0, SOURCE, water));
        actual.put(SOURCE.east(), water);
        cache.invalidate(SOURCE.east());
        assertTrue(ready(cache, 1, SOURCE, water));
        actual.put(SOURCE.east(), Blocks.LAVA.defaultBlockState());
        cache.invalidate(SOURCE.east());
        assertFalse(ready(cache, 2, SOURCE, water));
    }

    @Test
    void sameTickBoundaryInvalidationRevokesCachedReady() {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        planned.put(SOURCE, water);
        planned.put(SOURCE.below(), stone);
        actual.put(SOURCE.below(), stone);
        var cache = new FluidContainment();
        assertTrue(ready(cache, 0, SOURCE, water));
        cache.invalidate(SOURCE.offset(100, 0, 100));
        assertTrue(ready(cache, 0, SOURCE, water));
        actual.remove(SOURCE.below());
        cache.invalidate(SOURCE.below());
        assertFalse(ready(cache, 0, SOURCE, water));
        actual.put(SOURCE.below(), stone);
        cache.invalidate(SOURCE.below());
        assertTrue(ready(cache, 0, SOURCE, water));
    }

    @Test
    void waterloggedSolidMustBePresentAndConfirmedButMayStillBeDry() {
        var water = Blocks.WATER.defaultBlockState();
        var dry = Blocks.OAK_STAIRS.defaultBlockState();
        var wet = dry.setValue(BlockStateProperties.WATERLOGGED, true);
        var stair = SOURCE.east();
        planned.put(stair, wet);
        assertFalse(ready(water, p -> true, p -> false));
        actual.put(stair, dry);
        assertFalse(ready(water, p -> true, stair::equals));
        assertTrue(ready(water, p -> true, p -> false));
        actual.put(stair, dry.setValue(BlockStateProperties.HORIZONTAL_FACING,
                dry.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite()));
        assertFalse(ready(water, p -> true, p -> false));
        actual.put(stair, wet);
        assertTrue(ready(water, p -> true, p -> false));
    }

    @Test
    void dynamicLampBoundaryDoesNotBlockButMissingOrPendingLampDoes() {
        var water = Blocks.WATER.defaultBlockState();
        var lamp = Blocks.REDSTONE_LAMP.defaultBlockState().setValue(BlockStateProperties.LIT, false);
        var floor = SOURCE.below();
        planned.put(floor, lamp);
        actual.put(floor, lamp.setValue(BlockStateProperties.LIT, true));
        assertTrue(ready(water, p -> true, p -> false));
        assertFalse(ready(water, p -> true, floor::equals));
        actual.put(floor, Blocks.AIR.defaultBlockState());
        assertFalse(ready(water, p -> true, p -> false));
        actual.put(floor, Blocks.LAVA.defaultBlockState());
        assertFalse(ready(water, p -> true, p -> false));
    }

    @Test
    void waterWaitsForFloorAndWallAndConfirmation() {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        planned.put(SOURCE.below(), stone);
        planned.put(SOURCE.east(), stone);
        assertFalse(ready(water, p -> true, p -> false));
        actual.put(SOURCE.below(), stone);
        assertFalse(ready(water, p -> true, p -> false));
        actual.put(SOURCE.east(), stone);
        assertFalse(ready(water, p -> true, SOURCE.east()::equals));
        assertTrue(ready(water, p -> true, p -> false));
    }

    @Test
    void lavaWaitsForRemoteBoundaryAlongIntendedFlow() {
        var lava = Blocks.LAVA.defaultBlockState();
        var wall = SOURCE.east().east();
        planned.put(SOURCE.east(), lava.setValue(LiquidBlock.LEVEL, 1));
        planned.put(wall, Blocks.STONE.defaultBlockState());
        assertFalse(ready(lava, p -> true, p -> false));
        actual.put(wall, Blocks.STONE.defaultBlockState());
        assertTrue(ready(lava, p -> true, p -> false));
        actual.remove(wall);
        assertFalse(ready(lava, p -> true, p -> false));
    }

    @Test
    void openWaterfallWaitsForSealedEdges() {
        var water = Blocks.WATER.defaultBlockState();
        planned.put(SOURCE.below(), water.setValue(LiquidBlock.LEVEL, 8));
        assertTrue(ready(water, p -> true, p -> false));
        assertFalse(ready(water, p -> !p.equals(SOURCE.below()), p -> false));
        planned.put(SOURCE.below().east(), Blocks.AIR.defaultBlockState());
        assertFalse(ready(water, p -> true, p -> false));
    }

    @Test
    void downstreamWireBlocksBothFluidsEvenWithoutPendingRemoval() {
        for (var liquid : new BlockState[]{Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState()}) {
            var downstream = SOURCE.east();
            planned.put(downstream, liquid.setValue(LiquidBlock.LEVEL, 1));
            actual.put(downstream, Blocks.REDSTONE_WIRE.defaultBlockState());
            assertFalse(ready(liquid, p -> true, p -> false));
            actual.remove(downstream);
            assertFalse(ready(liquid, p -> true, downstream::equals));
            assertTrue(ready(liquid, p -> true, p -> false));
            planned.put(downstream, Blocks.REDSTONE_WIRE.defaultBlockState());
            actual.put(downstream, Blocks.REDSTONE_WIRE.defaultBlockState());
            assertFalse(ready(liquid, p -> true, p -> false));
        }
    }

    @Test
    void aSourceOnlyPlanCanUseAnExistingStoneBasinButNotAnOpeningOrTransientWall() {
        var air = Blocks.AIR.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var wall = SOURCE.east();
        for (var offset : new BlockPos[]{SOURCE.north(), SOURCE.south(), wall, SOURCE.west(), SOURCE.below()}) {
            planned.put(offset, air);
            actual.put(offset, stone);
        }
        for (var fluid : new BlockState[]{Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState()}) {
            assertTrue(ready(fluid, p -> true, p -> false));
            assertFalse(ready(fluid, p -> true, wall::equals));
            assertFalse(ready(fluid, p -> !p.equals(wall), p -> false));
            for (var unsafe : new BlockState[]{air, Blocks.REDSTONE_WIRE.defaultBlockState(),
                    Blocks.SAND.defaultBlockState(), Blocks.OAK_SLAB.defaultBlockState(), Blocks.WATER.defaultBlockState()}) {
                actual.put(wall, unsafe);
                assertFalse(ready(fluid, p -> true, p -> false), unsafe::toString);
            }
            actual.put(wall, stone);
        }
        actual.put(wall, Blocks.OAK_PLANKS.defaultBlockState());
        assertFalse(ready(Blocks.LAVA.defaultBlockState(), p -> true, p -> false));
    }

    @ParameterizedTest @ValueSource(strings = {"queued", "guarded", "mined"})
    void removingAWallRevokesReadyBeforeDispatch(String removal) {
        var water = Blocks.WATER.defaultBlockState();
        var stone = Blocks.STONE.defaultBlockState();
        var cache = new FluidContainment();
        var wall = SOURCE.west();
        var breaks = new InteractionUtils(cache::invalidate);
        planned.put(SOURCE, water);
        planned.put(wall, Blocks.AIR.defaultBlockState());
        actual.put(wall, stone);
        assertTrue(ready(cache, 0, SOURCE, water));
        switch (removal) {
            case "guarded" -> assertTrue(breaks.add(wall, () -> true, () -> {}));
            case "mined" -> breaks.markRecentlyBroken(wall);
            default -> breaks.add(wall);
        }
        assertFalse(cache.isReady(0, SOURCE, water,
                pos -> planned.getOrDefault(pos, stone), pos -> pos.equals(SOURCE) ? Blocks.AIR.defaultBlockState() : stone,
                pos -> true, pos -> wall.equals(pos) && breaks.isBreakPending(pos)));
    }

    @Test
    void reloadedChunkMustBeCheckedAgain() {
        var water = Blocks.WATER.defaultBlockState();
        planned.put(SOURCE, water);
        var cache = new FluidContainment();
        assertTrue(ready(cache, 0, SOURCE, water));
        cache.invalidateChunk(0, 0);
        planned.put(SOURCE.east(), Blocks.AIR.defaultBlockState());
        assertFalse(ready(cache, 1, SOURCE, water));
        cache.invalidateChunk(0, 0);
        planned.remove(SOURCE.east());
        assertTrue(ready(cache, 2, SOURCE, water));
    }

    @Test
    void oppositeFluidAndWrongBoundaryBlockPouring() {
        var lava = Blocks.LAVA.defaultBlockState();
        actual.put(SOURCE.east(), Blocks.WATER.defaultBlockState());
        assertFalse(ready(lava, p -> true, p -> false));
        actual.clear();
        planned.put(SOURCE.east(), Blocks.STONE.defaultBlockState());
        actual.put(SOURCE.east(), Blocks.DIRT.defaultBlockState());
        assertFalse(ready(lava, p -> true, p -> false));
    }
}
