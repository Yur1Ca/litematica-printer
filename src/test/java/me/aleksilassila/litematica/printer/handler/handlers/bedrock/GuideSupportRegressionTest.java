package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.GuideRepairRegressionTest.Fixture;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.utils.minecraft.WaterSurfacePlacement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.GuideRepairRegressionTest.POS;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class GuideSupportRegressionTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    // Beds and copper statues moved to variant collections in 26.2.
    private static Block block(String path) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(path));
    }

    @Test void interactiveSupportsIncludeAllCauldronsAndBedTypes() {
        for (var block : List.of(Blocks.ENDER_CHEST, Blocks.OAK_SHELF, Blocks.DECORATED_POT,
                Blocks.CHISELED_BOOKSHELF, Blocks.RESPAWN_ANCHOR, Blocks.DAYLIGHT_DETECTOR,
                block("copper_golem_statue"), Blocks.COMPOSTER, Blocks.CANDLE_CAKE, Blocks.CAULDRON,
                Blocks.LAVA_CAULDRON, Blocks.WATER_CAULDRON, Blocks.POWDER_SNOW_CAULDRON,
                //#if MC >= 260300
                //$$ Blocks.STRAW_BED,
                //#endif
                block("white_bed"))) {
            assertTrue(Implementation.isInteractive(block), block::toString);
        }
        assertFalse(Implementation.isInteractive(Blocks.STONE));
    }

    @Test void horizontalDevicesKeepTheirLookAndPreferTheirOriginalSideOverTheFloor() throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            for (var block : List.of(Blocks.CALIBRATED_SCULK_SENSOR, Blocks.CAMPFIRE, Blocks.DECORATED_POT,
                    Blocks.OAK_SHELF, Blocks.CHISELED_BOOKSHELF, Blocks.ENDER_CHEST, block("copper_golem_statue"),
                    Blocks.BEEHIVE, Blocks.LECTERN)) {
                var goal = block.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.EAST);
                var action = f.guides.buildAction(f.context(goal, Blocks.AIR.defaultBlockState())).orElseThrow();
                var look = block == Blocks.CALIBRATED_SCULK_SENSOR || block == Blocks.CAMPFIRE
                        || block == Blocks.DECORATED_POT ? Direction.EAST : Direction.WEST;
                assertEquals(new PlayerLook(look), action.getPlayerLook(), block::toString);
                assertEquals(Direction.DOWN, action.getValidSide(f.level, POS), block::toString);
                var preferred = POS.relative(look.getOpposite());
                f.level.blocks.put(preferred, Blocks.STONE.defaultBlockState());
                assertEquals(look.getOpposite(), action.getValidSide(f.level, POS));
                f.level.blocks.remove(preferred);
            }
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
        }
    }

    @Test void airPlacementCannotRedirectAWetLadderToAnotherWall() throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        boolean skip = Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(false);
            f.level.blocks.put(POS.north(), Blocks.STONE.defaultBlockState());
            var ladder = Blocks.LADDER.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.WEST)
                    .setValue(WATERLOGGED, true);
            var context = f.context(ladder, Blocks.WATER.defaultBlockState());
            assertTrue(f.guides.buildAction(context).map(a -> a.getValidSide(f.level, POS)).isEmpty());
            f.level.blocks.put(POS.east(), Blocks.STONE.defaultBlockState());
            assertEquals(Direction.EAST, f.guides.buildAction(context).orElseThrow().getValidSide(f.level, POS));
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(skip);
        }
    }

    @Test void onlyTheMissingFaceIsAddedToEachMultifaceBlock() throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            f.level.blocks.put(POS.north(), Blocks.STONE.defaultBlockState());
            f.level.blocks.put(POS.east(), Blocks.STONE.defaultBlockState());
            for (var block : List.of(Blocks.RESIN_CLUMP, Blocks.SCULK_VEIN, Blocks.GLOW_LICHEN, Blocks.VINE)) {
                var current = block.defaultBlockState().setValue(NORTH, true);
                var goal = current.setValue(EAST, true);
                var action = f.guides.buildAction(f.context(goal, current)).orElseThrow();
                assertTrue(action.clicksSupportBlock());
                var side = action.getValidSide(f.level, POS);
                assertEquals(Direction.EAST, side);
                assertEquals(Boolean.TRUE, action.getShift());
                var support = POS.relative(side);
                var face = side.getOpposite();
                var hit = new BlockHitResult(Vec3.atCenterOf(support).relative(face, .5), face, support, false);
                var placement = new BlockPlaceContext(f.client.player, InteractionHand.MAIN_HAND,
                        block.asItem().getDefaultInstance(), hit);
                assertEquals(POS, placement.getClickedPos());
                assertEquals(goal, block.getStateForPlacement(placement));
            }
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
        }
    }

    @Test void bedsRequireAPlannedHead() throws Exception {
        try (var f = new Fixture()) {
            for (var block : List.of(
                    //#if MC >= 260300
                    //$$ Blocks.STRAW_BED,
                    //#endif
                    block("white_bed"))) {
                var foot = block.defaultBlockState().setValue(HORIZONTAL_FACING, Direction.SOUTH).setValue(BED_PART, BedPart.FOOT);
                var context = f.context(foot, Blocks.AIR.defaultBlockState());
                assertTrue(f.guides.buildAction(context).isEmpty());
                f.schematic.states = Map.of(POS, foot, POS.south(), foot.setValue(BED_PART, BedPart.HEAD));
                assertEquals(new PlayerLook(Direction.SOUTH), f.guides.buildAction(context).orElseThrow().getPlayerLook());
            }
        }
    }

    @Test void crystalsClickTheOppositeFace() throws Exception {
        try (var f = new Fixture()) {
            f.level.blocks.put(POS.west(), Blocks.STONE.defaultBlockState());
            for (var block : List.of(
                    //#if MC >= 260400
                    //$$ Blocks.ICE_CRYSTAL,
                    //#endif
                    Blocks.AMETHYST_CLUSTER)) {
                var goal = block.defaultBlockState().setValue(FACING, Direction.EAST);
                var action = f.guides.buildAction(f.context(goal, Blocks.AIR.defaultBlockState())).orElseThrow();
                assertEquals(Direction.WEST, action.getValidSide(f.level, POS));
                assertNull(action.getPlayerLook());
            }
        }
    }

    @Test void aLiveCoralSubstituteMustBeAbleToDryOut() throws Exception {
        boolean replace = Configs.Print.REPLACE_CORAL.getBooleanValue();
        var water = BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER);
        var old = water.tags().toList();
        try (var f = new Fixture()) {
            Configs.Print.REPLACE_CORAL.setBooleanValue(true);
            //#if MC < 260400
            bind(water, List.of(net.minecraft.tags.FluidTags.WATER));
            //#endif
            var goal = Blocks.DEAD_TUBE_CORAL_BLOCK;
            var context = f.context(goal.defaultBlockState(), Blocks.AIR.defaultBlockState());
            assertArrayEquals(new Item[]{goal.asItem(), Items.TUBE_CORAL_BLOCK},
                    f.guides.buildAction(context).orElseThrow().getRequiredItems(goal));
            for (var side : Direction.values()) {
                f.level.blocks.put(POS.relative(side), Blocks.OAK_SLAB.defaultBlockState().setValue(WATERLOGGED, true));
                assertArrayEquals(new Item[]{goal.asItem()}, f.guides.buildAction(context).orElseThrow().getRequiredItems(goal));
                f.level.blocks.remove(POS.relative(side));
            }
        } finally {
            bind(water, old);
            Configs.Print.REPLACE_CORAL.setBooleanValue(replace);
        }
    }

    @Test void onlyTheOverworldAndNetherIgniteAValidPortal() throws Exception {
        var obsidian = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OBSIDIAN);
        var old = obsidian.tags().toList();
        try (var f = new Fixture()) {
            //#if MC >= 260300
            //$$ bind(obsidian, List.of(BlockTags.NETHER_PORTAL_FRAME));
            //#endif
            for (int x = -1; x <= 2; x++) {
                for (int y = -1; y <= 3; y++) {
                    if (x == -1 || x == 2 || y == -1 || y == 3) {
                        f.level.blocks.put(POS.offset(x, y, 0), Blocks.OBSIDIAN.defaultBlockState());
                    }
                }
            }
            var context = f.context(Blocks.NETHER_PORTAL.defaultBlockState(), Blocks.AIR.defaultBlockState());
            for (var dimension : List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
                BedrockPlacementRegressionTest.set(f.level, Level.class, "dimension", dimension);
                assertEquals(dimension != Level.END, f.guides.buildAction(context).isPresent());
            }
        } finally {
            bind(obsidian, old);
        }
    }

    @Test void lilyPadsAimAtTheIceSurfaceAndRejectPackedIce() throws Exception {
        try (var f = new LilyPadQueueRegressionTest.SurfaceFixture()) {
            var target = new BlockPos(0, 64, 0);
            var player = f.client.player;
            BedrockPlacementRegressionTest.set(player, Entity.class, "position", new Vec3(3.5, 64, .5));
            for (var ice : List.of(
                    //#if MC >= 260400
                    //$$ Blocks.BRITTLE_ICE,
                    //#endif
                    Blocks.ICE, Blocks.FROSTED_ICE)) {
                var holder = BuiltInRegistries.BLOCK.wrapAsHolder(ice);
                var old = holder.tags().toList();
                try {
                    //#if MC >= 260100
                    bind(holder, List.of(BlockTags.SUPPORTS_LILY_PAD));
                    //#endif
                    f.surface.blocks.put(target.below(), ice.defaultBlockState());
                    var look = WaterSurfacePlacement.aim(player, f.surface, target);
                    assertEquals(Math.toDegrees(Math.atan2(1.5, 3)), look.pitch, .02);
                    assertTrue(WaterSurfacePlacement.canPlace(player, f.surface, target, look));
                    f.surface.blocks.put(target.below(), Blocks.PACKED_ICE.defaultBlockState());
                    assertFalse(WaterSurfacePlacement.canPlace(player, f.surface, target, look));
                } finally {
                    bind(holder, old);
                }
            }
        }
    }

    private static void bind(Holder<?> holder, Collection<?> tags) throws Exception {
        var method = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        method.setAccessible(true);
        method.invoke(holder, tags);
    }
}
