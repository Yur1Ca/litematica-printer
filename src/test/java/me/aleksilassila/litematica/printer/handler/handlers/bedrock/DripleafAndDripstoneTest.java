package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static net.minecraft.world.level.block.PointedDripstoneBlock.THICKNESS;
import static net.minecraft.world.level.block.PointedDripstoneBlock.TIP_DIRECTION;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;
import static org.junit.jupiter.api.Assertions.*;

class DripleafAndDripstoneTest {
    private static final BlockPos POS = new BlockPos(3, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void dryDripleafStartsAsALeafAndConvertsOnlyAfterStacking() throws Exception {
        var dirt = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.DIRT);
        var oldTags = dirt.tags().toList();
        var bind = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        bind.setAccessible(true);
        boolean oldBreak = Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue();
        boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(true);
            //#if MC >= 260100
            bind.invoke(dirt, List.of(BlockTags.SUPPORTS_BIG_DRIPLEAF));
            //#else
            //$$ bind.invoke(dirt, List.of(BlockTags.BIG_DRIPLEAF_PLACEABLE));
            //#endif
            var leaf = Blocks.BIG_DRIPLEAF.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.EAST);
            var stem = Blocks.BIG_DRIPLEAF_STEM.withPropertiesOf(leaf);
            f.schematic.states.put(POS, stem);
            f.world.blocks.put(POS.below(), Blocks.DIRT.defaultBlockState());
            assertTrue(f.plan(POS).isEmpty());
            f.schematic.states.put(POS.above(), leaf);
            assertTrue(f.plan(POS.above()).isEmpty());
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            assertEquals(Boolean.TRUE, f.plan(POS).orElseThrow().getShift());
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            assertNull(f.plan(POS).orElseThrow().getShift());
            var lower = f.place(POS);
            assertEquals(leaf, lower);
            f.world.blocks.put(POS, lower);
            assertTrue(f.plan(POS).isEmpty());
            assertFalse(f.runtime.interactionUtils().isBreakPending(POS));
            var upper = f.place(POS.above());
            assertEquals(leaf, upper);
            assertEquals(stem, lower.updateShape(f.world, f.world, POS, Direction.UP, POS.above(), upper, RandomSource.create(1)));
        } finally {
            bind.invoke(dirt, oldTags);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
            Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(oldBreak);
        }
    }

    @Test void stackingMustNotInheritTheWrongDirectionWithoutADirectionalProtocol() throws Exception {
        try (var f = new Fixture()) {
            BedrockPlacementRegressionTest.set(f.client, Minecraft.class, "gameDirectory", new java.io.File("."));
            var setting = fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL;
            var oldProtocol = setting.getOptionListValue();
            boolean enabled = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
            try {
                var leaf = Blocks.BIG_DRIPLEAF.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.EAST);
                var stem = Blocks.BIG_DRIPLEAF_STEM.withPropertiesOf(leaf);
                f.schematic.states.put(POS.below(), stem);
                f.schematic.states.put(POS, stem);
                f.schematic.states.put(POS.above(), leaf);
                for (var lower : List.of(leaf, stem)) {
                    Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
                    f.world.blocks.put(POS.below(), lower);
                    assertEquals(leaf, f.place(POS));
                    f.world.blocks.put(POS.below(), lower.setValue(HORIZONTAL_FACING, Direction.WEST));
                    assertTrue(f.plan(POS).isEmpty());
                    Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(true);
                    setting.setOptionListValue(EasyPlaceProtocol.SLAB_ONLY);
                    assertTrue(f.plan(POS).isEmpty());
                    setting.setOptionListValue(EasyPlaceProtocol.V2);
                    assertTrue(f.plan(POS).isPresent());
                    setting.setOptionListValue(EasyPlaceProtocol.V3);
                    assertTrue(f.plan(POS).isPresent());
                }
            } finally {
                setting.setOptionListValue(oldProtocol);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(enabled);
            }
        }
    }

    //#if MC == 260100 || MC == 260300
    @Test void wetTemporaryLeafNeedsNeitherIceNorRemoval() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var leaf = Blocks.BIG_DRIPLEAF.defaultBlockState().setValue(WATERLOGGED, true);
            f.setSchematicTarget(POS, Blocks.BIG_DRIPLEAF_STEM.withPropertiesOf(leaf));
            f.setSchematicTarget(POS.above(), leaf);
            f.setCurrentState(POS, leaf);
            assertFalse(f.build(POS).handled());
            assertTrue(new Guides().buildAction(f.context(POS)).isEmpty());
            assertFalse(f.runtime.interactionUtils().isBreakPending(POS));
        }
    }
    //#endif

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void secondTipUsesVanillaSneakForSeparateOrMergedTips(boolean air) throws Exception {
        boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        boolean oldSneak = Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue();
        //#if MC >= 260200
        //$$ var spike = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.POINTED_DRIPSTONE);
        //$$ var oldTags = spike.tags().toList();
        //$$ var bind = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        //$$ bind.setAccessible(true);
        //#endif
        try (var f = new Fixture()) {
            //#if MC >= 260200
            //$$ bind.invoke(spike, List.of(BlockTags.SPELEOTHEMS));
            //#endif
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(false);
            for (var direction : List.of(Direction.DOWN, Direction.UP)) {
                var tip = Blocks.POINTED_DRIPSTONE.defaultBlockState().setValue(TIP_DIRECTION, direction);
                f.world.blocks.put(POS.relative(direction.getOpposite()), Blocks.STONE.defaultBlockState());
                f.world.blocks.put(POS.relative(direction), tip.setValue(TIP_DIRECTION, direction.getOpposite()));
                f.schematic.states.put(POS, tip);
                assertEquals(tip, f.place(POS));
                var merge = tip.setValue(THICKNESS, THICKNESS.getValue("tip_merge").orElseThrow());
                f.schematic.states.put(POS, merge);
                assertEquals(merge, f.place(POS));
            }
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(true);
            assertTrue(f.plan(POS).isEmpty());
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(oldSneak);
            //#if MC >= 260200
            //$$ bind.invoke(spike, oldTags);
            //#endif
        }
    }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        final LilyPadQueueRegressionTest.SurfaceLevel world = allocate(LilyPadQueueRegressionTest.SurfaceLevel.class);
        final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);
        final Guides guides = new Guides();

        Fixture() throws Exception {
            world.blocks = new HashMap<>();
            schematic.states = new HashMap<>();
        }

        Optional<Action> plan(BlockPos pos) {
            return guides.buildAction(new SchematicBlockContext(client, world, schematic, pos));
        }

        BlockState place(BlockPos pos) {
            var action = plan(pos).orElseThrow();
            var side = action.getValidSide(world, pos);
            var clicked = action.clicksSupportBlock() ? pos.relative(side) : pos;
            var item = (BlockItem) action.getRequiredItems(schematic.getBlockState(pos).getBlock())[0];
            var hit = new BlockHitResult(Vec3.atCenterOf(clicked).relative(side.getOpposite(), 0.5), side.getOpposite(), clicked, false);
            var placement = new BlockPlaceContext(world, null, InteractionHand.MAIN_HAND, item.getDefaultInstance(), hit) {
                @Override public Direction getHorizontalDirection() { return Direction.fromYRot(action.getPlayerLook().yaw); }
                @Override public Direction getNearestLookingVerticalDirection() {
                    return action.getPlayerLook().pitch > 0 ? Direction.DOWN : Direction.UP;
                }
                @Override public boolean isSecondaryUseActive() { return Boolean.TRUE.equals(action.getShift()); }
            };
            assertEquals(pos, placement.getClickedPos());
            return item.getBlock().getStateForPlacement(placement);
        }
    }
}
