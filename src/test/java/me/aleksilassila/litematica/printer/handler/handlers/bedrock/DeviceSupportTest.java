package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class DeviceSupportTest {
    private static final BlockPos POS = new BlockPos(2, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        final boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        final boolean repair = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        final boolean enabled = Configs.Core.WORK_SWITCH.getBooleanValue();
        final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);
        final Guides guides = new Guides();

        Fixture() throws Exception {
            level.blocks.clear();
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
        }

        Optional<Action> plan(BlockState goal) {
            schematic.states = Map.of(POS, goal);
            return guides.buildAction(new SchematicBlockContext(client, level, schematic, POS));
        }

        @Override public void close() throws Exception {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(repair);
            Configs.Core.WORK_SWITCH.setBooleanValue(enabled);
            super.close();
        }
    }

    @Test void aFloorCanSupportHorizontalDevicesWithoutChangingTheirFacing() throws Exception {
        try (var f = new Fixture()) {
            for (var block : List.of(Blocks.FURNACE, Blocks.SMOKER, Blocks.BLAST_FURNACE,
                    Blocks.BARREL, Blocks.DISPENSER, Blocks.DROPPER)) {
                var goal = block.defaultBlockState();
                var facing = goal.hasProperty(BlockStateProperties.FACING)
                        ? BlockStateProperties.FACING : BlockStateProperties.HORIZONTAL_FACING;
                goal = goal.setValue(facing, Direction.NORTH);
                f.level.blocks.clear();
                f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
                var action = f.plan(goal).orElseThrow();
                assertEquals(Direction.DOWN, action.getValidSide(f.level, POS));
                assertEquals(new PlayerLook(Direction.SOUTH), action.getPlayerLook());
                f.level.blocks.put(POS.north(), Blocks.STONE.defaultBlockState());
                assertEquals(Direction.NORTH, action.getValidSide(f.level, POS));
                assertEquals(Direction.DOWN, action.findValidSide(f.level, POS, (p, face) -> p.equals(POS.below())));
                Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                assertEquals(Direction.NORTH, f.plan(goal).orElseThrow().getValidSide(f.level, POS));
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void transientPowerNeverTriggersOrKeepsAQueuedRepair(boolean hopper) throws Exception {
        try (var f = new Fixture()) {
            var goal = (hopper ? Blocks.HOPPER : Blocks.STONE_BUTTON).defaultBlockState();
            var transientState = goal.cycle(hopper ? HopperBlock.ENABLED : BlockStateProperties.POWERED);
            var interactions = f.runtime.interactionUtils();
            f.level.blocks.put(POS, transientState);
            assertTrue(f.plan(goal).isEmpty());
            assertFalse(interactions.isBreakPending(POS));
            var wrong = hopper ? transientState.cycle(HopperBlock.FACING)
                    : transientState.cycle(BlockStateProperties.ATTACH_FACE);
            f.level.blocks.put(POS, wrong);
            assertTrue(f.plan(goal).isEmpty());
            assertTrue(interactions.isBreakPending(POS));
            var guards = (Map<?, ?>) BedrockPlacementRegressionTest.get(interactions, InteractionUtils.class, "guardedBreaks");
            var guard = guards.get(POS);
            assertNotNull(guard);
            var valid = (BooleanSupplier) BedrockPlacementRegressionTest.get(guard, guard.getClass(), "stillNeeded");
            assertTrue(valid.getAsBoolean());
            f.level.blocks.put(POS, transientState);
            assertFalse(valid.getAsBoolean());
            f.level.blocks.put(POS, Blocks.STONE.defaultBlockState());
            assertFalse(valid.getAsBoolean());
        }
    }
}
