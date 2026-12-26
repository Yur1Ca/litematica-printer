package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.StairsShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.minecraft.world.level.block.PointedDripstoneBlock.THICKNESS;
import static net.minecraft.world.level.block.PointedDripstoneBlock.TIP_DIRECTION;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class GuideRepairRegressionTest {
    static final BlockPos POS = new BlockPos(2, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);
        final Guides guides = new Guides();
        final boolean oldBreak = Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue();
        final boolean oldState = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();

        Fixture() throws Exception {
            level.blocks.clear();
            Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(true);
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
        }

        SchematicBlockContext context(BlockState goal, BlockState actual) {
            schematic.states = Map.of(POS, goal);
            level.blocks.put(POS, actual);
            return new SchematicBlockContext(client, level, schematic, POS);
        }

        void expectRepair(BlockState goal, BlockState actual, boolean shouldBreak) {
            runtime.interactionUtils().resetRuntime();
            assertTrue(guides.buildAction(context(goal, actual)).isEmpty(), goal::toString);
            assertEquals(shouldBreak, runtime.interactionUtils().isBreakPending(POS), goal::toString);
        }

        @Override public void close() throws Exception {
            Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(oldBreak);
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(oldState);
            super.close();
        }
    }

    @Test void onlyExcessSeaPicklesNeedWrongStateRemoval() throws Exception {
        try (var f = new Fixture()) {
            for (boolean wet : List.of(false, true)) {
                var one = Blocks.SEA_PICKLE.defaultBlockState().setValue(WATERLOGGED, wet);
                var four = one.setValue(PICKLES, 4);
                Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(false);
                f.expectRepair(one, four, false);
                Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
                f.expectRepair(one, four, true);
                f.expectRepair(one, one, false);
                assertInstanceOf(ClickAction.class, f.guides.buildAction(f.context(four, one)).orElseThrow());
                assertFalse(f.runtime.interactionUtils().isBreakPending(POS));
            }
        }
    }

    @Test void onlyEmptyPotsReceiveFlowers() throws Exception {
        try (var f = new Fixture()) {
            var flower = Blocks.POTTED_POPPY.defaultBlockState();
            f.expectRepair(flower, Blocks.POTTED_DANDELION.defaultBlockState(), true);
            f.expectRepair(Blocks.FLOWER_POT.defaultBlockState(), flower, true);
            assertClick(f, Blocks.POTTED_POPPY, Blocks.FLOWER_POT, Items.POPPY);
        }
    }

    @Test void emptyCauldronsAcceptLavaAndPowderSnowBuckets() throws Exception {
        try (var f = new Fixture()) {
            assertClick(f, Blocks.LAVA_CAULDRON, Blocks.CAULDRON, Items.LAVA_BUCKET);
            assertClick(f, Blocks.POWDER_SNOW_CAULDRON, Blocks.CAULDRON, Items.POWDER_SNOW_BUCKET);
        }
    }

    private static void assertClick(Fixture f, Block goal, Block actual, Item item) {
        var action = f.guides.buildAction(f.context(goal.defaultBlockState(), actual.defaultBlockState())).orElseThrow();
        assertInstanceOf(ClickAction.class, action);
        assertArrayEquals(new Item[]{item}, action.getRequiredItems(goal));
        assertNull(action.getShift());
    }

    @Test void stoneBlockingAPotSoilOrAquaticPlantReachesTheBreakQueue() throws Exception {
        try (var f = new Fixture()) {
            for (var block : List.of(Blocks.SEAGRASS, Blocks.KELP, Blocks.FARMLAND, Blocks.DIRT_PATH, Blocks.POTTED_POPPY)) {
                f.expectRepair(block.defaultBlockState(), Blocks.STONE.defaultBlockState(), true);
            }
        }
    }

    @Test void onlyOneSnowLayerIsReplaceableByAnotherBlock() throws Exception {
        try (var f = new Fixture()) {
            var stone = Blocks.STONE.defaultBlockState();
            var snow = Blocks.SNOW.defaultBlockState();
            var thick = snow.setValue(LAYERS, 2);
            assertEquals(BlockMatchResult.MISSING, f.context(stone, snow).compare());
            assertEquals(BlockMatchResult.WRONG_BLOCK, f.context(stone, thick).compare());
            assertEquals(BlockMatchResult.WRONG_STATE, f.context(snow, thick).compare());
        }
    }

    @Test void growingHeadsAndSeedlingsSurviveUntilTheirNeighborsArrive() throws Exception {
        try (var f = new Fixture()) {
            Map.of(Blocks.ATTACHED_MELON_STEM, Blocks.MELON_STEM,
                    Blocks.ATTACHED_PUMPKIN_STEM, Blocks.PUMPKIN_STEM,
                    Blocks.TWISTING_VINES_PLANT, Blocks.TWISTING_VINES,
                    Blocks.WEEPING_VINES_PLANT, Blocks.WEEPING_VINES,
                    Blocks.CAVE_VINES_PLANT, Blocks.CAVE_VINES)
                    .forEach((goal, head) -> f.expectRepair(goal.defaultBlockState(), head.defaultBlockState(), false));
            f.expectRepair(Blocks.ATTACHED_PUMPKIN_STEM.defaultBlockState(), Blocks.MELON_STEM.defaultBlockState(), true);
            f.expectRepair(Blocks.CAVE_VINES_PLANT.defaultBlockState(), Blocks.WEEPING_VINES.defaultBlockState(), true);
        }
    }

    @Test void onlyATipInTheRightDirectionCanGrowIntoTheRequiredSegment() throws Exception {
        try (var f = new Fixture()) {
            for (var block : List.of(
                    //#if MC >= 260400
                    //$$ Blocks.ICICLE,
                    //#endif
                    //#if MC >= 260200
                    //$$ Blocks.SULFUR_SPIKE,
                    //#endif
                    Blocks.POINTED_DRIPSTONE)) {
                var tip = block.defaultBlockState().setValue(TIP_DIRECTION, Direction.UP);
                for (var name : List.of("frustum", "middle", "base")) {
                    var goal = tip.setValue(THICKNESS, THICKNESS.getValue(name).orElseThrow());
                    f.expectRepair(goal, tip, false);
                    f.expectRepair(goal, tip.setValue(TIP_DIRECTION, Direction.DOWN), true);
                }
            }
        }
    }

    @Test void waterloggedCandlesAndCampfiresNeverReceiveAnIgnitionClick() throws Exception {
        try (var f = new Fixture()) {
            for (var block : List.of(Blocks.CANDLE, Blocks.CAMPFIRE)) {
                var dry = block.defaultBlockState().setValue(LIT, false);
                var goal = dry.setValue(LIT, true);
                f.expectRepair(goal, dry.setValue(WATERLOGGED, true), false);
                assertInstanceOf(ClickAction.class, f.guides.buildAction(f.context(goal, dry)).orElseThrow());
            }
        }
    }

    @Test void aDryStraightStairCanStillBecomeTheWetCorner() throws Exception {
        try (var f = new Fixture()) {
            var dry = Blocks.OAK_STAIRS.defaultBlockState();
            var goal = dry.setValue(STAIRS_SHAPE, StairsShape.OUTER_LEFT).setValue(WATERLOGGED, true);
            f.expectRepair(goal, dry, false);
            f.expectRepair(goal, dry.cycle(HALF), true);
            f.expectRepair(goal, dry.cycle(HORIZONTAL_FACING), true);
        }
    }
}
