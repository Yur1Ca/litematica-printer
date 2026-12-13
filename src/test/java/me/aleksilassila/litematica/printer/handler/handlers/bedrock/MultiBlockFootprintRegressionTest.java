//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.BedGuide;
import me.aleksilassila.litematica.printer.guide.guides.TallGrassGuide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class MultiBlockFootprintRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @EnumSource(value = Direction.class, names = {"NORTH", "SOUTH", "EAST", "WEST"})
    void bedWaitsForMatchingPlannedHeadAndReplaceableCell(Direction facing) throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            // Colored bed constants changed in 26.3; use the registered vanilla bed type.
            var bed = net.minecraft.core.registries.BuiltInRegistries.BLOCK.stream()
                    .filter(block -> block instanceof net.minecraft.world.level.block.BedBlock)
                    .findFirst().orElseThrow();
            var foot = bed.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                    .setValue(BlockStateProperties.BED_PART, BedPart.FOOT);
            var head = foot.setValue(BlockStateProperties.BED_PART, BedPart.HEAD);
            var headPos = POS.relative(facing);
            f.setSchematicTarget(POS, foot);
            f.setCurrentState(POS, Blocks.AIR.defaultBlockState());
            f.setCurrentState(POS.below(), Blocks.STONE.defaultBlockState());
            f.setCurrentState(headPos.below(), Blocks.STONE.defaultBlockState());
            assertFalse(new BedGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(headPos, head.setValue(BlockStateProperties.HORIZONTAL_FACING, facing.getOpposite()));
            assertFalse(new BedGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(headPos, head);
            f.setCurrentState(headPos, Blocks.STONE.defaultBlockState());
            assertFalse(new BedGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.client.player.setYRot(facing.toYRot());
            var hit = new BlockHitResult(Vec3.atBottomCenterOf(POS), Direction.UP, POS.below(), false);
            var place = new BlockPlaceContext(f.client.player, InteractionHand.MAIN_HAND, new ItemStack(bed.asItem()), hit);
            var water = Blocks.WATER.defaultBlockState();
            for (var state : java.util.List.of(Blocks.AIR.defaultBlockState(), water, water.setValue(BlockStateProperties.LEVEL, 1))) {
                f.setCurrentState(headPos, state);
                assertEquals(foot, bed.getStateForPlacement(place));
                assertTrue(new BedGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction(), state::toString);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void plantsWaitForUpperHalfBeforePlantingOrGrowing(boolean fern) throws Exception {
        var soil = net.minecraft.core.registries.BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.FARMLAND);
        var oldTags = soil.tags().toList();
        var tags = new java.util.ArrayList<>(oldTags);
        tags.add(net.minecraft.tags.BlockTags.SUPPORTS_VEGETATION);
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            WaterSupportRegressionTest.WaterFixture.bindTags(soil, tags);
            var tall = fern ? Blocks.LARGE_FERN : Blocks.TALL_GRASS;
            var small = fern ? Blocks.FERN : Blocks.SHORT_GRASS;
            var lower = tall.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
            var upper = lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
            f.setSchematicTarget(POS, lower);
            f.setCurrentState(POS.below(), Blocks.FARMLAND.defaultBlockState());
            f.setCurrentState(POS, Blocks.AIR.defaultBlockState());
            assertFalse(new TallGrassGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(POS.above(), upper);
            f.setCurrentState(POS.above(), Blocks.STONE.defaultBlockState());
            assertFalse(new TallGrassGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(POS, small.defaultBlockState());
            assertFalse(new TallGrassGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_BLOCK).hasAction());
            f.setCurrentState(POS.above(), Blocks.AIR.defaultBlockState());
            var grow = new TallGrassGuide(f.context(POS)).buildAction(BlockMatchResult.WRONG_BLOCK).action();
            assertNotNull(grow);
            assertArrayEquals(new net.minecraft.world.item.Item[]{Items.BONE_MEAL}, grow.getRequiredItems(tall));
            f.setCurrentState(POS, Blocks.AIR.defaultBlockState());
            assertTrue(new TallGrassGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
        } finally {
            WaterSupportRegressionTest.WaterFixture.bindTags(soil, oldTags);
        }
    }
}
//#endif
