package me.aleksilassila.litematica.printer.utils.minecraft;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WaterloggedBucketPlacementTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void survivalAllowsOnlyTheOrdinaryLeafSubstitutionForWater() {
        var dryNatural = Blocks.OAK_LEAVES.defaultBlockState()
                .setValue(LeavesBlock.DISTANCE, 2).setValue(LeavesBlock.PERSISTENT, false);
        var dryOrdinary = dryNatural.setValue(LeavesBlock.PERSISTENT, true);
        var wetNatural = dryNatural.setValue(BlockStateProperties.WATERLOGGED, true);
        assertTrue(BucketPlacement.needsBucket(wetNatural, dryNatural));
        assertTrue(BucketPlacement.needsBucket(wetNatural, dryOrdinary, true));
        assertFalse(BucketPlacement.needsBucket(wetNatural, dryOrdinary, false));
        assertFalse(BucketPlacement.needsBucket(wetNatural.setValue(LeavesBlock.PERSISTENT, true), dryNatural, true));
        assertFalse(BucketPlacement.needsBucket(wetNatural, dryOrdinary.setValue(LeavesBlock.DISTANCE, 1), true));
        assertFalse(BucketPlacement.needsBucket(wetNatural, Blocks.BIRCH_LEAVES.defaultBlockState(), true));
        assertFalse(BucketPlacement.needsBucket(wetNatural,
                dryOrdinary.setValue(BlockStateProperties.WATERLOGGED, true), true));
    }

    @Test
    void containmentRechecksTheOrdinaryLeafSubstitutionWhenModeChanges() {
        var origin = BlockPos.ZERO;
        var stone = Blocks.STONE.defaultBlockState();
        var dryNatural = Blocks.OAK_LEAVES.defaultBlockState()
                .setValue(LeavesBlock.DISTANCE, 2).setValue(LeavesBlock.PERSISTENT, false);
        var wetNatural = dryNatural.setValue(BlockStateProperties.WATERLOGGED, true);
        var dryOrdinary = dryNatural.setValue(LeavesBlock.PERSISTENT, true);
        var containment = new FluidContainment();
        assertTrue(containment.isReady(10, origin, wetNatural,
                pos -> pos.equals(origin) ? wetNatural : stone,
                pos -> pos.equals(origin) ? dryOrdinary : stone,
                pos -> true, pos -> false, true));
        assertFalse(containment.isReady(10, origin, wetNatural,
                pos -> pos.equals(origin) ? wetNatural : stone,
                pos -> pos.equals(origin) ? dryOrdinary : stone,
                pos -> true, pos -> false, false));
        assertFalse(new FluidContainment().isReady(10, origin, wetNatural,
                pos -> pos.equals(origin) ? wetNatural : stone,
                pos -> pos.equals(origin) ? dryOrdinary : stone,
                pos -> true, origin::equals, true));
        var wetOrdinary = wetNatural.setValue(LeavesBlock.PERSISTENT, true);
        assertFalse(new FluidContainment().isReady(10, origin, wetOrdinary,
                pos -> pos.equals(origin) ? wetOrdinary : stone,
                pos -> pos.equals(origin) ? dryNatural : stone,
                pos -> true, pos -> false, true));
    }

    @Test
    void rejectVanillaFallbackToTheAdjacentCell() {
        var level = EmptyBlockGetter.INSTANCE;
        var single = Blocks.STONE_SLAB.defaultBlockState();
        var doubled = single.setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE);
        assertTrue(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, single));
        assertFalse(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, doubled));
        assertFalse(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, Blocks.BARRIER.defaultBlockState()));
    }
}
