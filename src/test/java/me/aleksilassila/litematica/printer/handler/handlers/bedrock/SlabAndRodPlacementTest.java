package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.guide.guides.SlabGuide;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndRodBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SlabAndRodPlacementTest {
    private static final BlockPos POS = new BlockPos(3, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    private static SchematicBlockContext context(BedrockPlacementRegressionTest.Fixture f, BlockState goal) throws Exception {
        var schematic = f.allocate(RailRepairRegressionTest.Schematic.class);
        schematic.states = Map.of(POS, goal);
        return new SchematicBlockContext(f.client, f.level, schematic, POS);
    }

    private static Optional<Action> plan(BedrockPlacementRegressionTest.Fixture f, BlockState goal) throws Exception {
        return new Guides().buildAction(context(f, goal));
    }

    @ParameterizedTest @EnumSource(SlabType.class)
    void slabNeverMergesIntoSupportButKeepsOtherFaces(SlabType type) throws Exception {
        boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            var goal = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, type);
            var half = type == SlabType.TOP ? SlabType.TOP : SlabType.BOTTOM;
            var side = half == SlabType.TOP ? Direction.UP : Direction.DOWN;
            var support = POS.relative(side);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            f.level.blocks.put(support, goal.setValue(SlabBlock.TYPE, half));
            assertNull(plan(f, goal).map(a -> a.getValidSide(f.level, POS)).orElse(null));
            f.level.blocks.put(POS.west(), Blocks.STONE.defaultBlockState());
            assertEquals(Direction.WEST, plan(f, goal).orElseThrow().getValidSide(f.level, POS));
            f.level.blocks.remove(POS.west());
            f.level.blocks.put(support, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, half));
            assertEquals(side, plan(f, goal).orElseThrow().getValidSide(f.level, POS));
            f.level.blocks.put(support, goal.setValue(SlabBlock.TYPE, half));
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            assertNotNull(plan(f, goal).orElseThrow().getValidSide(f.level, POS));
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
        }
    }

    @Test void doubleSlabsOnlyMergeASingleHalfInTheTargetCell() throws Exception {
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            var goal = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE);
            for (var half : new SlabType[]{SlabType.BOTTOM, SlabType.TOP}) {
                f.level.blocks.put(POS, goal.setValue(SlabBlock.TYPE, half));
                var click = assertInstanceOf(ClickAction.class, plan(f, goal).orElseThrow());
                assertEquals(half == SlabType.BOTTOM ? Direction.UP : Direction.DOWN, click.getValidSide(f.level, POS));
            }
            f.level.blocks.put(POS, goal);
            assertTrue(plan(f, goal).isEmpty());
            // Also exercise the guide guard directly if another property caused a mismatch.
            assertFalse(new SlabGuide(context(f, goal)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
        }
    }

    @Test void topSlabBesideMatchingTopSlabStillTargetsTheEmptyCellWithV3() throws Exception {
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            BedrockPlacementRegressionTest.set(f.client, Minecraft.class, "gameDirectory", new java.io.File("."));
            var setting = fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL;
            var previous = setting.getOptionListValue();
            boolean enabled = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
            boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
            try {
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(true);
                setting.setOptionListValue(EasyPlaceProtocol.V3);
                var goal = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
                f.level.blocks.put(POS.above(), goal);
                f.level.blocks.put(POS.west(), goal);
                var side = plan(f, goal).orElseThrow().getValidSide(f.level, POS);
                assertEquals(Direction.WEST, side);
                var hit = new BlockHitResult(LitematicaUtils.usePrecisionPlacement(POS, goal),
                        side.getOpposite(), POS.relative(side), false);
                var placement = new BlockPlaceContext(f.level, f.client.player, InteractionHand.MAIN_HAND,
                        goal.getBlock().asItem().getDefaultInstance(), hit) {};
                assertEquals(POS, placement.getClickedPos());
            } finally {
                setting.setOptionListValue(previous);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(enabled);
                Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
            }
        }
    }

    @ParameterizedTest @EnumSource(Direction.class)
    void rodWaitsUnlessTheOppositeFaceCanProduceTheRightDirection(Direction facing) throws Exception {
        boolean old = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
            var goal = Blocks.END_ROD.defaultBlockState().setValue(EndRodBlock.FACING, facing);
            f.level.blocks.put(POS.relative(facing.getOpposite()), goal);
            assertTrue(plan(f, goal).isEmpty());
            f.level.blocks.put(POS.relative(facing), goal.setValue(EndRodBlock.FACING, facing.getOpposite()));
            assertEquals(facing, plan(f, goal).orElseThrow().getValidSide(f.level, POS));
            f.level.blocks.clear();
            f.level.blocks.put(POS.relative(facing.getOpposite()), Blocks.STONE.defaultBlockState());
            assertEquals(facing.getOpposite(), plan(f, goal).orElseThrow().getValidSide(f.level, POS));
        } finally {
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(old);
        }
    }

    @Test void onlyDirectionalProtocolsCanOverrideTheRodFlip() throws Exception {
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            BedrockPlacementRegressionTest.set(f.client, Minecraft.class, "gameDirectory", new java.io.File("."));
            var setting = fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL;
            var previous = setting.getOptionListValue();
            boolean enabled = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
            try {
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(true);
                var goal = Blocks.END_ROD.defaultBlockState().setValue(EndRodBlock.FACING, Direction.UP);
                f.level.blocks.put(POS.below(), goal);
                setting.setOptionListValue(EasyPlaceProtocol.SLAB_ONLY);
                assertTrue(plan(f, goal).isEmpty());
                setting.setOptionListValue(EasyPlaceProtocol.V2);
                assertTrue(plan(f, goal).isPresent());
                setting.setOptionListValue(EasyPlaceProtocol.V3);
                assertTrue(plan(f, goal).isPresent());
            } finally {
                setting.setOptionListValue(previous);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(enabled);
            }
        }
    }
}
