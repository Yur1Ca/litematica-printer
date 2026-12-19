//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.config.BucketPrintOptions;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Items;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WetLeafStackRegressionTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    private static final BlockPos POS = new BlockPos(0, 64, 0);

    private static void setup(WaterSupportRegressionTest.WaterFixture f, boolean creative, boolean wet) throws Exception {
        var abilities = new Abilities();
        abilities.instabuild = creative;
        BedrockPlacementRegressionTest.set(f.client.player, Player.class, "abilities", abilities);
        f.setSchematicTarget(POS, Blocks.OAK_LEAVES.defaultBlockState()
                .setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 2)
                .setValue(BlockStateProperties.WATERLOGGED, wet));
    }

    @Test void survivalPlacesOrdinaryLeavesNextToCloserLog() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            setup(f, false, false);
            f.setCurrentState(POS.east(), Blocks.OAK_LOG.defaultBlockState());
            var log = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_LOG);
            var old = log.tags().toList();
            try {
                WaterSupportRegressionTest.WaterFixture.bindTags(log, List.of(BlockTags.PREVENTS_NEARBY_LEAF_DECAY));
                assertSame(PrintTaskBuildResult.PASS, f.build(POS));
                var guides = new Guides();
                var action = guides.buildAction(f.context(POS)).orElseThrow();
                assertArrayEquals(new net.minecraft.world.item.Item[]{Items.OAK_LEAVES},
                        action.getRequiredItems(Blocks.OAK_LEAVES));
                assertNull(action.getRequiredCreativeStack());
                setup(f, true, false);
                assertNotNull(guides.buildAction(f.context(POS)).orElseThrow().getRequiredCreativeStack());
            } finally {
                WaterSupportRegressionTest.WaterFixture.bindTags(log, old);
            }
        }
    }

    @Test void survivalCompletesIceMiningAndFinalWetLeafPlacement() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            setup(f, false, true);
            assertTrue(f.context(POS).currentState.isAir());
            assertTrue(f.level.getBlockState(POS.below()).is(Blocks.STONE));
            var ice = f.build(POS);
            assertTrue(ice.hasAction());
            assertArrayEquals(new net.minecraft.world.item.Item[]{Items.ICE}, ice.action().getRequiredItems(Blocks.OAK_LEAVES));
            f.workflows.onActionQueued(ice.actionHandle(), f.context(POS), ice.action());
            ice.actionHandle().onSuccess(f.context(POS), ice.action());
            f.observe(POS, 1, Blocks.ICE.defaultBlockState());
            f.build(POS);
            assertEquals(List.of(POS), f.mining.requests);
            f.observe(POS, 2, Blocks.WATER.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            var context = f.context(POS);
            var action = new Guides().buildAction(context).orElseThrow();
            assertArrayEquals(new net.minecraft.world.item.Item[]{Items.OAK_LEAVES}, action.getRequiredItems(Blocks.OAK_LEAVES));
            assertNull(action.getRequiredCreativeStack());
            var handle = f.workflows.createActionHandle(context, action);
            assertNotNull(handle);
            f.workflows.onActionQueued(handle, context, action);
            handle.onSuccess(context, action);
            f.observe(POS, 3, context.requiredState.setValue(LeavesBlock.PERSISTENT, true)
                    .setValue(LeavesBlock.DISTANCE, 7));
            assertFalse(f.workflows.hasActiveWorkflow());
            assertFalse(f.workflows.hasReadyWorkflow());
        }
    }

    @Test void unsupportedCreativeTargetStartsNeitherIceNorReplacement() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            setup(f, true, true);
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertFalse(f.workflows.hasActiveWorkflow());
            var option = Configs.Print.BREAK_WRONG_BLOCK;
            boolean old = option.getBooleanValue();
            try {
                option.setBooleanValue(true);
                f.setCurrentState(POS, Blocks.STONE.defaultBlockState());
                for (boolean wet : new boolean[]{true, false}) {
                    setup(f, true, wet);
                    assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
                    assertTrue(new Guides().buildAction(f.context(POS), p -> true).isEmpty());
                    assertFalse(f.workflows.hasActiveWorkflow());
                    assertTrue(f.mining.requests.isEmpty());
                    assertFalse(me.aleksilassila.litematica.printer.utils.InteractionUtils.getRuntime()
                            .isBreakPending(POS));
                }
            } finally {
                option.setBooleanValue(old);
            }
        }
    }

    @Test void survivalBucketConfirmsTheWateredLeafWithoutRelaxingSchematicMatching() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            setup(f, false, true);
            var goal = f.context(POS).requiredState;
            var wet = goal.setValue(LeavesBlock.PERSISTENT, true);
            var dry = wet.setValue(BlockStateProperties.WATERLOGGED, false);
            f.setCurrentState(POS, dry);
            var context = f.context(POS);
            assertTrue(BucketPlacement.needsBucket(f.client.player, goal, dry));
            assertFalse(BlockMatchResult.matchesPlacementConfirmation(goal, wet));
            var hud = f.runtime.hudStats();
            var mode = HudStatsManager.Mode.PRINT;
            hud.trackExpectedBlockState(mode, POS, BucketPlacement.expectedAfterPour(context));
            hud.confirmBlockUpdate(POS, dry);
            assertEquals(0, hud.snapshot(mode).finished());
            hud.trackExpectedBlockState(mode, POS, BucketPlacement.expectedAfterPour(context));
            hud.confirmBlockUpdate(POS, wet);
            assertEquals(1, hud.snapshot(mode).finished());
            assertFalse(hud.isPrintPlacementPending(POS));

            // A natural leaf may have replaced the ordinary leaf while waiting for rotation.
            f.setCurrentState(POS, dry.setValue(LeavesBlock.PERSISTENT, false));
            assertEquals(goal, BucketPlacement.expectedAfterPour(context));
        }
    }

    @Test void existingNaturalLeafCanReceiveWaterWithoutPreparingIceOrReplacingTheLeaf() throws Exception {
        boolean old = BucketPrintOptions.WATER.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.client.player.getAbilities().instabuild = true;
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            BucketPrintOptions.WATER.setBooleanValue(true);
            var dry = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false)
                    .setValue(LeavesBlock.DISTANCE, 7);
            f.setCurrentState(POS, dry);
            f.setSchematicTarget(POS, dry.setValue(BlockStateProperties.WATERLOGGED, true));
            assertSame(PrintTaskBuildResult.PASS, f.build(POS));
            f.setCurrentState(POS, Blocks.AIR.defaultBlockState());
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            f.setCurrentState(POS, dry);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            assertSame(PrintTaskBuildResult.SKIP, f.build(POS));
            assertTrue(f.mining.requests.isEmpty());
        } finally {
            BucketPrintOptions.WATER.setBooleanValue(old);
        }
    }

    @Test void naturalLeafItemCannotSatisfyWetPersistentLeafGoal() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var abilities = new Abilities();
            abilities.instabuild = true;
            BedrockPlacementRegressionTest.set(f.client.player, Player.class, "abilities", abilities);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            var pos = new BlockPos(0, 64, 0);
            var wet = Blocks.OAK_LEAVES.defaultBlockState()
                    .setValue(LeavesBlock.PERSISTENT, true)
                    .setValue(BlockStateProperties.WATERLOGGED, true);
            var natural = new ItemStack(Blocks.OAK_LEAVES.asItem());
            natural.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(LeavesBlock.PERSISTENT, false));
            f.client.player.getInventory().setItem(0, natural);
            f.setSchematicTarget(pos, wet);
            f.setCurrentState(pos, Blocks.WATER.defaultBlockState());
            var action = new Guides().buildAction(f.context(pos)).orElseThrow();
            var predicate = action.getRequiredStackPredicate();
            assertNotNull(predicate);
            assertFalse(predicate.test(natural));
            assertTrue(predicate.test(new ItemStack(Blocks.OAK_LEAVES.asItem())));
            assertNotNull(action.getRequiredCreativeStack());
            assertTrue(predicate.test(action.getRequiredCreativeStack()));
        }
    }
}
//#endif
