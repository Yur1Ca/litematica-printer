package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BambooLeaves;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CoralAndBambooPlacementTest {
    private static final BlockPos POS = new BlockPos(2, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void floorFanBesideWallStaysOnFloor(boolean wet) throws Exception {
        try (var f = new Fixture()) {
            var fan = wet ? Blocks.TUBE_CORAL_FAN : Blocks.DEAD_TUBE_CORAL_FAN;
            var goal = fan.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, wet);
            f.world.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.world.blocks.put(POS.east(), Blocks.STONE.defaultBlockState());
            if (wet) f.world.blocks.put(POS, Blocks.WATER.defaultBlockState());
            assertEquals(goal, f.place(POS, goal, fan.asItem()));
            f.world.blocks.remove(POS.below());
            assertTrue(f.plan(POS, goal).map(a -> a.getValidSide(f.world, POS)).isEmpty());
        }
    }

    @ParameterizedTest @EnumSource(value = Direction.class, names = {"NORTH", "SOUTH", "WEST", "EAST"})
    void wallFanUsesSchematicFacingEvenWithFloorAndOtherWalls(Direction facing) throws Exception {
        try (var f = new Fixture()) {
            for (Direction side : Direction.values()) f.world.blocks.put(POS.relative(side), Blocks.STONE.defaultBlockState());
            var goal = Blocks.DEAD_FIRE_CORAL_WALL_FAN.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, facing).setValue(BlockStateProperties.WATERLOGGED, false);
            assertEquals(goal, f.place(POS, goal, Items.DEAD_FIRE_CORAL_FAN));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void wetFanWaitsWhenOnlyADifferentFaceCanHoldIt(boolean wall) throws Exception {
        try (var f = new Fixture()) {
            var goal = wall ? Blocks.TUBE_CORAL_WALL_FAN.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST) : Blocks.TUBE_CORAL_FAN.defaultBlockState();
            f.world.blocks.put(POS, Blocks.WATER.defaultBlockState());
            f.world.blocks.put(POS.below(), (wall ? Blocks.STONE : Blocks.OAK_SLAB).defaultBlockState());
            f.world.blocks.put(POS.east(), (wall ? Blocks.OAK_SLAB : Blocks.STONE).defaultBlockState());
            assertTrue(f.plan(POS, goal).isEmpty());
        }
    }

    @Test void shootProjectionRequestsBambooAndPlantsAShoot() throws Exception {
        try (var f = new Fixture()) {
            f.world.blocks.put(POS.below(), Blocks.DIRT.defaultBlockState());
            var shoot = Blocks.BAMBOO_SAPLING.defaultBlockState();
            assertEquals(shoot, f.place(POS, shoot, Items.BAMBOO));
        }
    }

    @Test void columnKeepsFirstShootAndAcceptsVanillaGrowthAfterStacking() throws Exception {
        try (var f = new Fixture()) {
            f.world.blocks.put(POS.below(), Blocks.DIRT.defaultBlockState());
            var goal = Blocks.BAMBOO.defaultBlockState().setValue(BambooStalkBlock.AGE, 1)
                    .setValue(BambooStalkBlock.LEAVES, BambooLeaves.LARGE).setValue(BambooStalkBlock.STAGE, 1);
            var shoot = f.place(POS, goal, Items.BAMBOO);
            assertTrue(shoot.is(Blocks.BAMBOO_SAPLING));
            assertTrue(BlockMatchResult.matchesPlacementConfirmation(goal, shoot));
            f.world.blocks.put(POS, shoot);
            assertTrue(f.plan(POS, goal).isEmpty());
            var upper = f.place(POS.above(), goal, Items.BAMBOO);
            assertTrue(upper.is(Blocks.BAMBOO));
            var lower = shoot.updateShape(f.world, f.world, POS, Direction.UP, POS.above(), upper, RandomSource.create(1));
            assertTrue(lower.is(Blocks.BAMBOO));
            assertTrue(BlockMatchResult.matchesPlacement(goal, lower));
            assertTrue(BlockMatchResult.matchesPlacementConfirmation(goal, upper));
            assertTrue(BlockMatchResult.matchesPlacement(shoot, lower));
            assertFalse(BlockMatchResult.matchesPlacement(goal, Blocks.SUGAR_CANE.defaultBlockState()));
            assertFalse(BlockMatchResult.matchesPlacement(Blocks.AIR.defaultBlockState(), lower));
        }
    }

    @Test void bambooWaitsForSuitableSoilAndAnEmptyFluidState() throws Exception {
        try (var f = new Fixture()) {
            var goal = Blocks.BAMBOO.defaultBlockState();
            f.world.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            assertTrue(f.plan(POS, goal).isEmpty());
            f.world.blocks.put(POS.below(), Blocks.DIRT.defaultBlockState());
            f.world.blocks.put(POS, Blocks.WATER.defaultBlockState());
            assertTrue(f.plan(POS, goal).isEmpty());
        }
    }

    @Test void bambooUsesPhysicalPlacementWithPrecisionProtocolEnabled() throws Exception {
        try (var f = new Fixture()) {
            BedrockPlacementRegressionTest.set(f.client, net.minecraft.client.Minecraft.class, "gameDirectory", new java.io.File("."));
            var setting = fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL;
            var oldProtocol = setting.getOptionListValue();
            boolean oldEnabled = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
            try {
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(true);
                setting.setOptionListValue(EasyPlaceProtocol.V3);
                assertNotNull(LitematicaUtils.usePrecisionPlacement(POS, Blocks.PISTON.defaultBlockState()));
                assertNull(LitematicaUtils.usePrecisionPlacement(POS, Blocks.BAMBOO.defaultBlockState()));
                assertNull(LitematicaUtils.usePrecisionPlacement(POS, Blocks.BAMBOO_SAPLING.defaultBlockState()));
            } finally {
                setting.setOptionListValue(oldProtocol);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(oldEnabled);
            }
        }
    }

    private static class Fixture extends BedrockPlacementRegressionTest.Fixture {
        final LilyPadQueueRegressionTest.SurfaceLevel world = allocate(LilyPadQueueRegressionTest.SurfaceLevel.class);
        final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);
        final Guides guides = new Guides();
        final List<Runnable> restoreTags = new ArrayList<>();

        Fixture() throws Exception {
            world.blocks = new HashMap<>();
            client.level = world;
            BedrockPlacementRegressionTest.set(client.player, Entity.class, "level", world);
            schematic.states = new HashMap<>();
            tag(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER), FluidTags.WATER);
            for (var block : List.of(Blocks.DIRT, Blocks.BAMBOO_SAPLING, Blocks.BAMBOO)) {
                //#if MC >= 260100
                tag(BuiltInRegistries.BLOCK.wrapAsHolder(block), BlockTags.SUPPORTS_BAMBOO);
                //#else
                //$$ tag(BuiltInRegistries.BLOCK.wrapAsHolder(block), BlockTags.BAMBOO_PLANTABLE_ON);
                //#endif
            }
        }

        private <T> void tag(Holder<T> holder, TagKey<T> tag) throws Exception {
            var bind = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
            bind.setAccessible(true);
            var old = holder.tags().toList();
            var tags = new ArrayList<>(old);
            tags.add(tag);
            bind.invoke(holder, tags);
            restoreTags.add(() -> {
                try { bind.invoke(holder, old); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
        }

        Optional<Action> plan(BlockPos pos, BlockState goal) {
            schematic.states.put(pos, goal);
            return guides.buildAction(new SchematicBlockContext(client, world, schematic, pos));
        }

        BlockState place(BlockPos pos, BlockState goal, Item material) throws Exception {
            var action = plan(pos, goal).orElseThrow();
            assertEquals(material, action.getRequiredItems(goal.getBlock())[0]);
            var side = action.getValidSide(world, pos);
            assertNotNull(side);
            var item = (BlockItem) material;
            var context = PrinterUtils.placementInTargetCell(world, client.player, pos,
                    action.clicksSupportBlock() ? pos.relative(side) : pos, side.getOpposite(),
                    new ItemStack(item), item, action.getPlayerLook(), false);
            assertNotNull(context);
            var placement = BlockItem.class.getDeclaredMethod("getPlacementState", BlockPlaceContext.class);
            placement.setAccessible(true);
            return (BlockState) placement.invoke(item, context);
        }

        @Override public void close() throws Exception {
            try { restoreTags.forEach(Runnable::run); }
            finally { super.close(); }
        }
    }
}
