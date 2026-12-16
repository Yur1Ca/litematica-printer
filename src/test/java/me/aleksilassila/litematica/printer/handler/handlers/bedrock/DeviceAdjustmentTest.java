package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Optional;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class DeviceAdjustmentTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void leverMustReachTheTargetWithOneToggle() throws Exception {
        try (var f = new Fixture()) {
            var off = Blocks.LEVER.defaultBlockState().setValue(ATTACH_FACE, AttachFace.FLOOR)
                    .setValue(HORIZONTAL_FACING, Direction.NORTH).setValue(POWERED, false);
            var goal = off.setValue(POWERED, true);
            assertTrue(f.plan(goal, off.setValue(ATTACH_FACE, AttachFace.WALL)).isEmpty());
            assertTrue(f.plan(goal, off.setValue(HORIZONTAL_FACING, Direction.SOUTH)).isEmpty());
            assertInstanceOf(ClickAction.class, f.plan(goal, off).orElseThrow());
        }
    }

    @Test void gateCanReverseOnOpeningAndCloseWhilePoweredButCannotTurnAQuarter() throws Exception {
        try (var f = new Fixture()) {
            var closed = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.NORTH);
            var open = closed.setValue(OPEN, true);
            assertTrue(f.plan(open, closed.setValue(HORIZONTAL_FACING, Direction.EAST)).isEmpty());
            assertTrue(f.plan(closed, closed.setValue(POWERED, true)).isEmpty());
            var turn = f.plan(closed, closed.setValue(HORIZONTAL_FACING, Direction.SOUTH)).orElseThrow();
            assertEquals(new PlayerLook(Direction.NORTH), turn.getPlayerLook());
            assertTrue(turn.isNeedWaitModifyLook());
            assertInstanceOf(ClickAction.class, f.plan(closed.setValue(POWERED, true),
                    open.setValue(POWERED, true)).orElseThrow());
        }
    }

    @Test void daylightInversionRecalculatesTheSignal() throws Exception {
        try (var f = new Fixture()) {
            var normal = Blocks.DAYLIGHT_DETECTOR.defaultBlockState();
            var goal = normal.setValue(DaylightDetectorBlock.INVERTED, true).setValue(DaylightDetectorBlock.POWER, 15);
            assertInstanceOf(ClickAction.class, f.plan(goal, normal).orElseThrow());
            assertTrue(f.plan(goal, normal.setValue(DaylightDetectorBlock.INVERTED, true)).isEmpty());
        }
    }

    @Test void petalsOnlyStackOnAMatchingFacingWithRoomToAdd() throws Exception {
        try (var f = new Fixture()) {
            var goal = Blocks.PINK_PETALS.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(FLOWER_AMOUNT, 2);
            var reversed = goal.setValue(HORIZONTAL_FACING, Direction.SOUTH);
            assertTrue(f.plan(goal, reversed).isEmpty());
            assertTrue(f.plan(goal, reversed.setValue(FLOWER_AMOUNT, 1)).isEmpty());
            assertTrue(f.plan(goal, goal.setValue(FLOWER_AMOUNT, 3)).isEmpty());
            assertInstanceOf(ClickAction.class, f.plan(goal, goal.setValue(FLOWER_AMOUNT, 1)).orElseThrow());
        }
    }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        private final boolean oldBreak = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        private final RailRepairRegressionTest.Schematic schematic;

        Fixture() throws Exception {
            schematic = allocate(RailRepairRegressionTest.Schematic.class);
            schematic.states = new HashMap<>();
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
        }

        Optional<Action> plan(BlockState goal, BlockState actual) {
            level.blocks.put(POS, actual);
            schematic.states.put(POS, goal);
            var action = new Guides().buildAction(new SchematicBlockContext(client, level, schematic, POS));
            assertFalse(runtime.interactionUtils().isBreakPending(POS));
            return action;
        }

        @Override public void close() throws Exception {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(oldBreak);
            super.close();
        }
    }
}
