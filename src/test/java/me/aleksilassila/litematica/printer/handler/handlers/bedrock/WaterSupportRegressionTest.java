//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.world.WorldSchematic;
import fi.dy.masa.malilib.util.restrictions.UsageRestriction;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintWorkflowScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.WaterPrintTask;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
//#if MC >= 260300
//$$ import net.minecraft.tags.BlockTags;
//$$ import net.minecraft.world.level.block.Block;
//#endif
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Runs the water workflow and scheduler against real block states, with only the client boundary replaced. */
public class WaterSupportRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);

    @BeforeAll public static void bootstrapWater() { bootstrap(); }

    @ParameterizedTest
    @CsvSource({"NORTH,false", "NORTH,true", "SOUTH,false", "SOUTH,true",
            "WEST,false", "WEST,true", "EAST,false", "EAST,true"})
    void laddersUseTheWallBehindTheirFacingWithOrWithoutWater(Direction facing, boolean waterlogged) throws Exception {
        boolean oldAirPlacement = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new WaterFixture()) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            var guides = new me.aleksilassila.litematica.printer.guide.Guides();
            var wall = POS.relative(facing.getOpposite());
            var goal = Blocks.LADDER.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                    .setValue(BlockStateProperties.WATERLOGGED, waterlogged);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, (waterlogged ? Blocks.WATER : Blocks.AIR).defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertTrue(guides.buildAction(f.context(POS))
                    .map(action -> action.getValidSide(f.level, POS)).isEmpty());

            f.level.blocks.put(wall, Blocks.STONE.defaultBlockState());
            var action = guides.buildAction(f.context(POS)).orElseThrow();
            assertEquals(facing.getOpposite(), action.getValidSide(f.level, POS));
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAirPlacement);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void naturalSourceGetsOneFluidUpdateBeforeIce(boolean sourceAppears) throws Exception {
        try (var f = new WaterFixture()) {
            var source = Blocks.WATER.defaultBlockState();
            var flow = source.setValue(BlockStateProperties.LEVEL, 1);
            f.level.blocks.put(POS.north(), source);
            f.level.blocks.put(POS.east(), source);
            f.level.blocks.put(POS, flow);
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            for (long tick = 1; tick <= 5; tick++) {
                f.observe(POS, tick, sourceAppears ? source : flow);
                if (sourceAppears) {
                    assertSame(PrintTaskBuildResult.PASS, f.build(POS));
                    return;
                }
                assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            }
            for (long tick : new long[]{6, 7, 25}) {
                f.observe(POS, tick, flow);
                assertTrue(f.build(POS).hasAction(), "Repeated wakes must not restart the wait for natural water");
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void naturalSourceCanFormAboveWaterloggedScaffolding(boolean sourceAppears) throws Exception {
        try (var f = new WaterFixture()) {
            var source = Blocks.WATER.defaultBlockState();
            var flow = source.setValue(BlockStateProperties.LEVEL, 1);
            f.setSchematicTarget(POS, Blocks.OAK_LEAVES.defaultBlockState()
                    .setValue(BlockStateProperties.WATERLOGGED, true));
            f.setCurrentState(POS.below(), Blocks.SCAFFOLDING.defaultBlockState()
                    .setValue(BlockStateProperties.WATERLOGGED, true));
            f.setCurrentState(POS.north(), source);
            f.setCurrentState(POS.south(), source);
            f.setCurrentState(POS, flow);

            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertTrue(f.workflows.isActiveTaskPos(POS));
            assertFalse(f.workflows.hasReadyWorkflow());
            f.observe(POS, sourceAppears ? 2L : 6L, sourceAppears ? source : flow);
            var result = f.build(POS);
            assertSame(PrintTaskBuildResult.PASS, result);
            assertEquals(sourceAppears, f.workflows.isActiveTaskPos(POS));
            assertEquals(sourceAppears, f.workflows.hasReadyWorkflow());
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"shape", "facing", "half"})
    void waterloggedStairOnlyQueuesBreakingForAPlacementError(String difference) throws Exception {
        boolean oldBreak = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        try (var f = new WaterFixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            var goal = Blocks.OAK_STAIRS.defaultBlockState()
                    .setValue(BlockStateProperties.WATERLOGGED, true);
            var actual = switch (difference) {
                case "shape" -> goal.setValue(BlockStateProperties.STAIRS_SHAPE, StairsShape.OUTER_LEFT);
                case "facing" -> goal.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
                case "half" -> goal.setValue(BlockStateProperties.HALF, Half.TOP);
                default -> throw new IllegalArgumentException(difference);
            };
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, actual);

            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            new me.aleksilassila.litematica.printer.guide.Guides().buildAction(f.context(POS));
            assertEquals(!difference.equals("shape"),
                    me.aleksilassila.litematica.printer.utils.InteractionUtils.getRuntime().isBreakPending(POS));
        } finally {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(oldBreak);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"flowBelow", "closedFace", "diagonal"})
    void waterThatCannotRegenerateStillGetsIceImmediately(String obstruction) throws Exception {
        try (var f = new WaterFixture()) {
            var source = Blocks.WATER.defaultBlockState();
            var flow = source.setValue(BlockStateProperties.LEVEL, 1);
            f.level.blocks.put(POS, flow);
            f.level.blocks.put(POS.north(), source);
            switch (obstruction) {
                case "flowBelow" -> {
                    f.level.blocks.put(POS.east(), source);
                    f.level.blocks.put(POS.below(), flow);
                }
                case "closedFace" -> f.level.blocks.put(POS.east(),
                        Blocks.MANGROVE_ROOTS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true));
                case "diagonal" -> f.level.blocks.put(POS.north().east(), source);
            }
            assertTrue(f.build(POS).hasAction());
        }
    }

    @Test void unsupportedWaterloggedTargetPrintsNormallyWithoutKeepingAWaterTask() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS.below(), Blocks.AIR.defaultBlockState());
            f.level.blocks.put(POS.east(), Blocks.STONE.defaultBlockState());

            assertSame(PrintTaskBuildResult.PASS, f.build(POS),
                    "Missing ice-water support must not prevent ordinary placement of the slab itself");
            var action = new me.aleksilassila.litematica.printer.guide.Guides()
                    .buildAction(f.context(POS)).orElseThrow();
            assertNotNull(action.getValidSide(f.level, POS));
            assertNull(f.workflows.createActionHandle(f.context(POS), action),
                    "Placing the dry body is ordinary placement, not a completed water stage");
            assertFalse(f.workflows.hasActiveWorkflow(), "Impossible ice placement must not leave a pending water task");

            f.level.blocks.put(POS, Blocks.OAK_SLAB.defaultBlockState());
            for (long tick : new long[]{1, 20, 100}) {
                f.now = tick;
                f.workflows.tick(f.level, f.schematic);
                assertSame(PrintTaskBuildResult.PASS, f.build(POS));
                assertFalse(f.workflows.isActiveTaskPos(POS));
                assertFalse(f.workflows.hasReadyWorkflow());
                assertTrue(f.mining.requests.isEmpty(), "Do not repeatedly dismantle a body that cannot be filled yet");
            }

            f.workflows.resetWorkflows();
            f.workflows.retainWithin(List.of(new me.aleksilassila.litematica.printer.printer.PrinterBox(
                    100, 64, 100, 110, 64, 110)));
            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.workflows.wake(POS.below());
            f.workflows.tick(f.level, f.schematic);
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertTrue(f.mining.requests.isEmpty(),
                    "Later support must not restart automatic water or dismantle the player's dry block");
        }
    }

    @Test void changingTheRequiredTargetAllowsAutomaticWaterAgain() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS.below(), Blocks.AIR.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));

            f.schematic.states.put(POS, Blocks.WATER.defaultBlockState());
            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            assertIceAction(f.build(POS));
        }
    }

    @Test void aNewSchematicDoesNotInheritTheManualWaterDecision() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS.below(), Blocks.AIR.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));

            var replacement = f.allocate(Schematic.class);
            replacement.states = new HashMap<>(f.schematic.states);
            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            assertIceAction(f.workflows.buildAction(new SchematicBlockContext(f.client, f.level, replacement, POS)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"scaffolding", "waterlogged_scaffolding", "air"})
    void unsupportedWaterIsSkippedWithoutKeepingATask(String support) throws Exception {
        try (var f = new WaterFixture()) {
            f.schematic.states.put(POS, Blocks.WATER.defaultBlockState());
            f.level.blocks.put(POS.below(), switch (support) {
                case "scaffolding" -> Blocks.SCAFFOLDING.defaultBlockState();
                case "waterlogged_scaffolding" -> Blocks.SCAFFOLDING.defaultBlockState()
                        .setValue(BlockStateProperties.WATERLOGGED, true);
                default -> Blocks.AIR.defaultBlockState();
            });

            for (long tick : new long[]{0, 5, 20, 100}) {
                f.now = tick;
                assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
                f.workflows.tick(f.level, f.schematic);
                assertFalse(f.workflows.isActiveTaskPos(POS));
                assertFalse(f.workflows.hasReadyWorkflow(), "An unsupported target must not monopolize ready work");
            }
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void existingIceWithoutWaterSupportIsReservedWithoutMining(boolean waterloggedTarget) throws Exception {
        try (var f = new WaterFixture()) {
            if (!waterloggedTarget) f.schematic.states.put(POS, Blocks.WATER.defaultBlockState());
            f.level.blocks.put(POS, Blocks.ICE.defaultBlockState());
            f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());

            assertNotNull(WaterPrintTask.tryCreate(f.context(POS), () -> f.now));
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            f.now = 100;
            f.workflows.tick(f.level, f.schematic);
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));

            assertTrue(f.mining.requests.isEmpty(), "Ice which cannot leave water must be preserved");
            assertFalse(f.workflows.isBreakingTaskPos(POS));
            assertFalse(f.workflows.hasReadyWorkflow());
        }
    }

    @Test void dryFinalBlockWithoutSupportIsLeftForManualWater() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS, Blocks.OAK_SLAB.defaultBlockState());
            f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());

            assertSame(PrintTaskBuildResult.PASS, f.build(POS));

            assertTrue(f.mining.requests.isEmpty(), "Do not destroy the final block to begin an impossible workflow");
            assertFalse(f.workflows.hasReadyWorkflow());
            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.workflows.wake(POS.below());
            f.workflows.tick(f.level, f.schematic);
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @Test void evaporatingEnvironmentDoesNotConsumeIceOnSolidSupport() throws Exception {
        try (var f = new WaterFixture()) {
            f.schematic.states.put(POS, Blocks.WATER.defaultBlockState());
            f.environment(true);

            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertFalse(f.workflows.hasReadyWorkflow());
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @Test void supportUpdateDoesNotReopenManualWaterTargets() throws Exception {
        try (var f = new WaterFixture()) {
            BlockPos other = POS.east(5);
            f.schematic.states.put(other, f.required);
            f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());
            f.level.blocks.put(other.below(), Blocks.SCAFFOLDING.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertSame(PrintTaskBuildResult.PASS, f.build(other));
            f.workflows.tick(f.level, f.schematic);

            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.workflows.wake(POS.below());
            f.workflows.tick(f.level, f.schematic);

            assertTrue(f.workflows.readyTargetPositions().isEmpty());
            assertFalse(f.workflows.hasActiveWorkflow());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
        }
    }

    @Test void fallbackPollingDoesNotReopenManualWaterTargets() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS.below(), Blocks.AIR.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertFalse(f.workflows.hasReadyWorkflow());

            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.now = 5;
            f.workflows.tick(f.level, f.schematic);

            assertTrue(f.workflows.readyTargetPositions().isEmpty());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
        }
    }

    @Test void losingSupportAfterIcePlacementPausesMiningAndResumesThroughCompletion() throws Exception {
        try (var f = new WaterFixture()) {
            var placed = f.build(POS);
            assertIceAction(placed);
            f.workflows.onActionQueued(placed.actionHandle(), f.context(POS), placed.action());
            placed.actionHandle().onSuccess(f.context(POS), placed.action());
            f.level.blocks.put(POS, Blocks.ICE.defaultBlockState());
            f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());
            f.workflows.wake(POS);
            f.workflows.tick(f.level, f.schematic);
            f.build(POS);

            assertTrue(f.mining.requests.isEmpty());
            assertFalse(f.workflows.hasReadyWorkflow());

            f.level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            f.workflows.wake(POS.below());
            f.workflows.tick(f.level, f.schematic);
            assertEquals(List.of(POS), f.workflows.readyTargetPositions());
            f.build(POS);
            assertEquals(List.of(POS), f.mining.requests);

            f.level.blocks.put(POS, Blocks.WATER.defaultBlockState());
            f.workflows.wake(POS);
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            f.level.blocks.put(POS, f.required);
            f.workflows.wake(POS);
            f.workflows.tick(f.level, f.schematic);
            assertFalse(f.workflows.hasActiveWorkflow());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"stone", "water", "bubble_column"})
    void solidAndLiquidSupportStillAllowIcePlacement(String support) throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS.below(), switch (support) {
                case "water" -> Blocks.WATER.defaultBlockState();
                case "bubble_column" -> Blocks.BUBBLE_COLUMN.defaultBlockState();
                default -> Blocks.STONE.defaultBlockState();
            });
            assertIceAction(f.build(POS));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void projectedLowerCellWakesTheUpperWaterWorkflow(boolean bubbleColumn) throws Exception {
        try (var f = new WaterFixture()) {
            var requiredBelow = (bubbleColumn ? Blocks.BUBBLE_COLUMN : Blocks.STONE).defaultBlockState();
            if (bubbleColumn) f.setSchematicTarget(POS, requiredBelow);
            f.setSchematicTarget(POS.below(), requiredBelow);
            f.setCurrentState(POS.below(), Blocks.AIR.defaultBlockState());

            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertTrue(f.workflows.isActiveTaskPos(POS));
            assertFalse(f.workflows.hasReadyWorkflow());
            f.observe(POS.below(), 1L, requiredBelow);

            assertEquals(List.of(POS), f.workflows.readyTargetPositions());
            assertIceAction(f.build(POS));
        }
    }

    @Test void existingWaterAllowsFinalPlacementWithoutIceSupport() throws Exception {
        try (var f = new WaterFixture()) {
            f.level.blocks.put(POS, Blocks.WATER.defaultBlockState());
            f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());
            f.environment(true);

            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            assertNotNull(f.workflows.createActionHandle(f.context(POS), new me.aleksilassila.litematica.printer.printer.action.Action()));
            assertTrue(f.workflows.hasReadyWorkflow());
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"ice", "stone", "dry_slab"})
    void waterWorkflowRespectsBreakRestrictions(String obstacle) throws Exception {
        var limiter = Configs.Break.BREAK_LIMITER.getOptionListValue();
        var listType = Configs.Break.BREAK_LIMIT.getOptionListValue();
        var blacklist = List.copyOf(Configs.Break.BREAK_BLACKLIST.getStrings());
        try (var f = new WaterFixture()) {
            BlockState actual = switch (obstacle) {
                case "ice" -> Blocks.ICE.defaultBlockState();
                case "stone" -> Blocks.STONE.defaultBlockState();
                default -> f.required.setValue(BlockStateProperties.WATERLOGGED, false);
            };
            f.level.blocks.put(POS, actual);
            Configs.Break.BREAK_LIMITER.setOptionListValue(ExcavateListMode.CUSTOM);
            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.BLACKLIST);
            Configs.Break.BREAK_BLACKLIST.setStrings(List.of(BuiltInRegistries.BLOCK.getKey(actual.getBlock()).toString()));

            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertTrue(f.mining.requests.isEmpty(), "The automatic break blacklist applies inside the water workflow");

            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.NONE);
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertEquals(List.of(POS), f.mining.requests, "The task resumes when the break becomes allowed");
        } finally {
            Configs.Break.BREAK_LIMITER.setOptionListValue(limiter);
            Configs.Break.BREAK_LIMIT.setOptionListValue(listType);
            Configs.Break.BREAK_BLACKLIST.setStrings(blacklist);
        }
    }

    //#if MC >= 260300
    //$$ @Test void supportRuleFollowsTheIceMeltingTag() throws Exception {
    //$$     try (var f = new WaterFixture()) {
    //$$         f.schematic.states.put(POS, Blocks.WATER.defaultBlockState());
    //$$         f.bindTags(f.stone, List.of());
    //$$         assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
    //$$         assertFalse(f.workflows.hasReadyWorkflow());
    //$$
    //$$         f.workflows.clear(); // Evaluate a fresh target independently of the manual-water decision above.
    //$$         f.bindTags(f.scaffolding, List.of(BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE));
    //$$         f.level.blocks.put(POS.below(), Blocks.SCAFFOLDING.defaultBlockState());
    //$$         assertIceAction(f.build(POS));
    //$$     }
    //$$ }
    //#endif

    private static void assertIceAction(PrintTaskBuildResult result) {
        assertTrue(result.hasAction());
        assertArrayEquals(new net.minecraft.world.item.Item[]{Items.ICE}, result.action().getRequiredItems(Blocks.OAK_SLAB));
        assertNotNull(result.actionHandle());
    }

    static class Schematic extends WorldSchematic {
        Map<BlockPos, BlockState> states;
        Schematic() { super(null, null, null, null); }
        @Override public BlockState getBlockState(BlockPos pos) { return states.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
    }

    static class WaterPlayer extends TestPlayer {
        @Override public double blockInteractionRange() { return 4.5D; }
        @Override public float getDestroySpeed(BlockState state) { return 1.0F; }
        @Override public boolean hasCorrectToolForDrops(BlockState state) { return true; }
        @Override public boolean blockActionRestricted(Level level, BlockPos pos, GameType mode) { return false; }
    }

    static class WaterGameMode extends TestGameMode {
        List<BlockPos> requests;
        @Override public BlockBreakResult litematica_printer$continueDestroyBlock(boolean prediction, BlockPos pos,
                Direction direction, boolean delayed, boolean switchTool) {
            requests.add(pos.immutable());
            return BlockBreakResult.COMPLETED_WAIT;
        }
    }

    public static class WaterFixture extends Fixture {
        final boolean oldIce = Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        final boolean oldSkip = Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue();
        final Holder<Fluid> water = BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER);
        final List<TagKey<Fluid>> oldWaterTags = water.tags().toList();
        //#if MC >= 260300
        //$$ final Holder<Block> stone = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE);
        //$$ final Holder<Block> scaffolding = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SCAFFOLDING);
        //$$ final List<TagKey<Block>> oldStoneTags = stone.tags().toList();
        //$$ final List<TagKey<Block>> oldScaffoldingTags = scaffolding.tags().toList();
        //#endif
        final Schematic schematic;
        final WaterGameMode mining;
        final BlockState required = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
        long now;
        public final PrintWorkflowScheduler workflows = new PrintWorkflowScheduler(() -> now, block -> null);

        public WaterFixture() throws Exception {
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(false);
            bindTags(water, List.of(FluidTags.WATER));
            //#if MC >= 260300
            //$$ bindTags(stone, List.of(BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE));
            //$$ bindTags(scaffolding, List.of());
            //#endif
            environment(false);
            level.blocks.clear();
            level.blocks.put(POS.below(), Blocks.STONE.defaultBlockState());
            schematic = allocate(Schematic.class);
            schematic.states = new HashMap<>();
            schematic.states.put(POS, required);
            var player = allocate(WaterPlayer.class);
            set(player, Player.class, "abilities", new net.minecraft.world.entity.player.Abilities());
            player.inventory = client.player.getInventory();
            player.inventory.clearContent();
            set(player, Player.class, "inventory", player.inventory);
            set(player, Entity.class, "level", level);
            set(player, LocalPlayer.class, "connection", connection);
            client.player = player;
            mining = allocate(WaterGameMode.class);
            mining.requests = new ArrayList<>();
            client.gameMode = mining;
        }

        void environment(boolean evaporates) throws Exception {
            set(level, ClientLevel.class, "environmentAttributes", EnvironmentAttributeSystem.builder()
                    .addConstantLayer(EnvironmentAttributes.WATER_EVAPORATES, value -> evaporates).build());
        }
        public SchematicBlockContext context(BlockPos pos) { return new SchematicBlockContext(client, level, schematic, pos); }
        public PrintTaskBuildResult build(BlockPos pos) { return workflows.buildAction(context(pos)); }
        public void setSchematicTarget(BlockPos pos, BlockState state) { schematic.states.put(pos, state); }
        public void setCurrentState(BlockPos pos, BlockState state) { level.blocks.put(pos, state); }
        public void observe(BlockPos pos, long tick, BlockState state) {
            now = tick;
            setCurrentState(pos, state);
            workflows.wake(pos);
            workflows.tick(level, schematic);
        }
        static <T> void bindTags(Holder<T> holder, Collection<TagKey<T>> tags) throws Exception {
            var method = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
            method.setAccessible(true);
            method.invoke(holder, tags);
        }
        @Override public void close() throws Exception {
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(oldIce);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(oldSkip);
            bindTags(water, oldWaterTags);
            //#if MC >= 260300
            //$$ bindTags(stone, oldStoneTags);
            //$$ bindTags(scaffolding, oldScaffoldingTags);
            //#endif
            super.close();
        }
    }
}
//#endif
