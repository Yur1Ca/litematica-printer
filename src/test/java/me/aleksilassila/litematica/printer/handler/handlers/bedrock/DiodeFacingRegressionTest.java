package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Optional;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.DELAY;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiodeFacingRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);

    @BeforeAll
    static void bootstrap() {
        BedrockPlacementRegressionTest.bootstrap();
    }

    @ParameterizedTest
    @CsvSource({"true, true", "true, false", "false, true", "false, false"})
    void wrongFacingQueuesBreakOnlyWhenEnabled(boolean repeater, boolean breakWrongState) throws Exception {
        BlockState required = configured(repeater);
        BlockState wrongFacing = required.setValue(HORIZONTAL_FACING, Direction.SOUTH);

        try (var fixture = new Fixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(breakWrongState);
            assertTrue(fixture.plan(required, wrongFacing).isEmpty());
            assertEquals(breakWrongState, fixture.runtime.interactionUtils().isBreakPending(POS));
        }
    }

    @ParameterizedTest
    @CsvSource({"true, true", "true, false", "false, true", "false, false"})
    void wrongFacingWithDifferentSettingDoesNotClick(boolean repeater, boolean breakWrongState) throws Exception {
        BlockState required = configured(repeater);
        BlockState wrongFacing = required.getBlock().defaultBlockState().setValue(HORIZONTAL_FACING, Direction.SOUTH);

        try (var fixture = new Fixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(breakWrongState);
            assertTrue(fixture.plan(required, wrongFacing).isEmpty());
            assertEquals(breakWrongState, fixture.runtime.interactionUtils().isBreakPending(POS));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void matchingFacingKeepsInPlaceAdjustment(boolean repeater) throws Exception {
        BlockState required = configured(repeater);
        BlockState actual = required.getBlock().defaultBlockState().setValue(HORIZONTAL_FACING, Direction.NORTH);

        try (var fixture = new Fixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            assertInstanceOf(ClickAction.class, fixture.plan(required, actual).orElseThrow());
            assertFalse(fixture.runtime.interactionUtils().isBreakPending(POS));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void powerOnlyChangeDoesNotClickOrQueueBreak(boolean repeater) throws Exception {
        BlockState required = configured(repeater);
        BlockState actual = required.setValue(POWERED, true);

        try (var fixture = new Fixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            assertTrue(fixture.plan(required, actual).isEmpty());
            assertFalse(fixture.runtime.interactionUtils().isBreakPending(POS));
        }
    }

    private static BlockState configured(boolean repeater) {
        BlockState state = repeater ? Blocks.REPEATER.defaultBlockState().setValue(DELAY, 2)
                : Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT);
        return state.setValue(HORIZONTAL_FACING, Direction.NORTH);
    }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        private final boolean oldBreakWrong = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        private final RailRepairRegressionTest.Schematic schematic;

        Fixture() throws Exception {
            schematic = allocate(RailRepairRegressionTest.Schematic.class);
            schematic.states = new HashMap<>();
        }

        Optional<Action> plan(BlockState required, BlockState actual) {
            level.blocks.put(POS, actual);
            schematic.states.put(POS, required);
            return new Guides().buildAction(new SchematicBlockContext(client, level, schematic, POS));
        }

        @Override
        public void close() throws Exception {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(oldBreakWrong);
            super.close();
        }
    }
}
