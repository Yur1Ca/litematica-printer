package me.aleksilassila.litematica.printer.utils.minecraft;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WaterloggedBucketPlacementTest {
    @Test
    void rejectVanillaFallbackToTheAdjacentCell() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var level = EmptyBlockGetter.INSTANCE;
        var single = Blocks.STONE_SLAB.defaultBlockState();
        var doubled = single.setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE);
        assertTrue(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, single));
        assertFalse(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, doubled));
        assertFalse(BucketPlacement.acceptsWater(null, level, BlockPos.ZERO, Blocks.BARRIER.defaultBlockState()));
    }
}
