//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.StairGuide;
import me.aleksilassila.litematica.printer.guide.guides.TrapDoorGuide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StairTrapdoorSupportTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @EnumSource(Half.class)
    void stairsUseEveryLateralSupportAtCorrectHeight(Half half) throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            f.level.blocks.clear();
            var goal = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HALF, half);
            f.setSchematicTarget(POS, goal);
            var action = new StairGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).action();
            assertNotNull(action);
            Direction vertical = half == Half.TOP ? Direction.UP : Direction.DOWN;
            assertEquals(Vec3.ZERO, action.getSides().get(vertical));
            assertEquals(5, action.getSides().size());
            for (Direction side : Direction.Plane.HORIZONTAL) {
                f.level.blocks.clear();
                f.setCurrentState(POS.relative(side), Blocks.STONE.defaultBlockState());
                assertEquals(side, action.getValidSide(f.level, POS));
                assertEquals(half == Half.TOP ? .75 : -.75, action.getSides().get(side).y);
            }
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            var airAction = new StairGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).action();
            assertEquals(1, airAction.getSides().size());
            assertFalse(airAction.clicksSupportBlock());
        } finally { Configs.Print.PLACE_IN_AIR.setBooleanValue(air); }
    }

    @ParameterizedTest @EnumSource(Half.class)
    void trapdoorOnlyAcceptsLateralSupportOppositeFacing(Half half) throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            for (Direction facing : Direction.Plane.HORIZONTAL) {
                f.level.blocks.clear();
                var goal = Blocks.OAK_TRAPDOOR.defaultBlockState()
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                        .setValue(BlockStateProperties.HALF, half);
                f.setSchematicTarget(POS, goal);
                var action = new TrapDoorGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).action();
                assertNotNull(action);
                assertEquals(2, action.getSides().size());
                f.setCurrentState(POS.relative(facing), Blocks.STONE.defaultBlockState());
                assertNull(action.getValidSide(f.level, POS));
                f.setCurrentState(POS.relative(facing.getOpposite()), Blocks.STONE.defaultBlockState());
                assertEquals(facing.getOpposite(), action.getValidSide(f.level, POS));
                assertEquals(half == Half.TOP ? .75 : -.75, action.getSides().get(facing.getOpposite()).y);
            }
        } finally { Configs.Print.PLACE_IN_AIR.setBooleanValue(air); }
    }

    @Test void trapdoorDoesNotToggleOpenToFixFacingOrPower() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var goal = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(BlockStateProperties.OPEN, true);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.HORIZONTAL_FACING,
                    goal.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite())
                    .setValue(BlockStateProperties.OPEN, false));
            assertTrue(new TrapDoorGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).skipOtherGuide());
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.POWERED, true)
                    .setValue(BlockStateProperties.OPEN, false));
            assertFalse(new TrapDoorGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
        }
    }
    @Test void protectedIronTrapdoorNeverEntersFullGuideBreakQueue() throws Exception {
        boolean old = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            var goal = Blocks.IRON_TRAPDOOR.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(BlockStateProperties.POWERED, true)
                    .setValue(BlockStateProperties.OPEN, true)
                    .setValue(BlockStateProperties.WATERLOGGED, true);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, goal.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH));
            assertTrue(new me.aleksilassila.litematica.printer.guide.Guides()
                    .buildAction(f.context(POS), pos -> true).isEmpty());
            assertFalse(me.aleksilassila.litematica.printer.runtime.RuntimeAccess.get()
                    .interactionUtils().isBreakPending(POS));
        } finally { Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(old); }
    }
}
//#endif
