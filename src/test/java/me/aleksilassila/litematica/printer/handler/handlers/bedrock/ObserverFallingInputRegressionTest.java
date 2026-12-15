//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.ObserverGuide;
import me.aleksilassila.litematica.printer.guide.guides.PistonGuide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ObserverFallingInputRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void observerWaitsForActualSupportEvenWhenOutputMatches(boolean outputMatches) throws Exception {
        boolean safe = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            f.level.blocks.clear();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST);
            var input = POS.east();
            var sand = Blocks.SAND.defaultBlockState();
            f.setSchematicTarget(POS, observer);
            f.setSchematicTarget(input, sand);
            f.setCurrentState(input, sand);
            if (!outputMatches) f.setSchematicTarget(POS.west(), Blocks.STONE.defaultBlockState());
            assertFalse(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(input.below(), Blocks.STONE.defaultBlockState());
            assertFalse(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(input.below(), Blocks.STONE.defaultBlockState());
            assertTrue(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
        } finally { Configs.Print.SAFELY_OBSERVER.setBooleanValue(safe); }
    }

    @Test void terminalFallingInputAlsoBlocksPistonUntilColumnIsReady() throws Exception {
        boolean safe = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            f.level.blocks.clear();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST);
            var sand = Blocks.SAND.defaultBlockState();
            var terminal = POS.east().east().east();
            f.setSchematicTarget(POS, Blocks.PISTON.defaultBlockState());
            for (var pos : new BlockPos[]{POS.east(), POS.east().east()}) {
                f.setSchematicTarget(pos, observer);
                f.setCurrentState(pos, observer);
            }
            f.setSchematicTarget(terminal, sand);
            f.setCurrentState(terminal, sand);
            f.setSchematicTarget(terminal.below(), sand);
            f.setCurrentState(terminal.below(), sand);
            assertFalse(new PistonGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            var floor = terminal.below().below();
            f.setSchematicTarget(floor, Blocks.STONE.defaultBlockState());
            assertFalse(new PistonGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(floor, Blocks.STONE.defaultBlockState());
            assertTrue(new PistonGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
        } finally { Configs.Print.SAFELY_OBSERVER.setBooleanValue(safe); }
    }
    @Test void existingTerrainSupportsSandOnlyWhenItWillRemain() throws Exception {
        boolean safe = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        boolean extra = Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(false);
            f.level.blocks.clear();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST);
            var sand = Blocks.SAND.defaultBlockState();
            var input = POS.east();
            var floor = input.below();
            f.setSchematicTarget(POS, observer);
            f.setSchematicTarget(input, sand);
            f.setCurrentState(input, sand);
            f.setCurrentState(floor, Blocks.STONE.defaultBlockState());
            assertTrue(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(true);
            assertFalse(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(false);
            f.setCurrentState(floor, Blocks.WATER.defaultBlockState());
            assertFalse(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(floor, sand);
            assertFalse(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(floor.below(), Blocks.STONE.defaultBlockState());
            assertTrue(new ObserverGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(safe);
            Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(extra);
        }
    }
}
//#endif
