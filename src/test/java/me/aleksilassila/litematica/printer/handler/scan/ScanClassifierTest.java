package me.aleksilassila.litematica.printer.handler.scan;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScanClassifierTest {
    @BeforeAll
    static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void printSkipsMatchingStateButKeepsNonAirSchematicTarget() {
        assertEquals(0, ScanClassifier.flags(
                ScanIntent.PRINT,
                Blocks.STONE.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                false,
                false
        ));
        assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR,
                ScanClassifier.flags(
                        ScanIntent.PRINT,
                        Blocks.AIR.defaultBlockState(),
                        Blocks.STONE.defaultBlockState(),
                        false,
                        false
                ));
    }

    @Test
    void wallTorchScanRequiresTheRightFacingButIgnoresPowerInEitherDirection() {
        var torch = Blocks.REDSTONE_WALL_TORCH.defaultBlockState();
        for (var facing : Direction.Plane.HORIZONTAL) {
            for (boolean lit : List.of(true, false)) {
                var required = torch.setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                        .setValue(BlockStateProperties.LIT, lit);
                var actual = required.setValue(BlockStateProperties.LIT, !lit);
                assertEquals(0, ScanClassifier.flags(ScanIntent.PRINT, actual, required, false, false));
                assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR, ScanClassifier.flags(
                        ScanIntent.PRINT, actual.setValue(BlockStateProperties.HORIZONTAL_FACING, facing.getOpposite()),
                        required, false, false));
            }
        }
    }

    @Test
    void repeaterScanIgnoresCircuitStateButKeepsFacingAndDelayCorrections() {
        var goal = Blocks.REPEATER.defaultBlockState().setValue(BlockStateProperties.DELAY, 3)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        var powered = goal.setValue(BlockStateProperties.POWERED, true);
        var locked = goal.setValue(BlockStateProperties.LOCKED, true);
        var poweredAndLocked = powered.setValue(BlockStateProperties.LOCKED, true);
        for (var circuitState : List.of(powered, locked, poweredAndLocked)) {
            assertEquals(0, ScanClassifier.flags(ScanIntent.PRINT, circuitState, goal, false, false));
            assertEquals(0, ScanClassifier.flags(ScanIntent.PRINT, goal, circuitState, false, false));
        }
        assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR,
                ScanClassifier.flags(ScanIntent.PRINT,
                        poweredAndLocked.setValue(BlockStateProperties.DELAY, 2), goal, false, false));
        assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR,
                ScanClassifier.flags(ScanIntent.PRINT,
                        poweredAndLocked.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH), goal, false, false));
    }

    @Test
    void comparatorScanIgnoresPowerButKeepsFacingAndModeCorrections() {
        var goal = Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        var powered = goal.setValue(BlockStateProperties.POWERED, true);
        assertEquals(0, ScanClassifier.flags(ScanIntent.PRINT, powered, goal, false, false));
        assertEquals(0, ScanClassifier.flags(ScanIntent.PRINT, goal, powered, false, false));
        assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR,
                ScanClassifier.flags(ScanIntent.PRINT,
                        powered.setValue(ComparatorBlock.MODE, ComparatorMode.COMPARE), goal, false, false));
        assertEquals(ScanFlags.SCHEMATIC_SAMPLED | ScanFlags.SCHEMATIC_NON_AIR,
                ScanClassifier.flags(ScanIntent.PRINT,
                        powered.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH), goal, false, false));
    }

    @Test
    void fillRequiresSupportAndMineAndFluidOnlyUseTheirWorldState() {
        assertEquals(0, ScanClassifier.flags(
                ScanIntent.FILL,
                Blocks.AIR.defaultBlockState(),
                null,
                false,
                false
        ));
        assertEquals(ScanFlags.BASE_FILL_TARGET, ScanClassifier.flags(
                ScanIntent.FILL,
                Blocks.AIR.defaultBlockState(),
                null,
                true,
                false
        ));
        assertEquals(ScanFlags.WORLD_NON_AIR,
                ScanClassifier.flags(ScanIntent.MINE, Blocks.STONE.defaultBlockState(), null, false, false));
        assertEquals(ScanFlags.WORLD_NON_AIR | ScanFlags.WORLD_FLUID,
                ScanClassifier.flags(ScanIntent.FLUID, Blocks.WATER.defaultBlockState(), null, false, false));
    }

    @Test
    void trenchIncludesBuddingAmethystButLeavesDryCrystalsAndOrdinaryAmethystAlone() {
        assertEquals(ScanFlags.WORLD_NON_AIR,
                ScanClassifier.flags(ScanIntent.TRENCH, Blocks.BUDDING_AMETHYST.defaultBlockState(), null, false, false));
        for (var block : List.of(Blocks.AMETHYST_BLOCK, Blocks.SMALL_AMETHYST_BUD, Blocks.AMETHYST_CLUSTER, Blocks.AIR)) {
            assertEquals(0, ScanClassifier.flags(ScanIntent.TRENCH, block.defaultBlockState(), null, false, false));
        }
    }
}
