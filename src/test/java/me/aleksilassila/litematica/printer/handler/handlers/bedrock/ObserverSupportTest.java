package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class ObserverSupportTest {
    private static final BlockPos POS = new BlockPos(2, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        final boolean safe = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        final boolean extra = Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue();
        final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);
        final BlockState observer = Blocks.OBSERVER.defaultBlockState().setValue(FACING, Direction.EAST);
        final Guides guides = new Guides();

        Fixture() throws Exception {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(false);
            level.blocks.clear();
            schematic.states = new HashMap<>();
            schematic.states.put(POS, observer);
        }

        void built(BlockPos pos, BlockState state) {
            schematic.states.put(pos, state);
            level.blocks.put(pos, state);
        }

        boolean ready() {
            return guides.buildAction(new SchematicBlockContext(client, level, schematic, POS)).isPresent();
        }

        @Override public void close() throws Exception {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(safe);
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(extra);
            super.close();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void sandNeedsRealSupportRegardlessOfOutput(boolean outputReady) throws Exception {
        try (var f = new Fixture()) {
            if (!outputReady) f.schematic.states.put(POS.west(), Blocks.STONE.defaultBlockState());
            f.built(POS.east(), Blocks.SAND.defaultBlockState());
            var below = POS.east().below();
            assertFalse(f.ready());
            f.schematic.states.put(below, Blocks.STONE.defaultBlockState());
            assertFalse(f.ready());
            f.level.blocks.put(below, Blocks.STONE.defaultBlockState());
            assertTrue(f.ready());
            f.built(below, Blocks.WATER.defaultBlockState());
            assertFalse(f.ready());
            f.built(below, Blocks.OAK_SLAB.defaultBlockState().setValue(SLAB_TYPE, SlabType.TOP).setValue(WATERLOGGED, true));
            assertTrue(f.ready());
            f.runtime.interactionUtils().add(below);
            assertFalse(f.ready());
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(false);
            assertTrue(f.ready());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void terminalColumnNeedsItsFloorForObserversAndPistons(boolean piston) throws Exception {
        try (var f = new Fixture()) {
            if (piston) f.schematic.states.put(POS, Blocks.PISTON.defaultBlockState());
            f.built(POS.east(), f.observer);
            f.built(POS.east(2), f.observer);
            f.built(POS.east(3), Blocks.SAND.defaultBlockState());
            f.built(POS.east(3).below(), Blocks.GRAVEL.defaultBlockState());
            var floor = POS.east(3).below(2);
            assertFalse(f.ready());
            f.schematic.states.put(floor, Blocks.STONE.defaultBlockState());
            assertFalse(f.ready());
            f.level.blocks.put(floor, Blocks.STONE.defaultBlockState());
            assertTrue(f.ready());
        }
    }

    @Test void lockedHopperSupportsSandButItsSignalStillMattersAsDirectInput() throws Exception {
        try (var f = new Fixture()) {
            f.built(POS.east(), Blocks.SAND.defaultBlockState());
            var floor = POS.east().below();
            var hopper = Blocks.HOPPER.defaultBlockState();
            var locked = hopper.setValue(ENABLED, false);
            f.schematic.states.put(floor, hopper);
            f.level.blocks.put(floor, locked);
            assertTrue(f.ready());
            f.level.blocks.put(floor, locked.setValue(HopperBlock.FACING, Direction.NORTH));
            assertFalse(f.ready());
            f.schematic.states.put(POS.east(), hopper);
            f.level.blocks.put(POS.east(), locked);
            assertFalse(f.ready());
        }
    }

    @Test void wireBelowSandMayChangeStrengthButNotConnections() throws Exception {
        try (var f = new Fixture()) {
            f.built(POS.east(), Blocks.SAND.defaultBlockState());
            var floor = POS.east().below();
            f.built(floor.below(), Blocks.STONE.defaultBlockState());
            var wire = Blocks.REDSTONE_WIRE.defaultBlockState();
            var powered = wire.setValue(POWER, 15);
            f.schematic.states.put(floor, wire);
            f.level.blocks.put(floor, powered);
            assertTrue(f.ready());
            f.level.blocks.put(floor, powered.setValue(NORTH_REDSTONE, RedstoneSide.SIDE));
            assertFalse(f.ready());
            f.schematic.states.put(POS.east(), wire);
            f.level.blocks.put(POS.east(), powered);
            assertFalse(f.ready());
        }
    }

    @Test void terrainOutsideTheProjectionCanSupportSandUnlessQueuedForRemoval() throws Exception {
        try (var f = new Fixture()) {
            f.built(POS.east(), Blocks.SAND.defaultBlockState());
            var floor = POS.east().below();
            f.level.blocks.put(floor, Blocks.GRAVEL.defaultBlockState());
            assertFalse(f.ready());
            f.level.blocks.put(floor.below(), Blocks.STONE.defaultBlockState());
            assertTrue(f.ready());
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(true);
            assertTrue(f.ready());
            f.runtime.interactionUtils().add(floor);
            assertFalse(f.ready());
        }
    }
}
