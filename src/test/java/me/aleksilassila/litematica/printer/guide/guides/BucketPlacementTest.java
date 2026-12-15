package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BucketPlacementTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void onlySourcesGetBuckets() {
        assertEquals(Items.WATER_BUCKET, BucketPlacement.bucketFor(Blocks.WATER.defaultBlockState()));
        assertEquals(Items.LAVA_BUCKET, BucketPlacement.bucketFor(Blocks.LAVA.defaultBlockState()));
        assertNull(BucketPlacement.bucketFor(Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 1)));
        assertNull(BucketPlacement.bucketFor(Blocks.LAVA.defaultBlockState().setValue(LiquidBlock.LEVEL, 1)));
    }

    @Test
    void neverReplaceSourcesOppositeFluidsOrSolidBlocks() {
        var goal = Blocks.LAVA.defaultBlockState();
        assertTrue(BucketPlacement.needsBucket(goal, Blocks.AIR.defaultBlockState()));
        assertTrue(BucketPlacement.needsBucket(goal, goal.setValue(LiquidBlock.LEVEL, 1)));
        assertFalse(BucketPlacement.needsBucket(goal, goal));
        assertFalse(BucketPlacement.needsBucket(goal, Blocks.WATER.defaultBlockState()));
        assertFalse(BucketPlacement.needsBucket(goal, Blocks.STONE.defaultBlockState()));
    }

    @Test
    void legacyIceAndSkipWaterloggedSettingsDoNotEnableWaterBuckets() {
        var water = Blocks.WATER.defaultBlockState();
        var lava = Blocks.LAVA.defaultBlockState();
        var wet = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        assertFalse(BucketPlacement.enabledFor(water, true, false, true, true));
        assertFalse(BucketPlacement.enabledFor(wet, true, false, true, true));
        assertFalse(BucketPlacement.enabledFor(wet, false, true, true, true));
        assertTrue(BucketPlacement.enabledFor(water, false, false, true, true));
        assertTrue(BucketPlacement.enabledFor(wet, false, false, true, true));
        assertTrue(BucketPlacement.enabledFor(lava, true, true, true, true));
        assertFalse(BucketPlacement.enabledFor(water, false, false, false, false));
        assertFalse(BucketPlacement.enabledFor(lava, false, false, true, false));
        assertFalse(BucketPlacement.enabledFor(water, false, false, false, true));
        assertTrue(BucketPlacement.enabledFor(lava, false, false, false, true));
    }

    @Test
    void waterlogExistingMatchingBlockOnly() {
        var dry = Blocks.OAK_SLAB.defaultBlockState();
        var wet = dry.setValue(BlockStateProperties.WATERLOGGED, true);
        assertEquals(Items.WATER_BUCKET, BucketPlacement.bucketFor(wet));
        assertTrue(BucketPlacement.needsBucket(wet, dry));
        assertFalse(BucketPlacement.needsBucket(wet, wet));
        assertFalse(BucketPlacement.needsBucket(wet, Blocks.AIR.defaultBlockState()));
    }
}
