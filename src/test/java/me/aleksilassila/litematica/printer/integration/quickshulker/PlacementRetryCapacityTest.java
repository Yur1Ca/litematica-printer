//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEventBus;
import me.aleksilassila.litematica.printer.enums.FillBlockModeType;
import me.aleksilassila.litematica.printer.enums.FillModeFacingType;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.feature.SharedPlacementSettings;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.handler.handlers.CoverHandler;
import me.aleksilassila.litematica.printer.handler.handlers.FillHandler;
import me.aleksilassila.litematica.printer.handler.handlers.FluidHandler;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.integration.inventory.*;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static me.aleksilassila.litematica.printer.integration.quickshulker.MiningInteractionRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PlacementRetryCapacityTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    static java.util.stream.Stream<Arguments> fillDestinations() {
        return java.util.stream.Stream.of(
                Arguments.of("ordinary air", 0, Items.STONE, true, Blocks.STONE, FillModeFacingType.NONE, false, true),
                Arguments.of("one snow layer", 1, Items.STONE, true, Blocks.STONE, FillModeFacingType.NONE, false, true),
                Arguments.of("two snow layers", 2, Items.STONE, true, Blocks.STONE, FillModeFacingType.NONE, false, false),
                Arguments.of("eight snow layers", 8, Items.STONE, true, Blocks.STONE, FillModeFacingType.NONE, false, false),
                Arguments.of("stack snow", 2, Items.SNOW, true, Blocks.STONE, FillModeFacingType.DOWN, false, true),
                Arguments.of("ordinary support", 0, Items.STONE, false, Blocks.STONE, FillModeFacingType.DOWN, false, true),
                Arguments.of("outside slab merge", 0, Items.STONE_SLAB, false, Blocks.STONE_SLAB, FillModeFacingType.NONE, false, false),
                Arguments.of("alternate support", 0, Items.STONE_SLAB, false, Blocks.STONE_SLAB, FillModeFacingType.NONE, true, true),
                Arguments.of("fixed support", 0, Items.STONE_SLAB, false, Blocks.STONE_SLAB, FillModeFacingType.DOWN, true, false));
    }

    @ParameterizedTest(name = "{0}") @MethodSource("fillDestinations")
    void fillSendsOnlyHitsThatVanillaPlacesInTheSelectedCell(String name, int layers, Item material,
            boolean airClick, Block support, FillModeFacingType facing, boolean alternateSupport, boolean shouldSend) throws Exception {
        try (var f = new Fixture("fill", airClick, List.of("minecraft:snow"))) {
            var pos = BlockPos.ZERO;
            Configs.Fill.FILL_BLOCK_MODE.setOptionListValue(FillBlockModeType.HANDHELD);
            Configs.Fill.FILL_BLOCK_FACING.setOptionListValue(facing);
            f.world.state(pos, layers == 0 ? Blocks.AIR.defaultBlockState()
                    : Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers));
            f.world.state(pos.below(), support.defaultBlockState());
            if (alternateSupport) f.world.state(pos.north(), Blocks.STONE.defaultBlockState());
            f.world.setSlot(0, new ItemStack(material, 64));
            f.world.selectSlot(0);
            set(f.world.mining.player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            var firstHit = hit(airClick ? pos : pos.below(), airClick && facing == FillModeFacingType.NONE ? Direction.SOUTH : Direction.UP);
            assertEquals(shouldSend && !alternateSupport, f.placesAtTarget(firstHit));
            f.fillSingleCell(1);
            assertEquals(shouldSend ? 1 : 0, f.sent);
            if (shouldSend) {
                assertTrue(f.placesAtTarget(f.hit));
                assertEquals(alternateSupport ? pos.north() : firstHit.getBlockPos(), f.hit.getBlockPos());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"BOTTOM, true, true", "BOTTOM, false, false", "DOUBLE, true, false"})
    void editingReplacementListAllowsOnlyAValidSupportedSlabMerge(SlabType slabType, boolean holdingSlab,
                                                                   boolean shouldMerge) throws Exception {
        var replaceable = new java.util.ArrayList<String>();
        try (var f = new Fixture("fill", false, replaceable)) {
            Configs.Fill.FILL_BLOCK_MODE.setOptionListValue(FillBlockModeType.HANDHELD);
            Configs.Fill.FILL_BLOCK_FACING.setOptionListValue(FillModeFacingType.DOWN);
            var target = BlockPos.ZERO;
            var support = target.below();
            var slab = Blocks.STONE_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, slabType);
            f.world.state(target, slab);
            f.world.state(support, Blocks.STONE.defaultBlockState());
            f.world.setSlot(0, new ItemStack(holdingSlab ? Items.STONE_SLAB : Items.STONE, 16));
            f.world.inventory.selectedHand = f.world.mining.player;
            f.world.selectSlot(0);
            set(f.world.mining.player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            assertFalse(slab.canBeReplaced());
            assertEquals(shouldMerge, f.placesAtTarget(hit(support, Direction.UP)));
            assertEquals(0, f.fillSingleCell(1L));

            replaceable.add("minecraft:stone_slab");
            int offered = f.fillSingleCell(2L);
            assertEquals(shouldMerge ? 1 : 0, f.sent);
            if (shouldMerge) {
                assertEquals(1, offered);
                assertTrue(f.placesAtTarget(f.hit));
            } else if (slabType == SlabType.DOUBLE) {
                assertEquals(0, offered, "A double slab cannot be treated as a merge candidate");
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void selectingSnowWakesTheRejectedFillAndRespectsItsFacing(boolean automatic) throws Exception {
        var oldList = List.copyOf(Configs.Fill.FILL_BLOCK_LIST.getStrings());
        try (var f = new Fixture("fill", true, List.of("minecraft:snow"))) {
            Configs.Fill.FILL_BLOCK_LIST.setStrings(List.of("minecraft:stone", "minecraft:snow"));
            Configs.Fill.FILL_BLOCK_FACING.setOptionListValue(automatic ? FillModeFacingType.NONE : FillModeFacingType.UP);
            var player = f.world.mining.player;
            player.setXRot(90.0F);
            player.xRotO = 90.0F;
            assertEquals(Direction.DOWN, Direction.orderedByNearest(player)[0]);
            f.world.state(BlockPos.ZERO, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
            f.world.setSlot(0, new ItemStack(Items.STONE, 64));
            f.world.setSlot(1, new ItemStack(Items.SNOW, 64));
            f.world.selectSlot(0);
            set(f.world.mining.player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            assertEquals(1, f.fillSingleCell(1));
            for (int tick = 2; tick < 9; tick++) assertEquals(0, f.fillSingleCell(tick));
            assertEquals(0, f.sent);
            f.world.selectSlot(1);
            assertFalse(f.placesAtTarget(hit(BlockPos.ZERO, Direction.DOWN)));
            assertEquals(1, f.fillSingleCell(9));
            assertEquals(automatic ? 1 : 0, f.sent);
            if (automatic) {
                assertEquals(Direction.UP, f.hit.getDirection());
                assertTrue(f.placesAtTarget(f.hit));
            }
        } finally {
            Configs.Fill.FILL_BLOCK_LIST.setStrings(oldList);
        }
    }

    private static BlockHitResult hit(BlockPos clicked, Direction face) {
        return new BlockHitResult(Vec3.atCenterOf(clicked).relative(face, 0.5D), face, clicked, false);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void drainWakesForAnotherStackOfTheSameSlabWithDifferentBlockStateComponents(boolean water) throws Exception {
        var old = List.copyOf(Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings());
        try (var f = new Fixture("fluid", true, List.of())) {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(List.of("minecraft:stone_slab"));
            f.world.state(BlockPos.ZERO, (water ? Blocks.WATER : Blocks.LAVA).defaultBlockState());
            var plain = new ItemStack(Items.STONE_SLAB, 64);
            var custom = plain.copy();
            custom.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(BlockStateProperties.WATERLOGGED, !water));
            f.world.setSlot(0, water ? plain : custom);
            f.world.selectSlot(0);
            var player = f.world.mining.player;
            set(player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            f.fillSingleCell(1);
            assertEquals(0, f.sent);
            assertEquals(0, f.fillSingleCell(2));
            f.world.setSlot(1, water ? custom : plain);
            f.world.selectSlot(1);
            f.fillSingleCell(3);
            assertEquals(1, f.sent);
            var held = player.getMainHandItem();
            var context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, f.hit);
            var state = Blocks.STONE_SLAB.getStateForPlacement(context);
            assertTrue(held.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY)
                    .apply(state).getFluidState().isEmpty());
        } finally {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(old);
        }
    }

    static java.util.stream.Stream<Arguments> fluidDestinations() {
        return java.util.stream.Stream.of(
                Arguments.of("sand drains water", true, Blocks.WATER, Items.SAND, false, Items.SAND),
                Arguments.of("slab retains water", true, Blocks.WATER, Items.STONE_SLAB, false, null),
                Arguments.of("slab drains lava", true, Blocks.LAVA, Items.STONE_SLAB, false, Items.STONE_SLAB),
                Arguments.of("skip the lower slab and drain lava from the side", false, Blocks.LAVA, Items.STONE_SLAB, false, Items.STONE_SLAB),
                Arguments.of("no support makes a slab drain water", false, Blocks.WATER, Items.STONE_SLAB, false, null),
                Arguments.of("select the dry alternative", true, Blocks.WATER, Items.STONE_SLAB, true, Items.SAND));
    }

    @ParameterizedTest @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void drainingWaterOverStoneSkipsAnUnsupportedSapling(boolean airClick, boolean offerCobblestone) throws Exception {
        var old = List.copyOf(Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings());
        try (var f = new Fixture("fluid", airClick, List.of())) {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(offerCobblestone
                    ? List.of("minecraft:oak_sapling", "minecraft:cobblestone") : List.of("minecraft:oak_sapling"));
            f.world.state(BlockPos.ZERO, Blocks.WATER.defaultBlockState());
            f.world.state(BlockPos.ZERO.below(), Blocks.STONE.defaultBlockState());
            f.world.setSlot(0, new ItemStack(Items.OAK_SAPLING, 16));
            f.world.setSlot(1, offerCobblestone ? new ItemStack(Items.COBBLESTONE, 16) : ItemStack.EMPTY);
            var player = f.world.mining.player;
            f.world.inventory.selectedHand = player;
            f.world.selectSlot(0);
            set(player, net.minecraft.world.entity.Entity.class, "level", f.world.level);

            f.fillSingleCell(1);
            if (offerCobblestone) {
                assertEquals(1, f.sent);
                assertTrue(player.getMainHandItem().is(Items.COBBLESTONE));
                assertTrue(f.placesAtTarget(f.hit));
            } else {
                f.fillSingleCell(2);
                assertEquals(0, f.sent);
            }
        } finally {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(old);
        }
    }

    @ParameterizedTest @CsvSource({"1,true", "1,false", "10,true", "10,false"})
    void drainUsesLocalDryStackBeforeRequestingAbsentSand(int sourceSlot, boolean holdingSlab) throws Exception {
        var old = List.copyOf(Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings());
        boolean wasWorking = Configs.Core.WORK_SWITCH.getBooleanValue();
        try (var inventory = new MaterialSelectionFixture();
             var loader = fluidWithPickSlotAccess(inventory);
             var f = new Fixture("fluid", true, List.of(), loader.loadClass(FluidHandler.class.getName()))) {
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(List.of("minecraft:stone_slab", "minecraft:sand"));
            f.world.state(BlockPos.ZERO, Blocks.WATER.defaultBlockState());
            f.world.setSlot(0, new ItemStack(holdingSlab ? Items.STONE_SLAB : Items.DIRT, 64));
            var dry = new ItemStack(Items.STONE_SLAB, 64);
            dry.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(BlockStateProperties.WATERLOGGED, false));
            f.world.setSlot(sourceSlot, dry);
            var player = f.world.mining.player;
            f.world.inventory.selectedHand = player;
            f.world.selectSlot(0);
            set(player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            set(player, net.minecraft.world.entity.player.Player.class, "inventoryMenu",
                    new net.minecraft.world.inventory.InventoryMenu(player.getInventory(), true, player));
            player.containerMenu = player.inventoryMenu;
            f.world.mining.client.gameMode = inventory.client.gameMode;
            set(RuntimeAccess.get(), PrinterRuntime.class, "materialRequests", inventory.runtime.materialRequests());
            f.fillSingleCell(1);
            assertTrue(inventory.requests.isEmpty(), () -> "External restock: " + inventory.requests);
            if (sourceSlot == 10) {
                var guard = RuntimeAccess.get().inventorySwitchGuard();
                assertTrue(guard.isWaiting());
                assertTrue(f.retries().contains(BlockPos.ZERO));
                f.fillSingleCell(2);
                assertEquals(0, f.sent);
                assertEquals(List.of("swap:10:2"), inventory.traffic);
                f.world.setSlot(2, dry);
                f.world.setSlot(10, ItemStack.EMPTY);
                f.world.selectSlot(2);
                assertTrue(guard.confirmReceipt(guard.receipt()));
                f.fillSingleCell(3);
            }
            assertSame(dry, player.getMainHandItem());
            assertEquals(1, f.sent);
            assertEquals(sourceSlot == 10 ? List.of("swap:10:2") : List.of(), inventory.traffic);
            assertTrue(inventory.requests.isEmpty());
        } finally {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(old);
            Configs.Core.WORK_SWITCH.setBooleanValue(wasWorking);
        }
    }

    // Load the handler against the same pick-slot Mixin substitutes as the survival inventory fixture.
    private static URLClassLoader fluidWithPickSlotAccess(MaterialSelectionFixture inventory) {
        var type = FluidHandler.class;
        return new URLClassLoader(new URL[]{type.getProtectionDomain().getCodeSource().getLocation()},
                inventory.selector.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(type.getName()) && !name.startsWith(type.getName() + "$")) return super.loadClass(name, resolve);
                var loaded = findLoadedClass(name);
                if (loaded == null) loaded = findClass(name);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        };
    }

    @ParameterizedTest(name = "{0}") @MethodSource("fluidDestinations")
    void drainChangesOnlyTheTargetFluidIntoADryBlock(String name, boolean airClick, Block fluid,
            Item first, boolean offerSand, Item expected) throws Exception {
        var old = List.copyOf(Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings());
        try (var f = new Fixture("fluid", airClick, List.of())) {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(offerSand ? List.of("minecraft:stone_slab", "minecraft:sand")
                    : List.of(first == Items.SAND ? "minecraft:sand" : "minecraft:stone_slab"));
            var target = BlockPos.ZERO;
            f.world.state(target, fluid.defaultBlockState());
            f.world.state(target.below(), Blocks.STONE_SLAB.defaultBlockState());
            f.world.state(target.north(), Blocks.STONE.defaultBlockState());
            f.world.setSlot(0, new ItemStack(first, 64));
            if (offerSand) f.world.setSlot(1, new ItemStack(Items.SAND, 64));
            f.world.inventory.selectedHand = f.world.mining.player;
            f.world.selectSlot(0);
            var player = f.world.mining.player;
            set(player, net.minecraft.world.entity.Entity.class, "level", f.world.level);
            f.fillSingleCell(1);
            assertEquals(expected == null ? 0 : 1, f.sent);
            if (expected == null) {
                for (int tick = 2; tick <= 5; tick++) assertEquals(0, f.fillSingleCell(tick));
                assertTrue(f.retries().isEmpty());
            } else {
                var held = player.getMainHandItem();
                assertTrue(held.is(expected));
                var context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, f.hit);
                var blockItem = (BlockItem) held.getItem();
                var placement = blockItem.updatePlacementContext(context);
                assertTrue(context.canPlace());
                assertNotNull(placement);
                assertEquals(target, placement.getClickedPos());
                var result = blockItem.getBlock().getStateForPlacement(placement);
                assertNotNull(result);
                assertTrue(result.getFluidState().isEmpty());
            }
        } finally {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(old);
        }
    }

    @Test
    void newSupportWakesAnUnchangedSourceInACompletedDrainSelection() throws Exception {
        var oldMaterials = List.copyOf(Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings());
        var oldFluids = List.copyOf(Configs.Fluid.FLUID_LIST.getStrings());
        try (var f = new Fixture("fluid", false, List.of())) {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(List.of("minecraft:stone"));
            Configs.Fluid.FLUID_LIST.setStrings(List.of("minecraft:water"));
            var target = BlockPos.ZERO;
            var support = target.below();
            var source = Blocks.WATER.defaultBlockState();
            f.world.state(target, source);
            f.world.state(support, Blocks.AIR.defaultBlockState());
            f.world.setSlot(0, new ItemStack(Items.STONE, 16));
            f.world.inventory.selectedHand = f.world.mining.player;
            f.world.selectSlot(0);
            set(f.world.mining.player, net.minecraft.world.entity.Entity.class, "level", f.world.level);

            assertEquals(0, f.fillSingleCell(1L));
            assertTrue(f.retries().isEmpty(), "An unsupported source never entered the retry queue");
            f.world.state(support, Blocks.STONE.defaultBlockState());
            f.scan.invalidate(support); // Only the outside support changes; the selected water remains untouched.
            assertEquals(1, f.fillSingleCell(2L), "The support update must wake the selected source before periodic repair");
            assertEquals(source, f.world.level.getBlockState(target));
            assertEquals(1, f.sent);
            assertTrue(f.placesAtTarget(f.hit), "The support click must still resolve to the selected source cell");
        } finally {
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.setStrings(oldMaterials);
            Configs.Fluid.FLUID_LIST.setStrings(oldFluids);
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void drainageChecksGravityBeforePickingSand(boolean airClick, boolean hasStone) throws Exception {
        var materials = Configs.Fluid.FLUID_REPLACE_BLOCK_LIST;
        var oldMaterials = List.copyOf(materials.getStrings());
        var gravityCheck = Configs.Placement.FALLING_CHECK;
        boolean oldGravityCheck = gravityCheck.getBooleanValue();
        try (var fixture = new Fixture("fluid", airClick, List.of())) {
            gravityCheck.setBooleanValue(true);
            materials.setStrings(hasStone ? List.of("minecraft:sand", "minecraft:stone") : List.of("minecraft:sand"));
            var target = BlockPos.ZERO;
            var support = target.below();
            fixture.world.state(target, Blocks.WATER.defaultBlockState());
            fixture.world.state(support, Blocks.WATER.defaultBlockState());
            fixture.world.state(target.north(), Blocks.STONE.defaultBlockState());
            fixture.world.inventory.selectedHand = fixture.world.mining.player;
            fixture.world.setSlot(0, new ItemStack(Items.SAND, 16));
            fixture.world.setSlot(1, hasStone ? new ItemStack(Items.STONE, 16) : ItemStack.EMPTY);
            fixture.world.selectSlot(0);
            set(fixture.world.mining.player, net.minecraft.world.entity.Entity.class, "level", fixture.world.level);

            fixture.fillSingleCell(1);
            assertEquals(hasStone ? 1 : 0, fixture.sent);
            if (!hasStone) {
                fixture.world.state(support, Blocks.STONE.defaultBlockState());
                fixture.scan.invalidate(support);
                fixture.fillSingleCell(2);
                assertEquals(1, fixture.sent, "Support alone must wake the waiting source");
            }
            assertTrue(fixture.world.mining.player.getMainHandItem().is(hasStone ? Items.STONE : Items.SAND));
            assertTrue(fixture.placesAtTarget(fixture.hit));
        } finally {
            gravityCheck.setBooleanValue(oldGravityCheck);
            materials.setStrings(oldMaterials);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"fill", "cover", "fluid"})
    void observedCompletionWithoutAnUpdateReleasesThePositionForFutureWork(String mode) throws Exception {
        try (var f = new Fixture(mode)) {
            var pos = BlockPos.ZERO;
            var target = f.world.level.getBlockState(pos);
            f.world.setSlot(0, new ItemStack(Items.STONE, 64));
            f.world.selectSlot(0);
            f.tick(1);
            f.execute(pos);
            assertTrue(f.inFlight().contains(pos));

            f.world.state(pos, Blocks.STONE.defaultBlockState());
            f.tick(2);
            f.refreshTargets();
            assertFalse(f.inFlight().contains(pos), "Local completion must release the send even without a packet event");
            assertFalse(f.retries().contains(pos));

            f.world.state(pos, target);
            f.tick(3);
            f.execute(pos);
            assertEquals(2, f.sent, "A later target at the same coordinate can be placed again");
        }
    }

    @Test
    void retainedWaterThatBecomesWaterloggedCannotRedirectPlacementOutsideTheSelection() throws Exception {
        try (var f = new Fixture("fluid")) {
            var pos = BlockPos.ZERO;
            f.world.setSlot(0, ItemStack.EMPTY);
            f.world.selectSlot(0);
            f.tick(1);
            f.execute(pos);
            assertTrue(f.retries().contains(pos));

            var waterlogged = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
            f.world.state(pos, waterlogged);
            f.world.state(pos.below(), Blocks.AIR.defaultBlockState());
            RuntimeAccess.get().events().publish(new RuntimeEvent.BlockUpdated(pos.getX(), pos.getY(), pos.getZ()));
            f.world.setSlot(0, new ItemStack(Items.STONE, 64));
            f.world.selectSlot(0);
            f.tick(2);
            f.refreshTargets();
            assertFalse(f.retries().contains(pos), "A solid waterlogged cell cannot be drained by placing a block");
            for (BlockPos offered : f.positions()) assertNotEquals(pos, offered);
            f.execute(pos); // A previously offered candidate must also recheck the live block at dispatch.
            assertEquals(0, f.sent, "Vanilla would redirect the downward click to the air below the selection");

            f.world.state(pos, Blocks.WATER.defaultBlockState());
            f.execute(pos);
            assertEquals(1, f.sent, "An actual water target remains fillable");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"fill", "cover", "fluid"})
    void retainedRetriesOutsideTheWorkAreaDoNotReadTheWorldOnEveryTick(String mode) throws Exception {
        try (var f = new Fixture(mode)) {
            for (int x = 128; x < 1152; x++) f.retries().add(new BlockPos(x, 0, 80));
            f.world.level.observedReads = new java.util.HashSet<>();
            f.tick(1);
            f.refreshTargets();
            assertTrue(f.world.level.observedReads.isEmpty(), "Idle maintenance must not recheck distant retries");
            assertEquals(1024, f.retries().size(), "Leaving range does not discard retries");

            var near = BlockPos.ZERO;
            f.retries().add(near);
            f.world.state(near, Blocks.STONE.defaultBlockState());
            for (BlockPos offered : f.positions()) assertNotEquals(near, offered);
            assertFalse(f.retries().contains(near), "A retained coordinate must still be rechecked when it is considered again");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"fill", "cover", "fluid"})
    void missingMaterialRetriesStayBoundedAndEvictedCoordinatesReenterOnInventoryWakeup(String mode) throws Exception {
        try (var f = new Fixture(mode)) {
            int offered = 0;
            for (int tick = 1; tick <= 3; tick++) {
                f.tick(tick);
                for (BlockPos pos : f.positions()) {
                    f.execute(pos);
                    offered++;
                }
            }
            assertTrue(offered > 1024, "The real handler must have encountered more targets than the retained retry capacity");
            assertTrue(f.retries().size() <= 1024, "Missing material cannot retain the whole selected volume as retries");
            assertFalse(f.retries().contains(BlockPos.ZERO), "The oldest offered retry must yield bounded delivery ownership");
            assertEquals(0, f.sent);
            long dirty = f.scan.dirtyVersion();

            f.world.setSlot(0, new ItemStack(Items.STONE, 64));
            f.world.selectSlot(0);
            f.tick(4);
            Method wake = FeatureModuleBase.class.getDeclaredMethod("onInventoryAvailabilityChanged");
            wake.setAccessible(true);
            wake.invoke(f.handler);
            var resumed = f.positions().iterator();
            assertTrue(resumed.hasNext());
            BlockPos recovered = resumed.next();
            assertEquals(BlockPos.ZERO, recovered, "Inventory wakeup must recover an evicted target at its original rank");
            f.execute(recovered);

            assertEquals(1, f.sent);
            assertTrue(f.inFlight().contains(recovered), "A real sent action keeps its confirmation ownership");
            assertEquals(dirty, f.scan.dirtyVersion(), "Retry eviction is not world completion or invalidation");
            assertTrue(f.retries().size() <= 1024);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"fill", "cover", "fluid"})
    void capacityEvictionReoffersTheEarliestTargetWithoutResetOrInventoryWakeup(String mode) throws Exception {
        try (var f = new Fixture(mode)) {
            ScanCandidateIterable lastSource = null;
            int nextTick = 1;
            for (; nextTick <= 12; nextTick++) {
                f.tick(nextTick);
                var source = f.positions();
                lastSource = assertInstanceOf(ScanCandidateIterable.class, source);
                for (BlockPos pos : source) f.execute(pos);
                if (f.scan.metricsFor(mode).completedPasses() > 0) {
                    nextTick++;
                    break;
                }
            }
            assertTrue(f.scan.metricsFor(mode).completedPasses() > 0,
                    "The original cold offer pass has actually completed");
            assertEquals(ScanAvailability.PAUSED, lastSource.availability(),
                    "Unowned reoffers remain pending for a later delivery iterator after the cold pass completes");
            assertFalse(f.retries().contains(BlockPos.ZERO), "This recovery must concern an evicted delivery reference");
            assertTrue(f.retries().size() <= 1024);
            long dirty = f.scan.dirtyVersion();
            f.world.setSlot(0, new ItemStack(Items.STONE, 64));
            f.world.selectSlot(0);
            BlockPos recovered = null;
            int laterOffers = 0;
            for (int tick = nextTick; tick < nextTick + 16 && recovered == null; tick++) {
                f.tick(tick);
                for (BlockPos pos : f.positions()) {
                    laterOffers++;
                    if (pos.equals(BlockPos.ZERO)) { recovered = pos; break; }
                }
            }
            assertNotNull(recovered,
                    "An evicted fact must regain delivery in a finite follow-up before repair, without reset or inventory hook; "
                            + "laterOffers=" + laterOffers + "; " + f.deliveryState(mode));
            f.execute(recovered);
            assertEquals(1, f.sent);
            assertTrue(f.inFlight().contains(recovered));
            assertEquals(dirty, f.scan.dirtyVersion());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final MineCandidateRefreshFixture world = new MineCandidateRefreshFixture(false);
        final Object oldInventoryClient = get(null, InventoryUtils.class, "client");
        final Object oldFillMode = Configs.Fill.FILL_BLOCK_MODE.getOptionListValue();
        final Object oldCoverMode = Configs.Cover.COVER_BLOCK_MODE.getOptionListValue();
        final boolean oldEnabled = Configs.Core.WORK_SWITCH.getBooleanValue();
        final fi.dy.masa.malilib.config.IConfigOptionListEntry oldMode = Configs.Core.WORK_MODE.getOptionListValue();
        final fi.dy.masa.malilib.config.IConfigOptionListEntry oldFeature = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        BooleanSupplier queueValidity;
        final Object oldFacing = Configs.Fill.FILL_BLOCK_FACING.getOptionListValue();
        final PrinterBox box = new PrinterBox(0, 0, 0, 31, 0, 47);
        final ScanEngine scan;
        final FeatureModuleBase handler;
        final Method positions;
        final Method execute;
        int sent;
        BlockHitResult hit;

        Fixture(String mode) throws Exception {
            this(mode, true, List.of());
        }

        Fixture(String mode, boolean airClick, List<String> replaceable) throws Exception {
            this(mode, airClick, replaceable, FluidHandler.class);
        }

        Fixture(String mode, boolean airClick, List<String> replaceable, Class<?> fluidType) throws Exception {
            set(world.mining.player, net.minecraft.world.entity.Entity.class, "blockPosition", BlockPos.ZERO);
            set(world.level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
            set(null, InventoryUtils.class, "client", world.mining.client);
            Configs.Fill.FILL_BLOCK_MODE.setOptionListValue(FillBlockModeType.BLOCKLIST);
            Configs.Cover.COVER_BLOCK_MODE.setOptionListValue(FillBlockModeType.BLOCKLIST);
            if (mode.equals("cover")) {
                Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.COVER);
                Configs.Core.WORK_SWITCH.setBooleanValue(true);
            }
            Configs.Fill.FILL_BLOCK_FACING.setOptionListValue(FillModeFacingType.NORTH);
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                world.state(new BlockPos(x, 0, z), (mode.equals("fluid") ? Blocks.WATER : Blocks.AIR).defaultBlockState());
                world.state(new BlockPos(x, -1, z), Blocks.STONE.defaultBlockState());
            }
            var cache = new ScanCache();
            Object budget = get(cache, ScanCache.class, "budget");
            set(budget, budget.getClass(), "nanoClock", (LongSupplier) () -> 0L);
            scan = new ScanEngine(() -> RuntimeEpoch.INITIAL, () -> world.level, cache);
            var runtime = RuntimeAccess.get();
            set(runtime, PrinterRuntime.class, "events", new RuntimeEventBus());
            set(runtime, PrinterRuntime.class, "timing", RuntimeTiming.disabled());
            set(runtime, PrinterRuntime.class, "scanEngine", scan);
            set(runtime, PrinterRuntime.class, "actionBroker", new ActionBroker(() -> RuntimeEpoch.INITIAL, () -> null, null));
            set(runtime, PrinterRuntime.class, "cooldownUtils", new CooldownUtils());
            set(runtime, PrinterRuntime.class, "hudStats", new HudStatsManager(world.mining.client, () -> world.level.tick));
            set(runtime, PrinterRuntime.class, "missingMaterials", new MissingMaterialTracker());
            set(runtime, PrinterRuntime.class, "litematica", new LitematicaAdapter());
            set(runtime, PrinterRuntime.class, "inventoryAvailability", new InventoryAvailabilityTracker());
            set(runtime, PrinterRuntime.class, "inventorySwitchGuard", new InventorySwitchGuard(world.mining.client, () -> world.level.tick));
            set(runtime, PrinterRuntime.class, "materialRequests", new MaterialRequestCoordinator(List.of(new InventoryProvider() {
                @Override public String id() { return "unavailable-test"; }
                @Override public MaterialReservation request(MaterialRequest request) {
                    return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
                }
            })));
            SharedPlacementSettings settings = new SharedPlacementSettings() {
                @Override public boolean placeInAir() { return airClick; }
                @Override public List<String> replaceableList() { return replaceable; }
            };
            handler = switch (mode) {
                case "fill" -> new FillHandler(runtime, settings);
                case "cover" -> new CoverHandler(runtime);
                default -> (FeatureModuleBase) fluidType.getConstructor(PrinterRuntime.class, SharedPlacementSettings.class)
                        .newInstance(runtime, settings);
            };
            Class<?> type = handler.getClass();
            if (handler instanceof FillHandler) set(handler, type, "fillModeItemList", new Item[]{Items.STONE});
            else if (handler instanceof CoverHandler) set(handler, type, "coverItems", new Item[]{Items.STONE});
            else {
                set(handler, type, "fluids", Set.of(Fluids.WATER));
                set(handler, type, "fillItemArray", new Item[]{Items.STONE});
            }
            ActionPort actions = (ActionPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ActionPort.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("queueClick")) {
                            queueValidity = null;
                            hit = hit((BlockPos) args[0], (Direction) args[1]);
                            return true;
                        }
                        if (method.getName().equals("setQueueValidity")) {
                            queueValidity = (BooleanSupplier) args[0];
                            return true;
                        }
                        if (method.getName().equals("sendQueue")) {
                            if (queueValidity != null && !queueValidity.getAsBoolean()) {
                                return ActionPort.SendResult.NO_QUEUED_ACTION;
                            }
                            sent++;
                            return ActionPort.SendResult.SENT;
                        }
                        return method.getReturnType() == boolean.class ? false : null;
                    });
            set(handler, FeatureModuleBase.class, "actionBroker", actions);
            handler.playerInteractionBox.set(box);
            positions = type.getDeclaredMethod("getIterationPositions", PrinterBox.class);
            positions.setAccessible(true);
            execute = type.getDeclaredMethod("executeIteration", BlockPos.class, AtomicReference.class);
            execute.setAccessible(true);
        }

        boolean placesAtTarget(BlockHitResult hit) {
            var player = world.mining.player;
            var stack = player.getMainHandItem();
            var context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
            var placement = ((BlockItem) stack.getItem()).updatePlacementContext(context);
            return context.canPlace() && placement != null && placement.getClickedPos().equals(BlockPos.ZERO);
        }

        @SuppressWarnings("unchecked")
        int fillSingleCell(long tick) throws Exception {
            tick(tick);
            var preprocess = handler.getClass().getDeclaredMethod("preprocess");
            preprocess.setAccessible(true);
            preprocess.invoke(handler);
            int offered = 0;
            for (var pos : (Iterable<BlockPos>) positions.invoke(handler, new PrinterBox(0, 0, 0, 0, 0, 0))) {
                offered++;
                execute(pos);
            }
            return offered;
        }

        void tick(long tick) { world.level.tick = tick; scan.beginTick(world.level, null, tick); }
        void refreshTargets() throws Exception {
            Method refresh = handler.getClass().getDeclaredMethod("refreshTargetStates");
            refresh.setAccessible(true);
            refresh.invoke(handler);
        }
        @SuppressWarnings("unchecked") Iterable<BlockPos> positions() throws Exception { return (Iterable<BlockPos>) positions.invoke(handler, box); }
        void execute(BlockPos pos) throws Exception { execute.invoke(handler, pos, new AtomicReference<>(false)); }
        @SuppressWarnings("unchecked") Set<BlockPos> retries() throws Exception { return (Set<BlockPos>) get(handler, handler.getClass(), "retryTargets"); }
        @SuppressWarnings("unchecked") Set<BlockPos> inFlight() throws Exception { return (Set<BlockPos>) get(handler, handler.getClass(), "inFlightTargets"); }
        @SuppressWarnings("unchecked") String deliveryState(String owner) throws Exception {
            Object cache = get(scan, ScanEngine.class, "cache");
            Object store = get(cache, ScanCache.class, "sessions");
            var sessions = (java.util.Map<String, ?>) get(store, store.getClass(), "sessions");
            var entry = sessions.entrySet().stream().filter(item -> item.getKey().startsWith(owner + ":")).findFirst().orElseThrow();
            Object session = entry.getValue();
            var dirty = (it.unimi.dsi.fastutil.longs.LongSet) get(session, session.getClass(), "dirtyPositionKeys");
            var offered = (it.unimi.dsi.fastutil.longs.LongSet) get(session, session.getClass(), "offeredDirtyPositions");
            return entry.getKey() + ": dirtyZERO=" + dirty.contains(BlockPos.ZERO.asLong())
                    + ", offeredZERO=" + offered.contains(BlockPos.ZERO.asLong())
                    + ", deferred=" + get(session, session.getClass(), "deferredDirtyRescan")
                    + ", exhausted=" + get(session, session.getClass(), "exhaustedUntilTick");
        }
        @Override public void close() throws Exception {
            if (handler instanceof CoverHandler) {
                Configs.Core.WORK_SWITCH.setBooleanValue(oldEnabled);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldFeature);
                Configs.Core.WORK_MODE.setOptionListValue(oldMode);
            }
            Configs.Fill.FILL_BLOCK_MODE.setOptionListValue((fi.dy.masa.malilib.config.IConfigOptionListEntry) oldFillMode);
            Configs.Cover.COVER_BLOCK_MODE.setOptionListValue((fi.dy.masa.malilib.config.IConfigOptionListEntry) oldCoverMode);
            Configs.Fill.FILL_BLOCK_FACING.setOptionListValue((fi.dy.masa.malilib.config.IConfigOptionListEntry) oldFacing);
            set(null, InventoryUtils.class, "client", oldInventoryClient);
            world.close();
        }
    }
}
//#endif
