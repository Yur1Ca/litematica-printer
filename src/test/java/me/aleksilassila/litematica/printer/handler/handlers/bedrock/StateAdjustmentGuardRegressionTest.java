//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.CandleGuide;
import me.aleksilassila.litematica.printer.guide.guides.FenceGateGuide;
import me.aleksilassila.litematica.printer.guide.guides.SeaPickleGuide;
import me.aleksilassila.litematica.printer.guide.guides.SlabGuide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StateAdjustmentGuardRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void gateDoesNotTogglePerpendicularOrPoweredState() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var goal = Blocks.OAK_FENCE_GATE.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(BlockStateProperties.OPEN, true);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST)
                    .setValue(BlockStateProperties.OPEN, false));
            var perpendicular = new FenceGateGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE);
            assertFalse(perpendicular.hasAction());
            assertTrue(perpendicular.passToNext());
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.POWERED, true)
                    .setValue(BlockStateProperties.OPEN, false));
            assertFalse(new FenceGateGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.OPEN, false));
            assertTrue(new FenceGateGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
        }
    }

    @Test void excessCandlesAndPicklesNeverReceiveAnAddClick() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var candle = Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 1)
                    .setValue(BlockStateProperties.LIT, true);
            f.setSchematicTarget(POS, candle);
            f.setCurrentState(POS, candle.setValue(BlockStateProperties.CANDLES, 3)
                    .setValue(BlockStateProperties.LIT, false));
            assertTrue(new CandleGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).passToNext());
            var pickle = Blocks.SEA_PICKLE.defaultBlockState().setValue(BlockStateProperties.PICKLES, 1);
            f.setSchematicTarget(POS, pickle.setValue(BlockStateProperties.WATERLOGGED, false));
            f.setCurrentState(POS, pickle.setValue(BlockStateProperties.WATERLOGGED, false)
                    .setValue(BlockStateProperties.PICKLES, 3));
            assertTrue(new SeaPickleGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).passToNext());
            f.setSchematicTarget(POS, pickle.setValue(BlockStateProperties.WATERLOGGED, true));
            f.setCurrentState(POS, pickle.setValue(BlockStateProperties.WATERLOGGED, true)
                    .setValue(BlockStateProperties.PICKLES, 3));
            assertTrue(new SeaPickleGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).skipOtherGuide());
        }
    }

    @Test void doubleSlabIsNotMergedAgain() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var slab = Blocks.OAK_SLAB.defaultBlockState();
            var doubled = slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.DOUBLE);
            f.setSchematicTarget(POS, doubled);
            f.setCurrentState(POS, doubled);
            assertFalse(new SlabGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
            f.setCurrentState(POS, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM));
            assertTrue(new SlabGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
            f.setSchematicTarget(POS, slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP));
            assertTrue(new SlabGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).passToNext());
        }
    }
}
//#endif
