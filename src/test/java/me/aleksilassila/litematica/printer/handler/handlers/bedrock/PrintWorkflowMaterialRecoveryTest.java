//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.runtime.FeatureLifecycle;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Real water stages must recover when eligibility changes without an inventory count gain. */
class PrintWorkflowMaterialRecoveryTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void unequippingTheMissingPumpkinWakesTheOrdinaryQueueAtItsNextTick() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var tracker = new InventoryAvailabilityTracker();
            var inv = f.client.player.getInventory();
            var pumpkin = new ItemStack(Items.CARVED_PUMPKIN);
            inv.setItem(39, pumpkin);
            tracker.tick(f.client.player);
            var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
            var targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(engine), () -> {});
            targets.waitForMaterial(TARGET, 1, false, new Item[]{Items.CARVED_PUMPKIN});
            var revision = tracker.gainRevision();
            inv.setItem(39, ItemStack.EMPTY);
            inv.setItem(10, pumpkin);
            for (int tick = 2; tick <= 21; tick++) {
                tracker.tick(f.client.player);
                targets.wakeMaterials(items -> tracker.gainedSince(items, revision));
                var ready = targets.readyOrdinaryTargets(tick).iterator();
                if (ready.hasNext()) {
                    assertEquals(TARGET, ready.next());
                    assertEquals(2, tick, "First ready tick after moving worn gear to main inventory");
                    return;
                }
            }
            fail("The bounded retry deadline was lost");
        }
    }

    @Test void refillingIceInTheSameBoxWakesAnExistingWaterStageAtItsNextTick() throws Exception {
        boolean old = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            var tracker = new InventoryAvailabilityTracker();
            var inv = f.client.player.getInventory();
            var box = new ItemStack(Items.BLUE_SHULKER_BOX);
            inv.setItem(10, box);
            tracker.tick(f.client.player);
            f.now = 1;
            var stage = f.build(TARGET);
            var context = f.context(TARGET);
            f.workflows.onMaterialUnavailable(context, false, stage.action().getRequiredItems(context.requiredState.getBlock()));
            long revision = tracker.gainRevision();
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.ICE, 8))));
            for (f.now = 2; f.now <= 21; f.now++) {
                tracker.tick(f.client.player);
                f.workflows.wakeMaterials(items -> tracker.gainedSince(items, revision));
                f.workflows.tick(f.level, f.schematic);
                if (f.workflows.hasReadyWorkflow()) {
                    assertEquals(List.of(TARGET), f.workflows.readyTargetPositions());
                    assertTrue(f.build(TARGET).hasAction());
                    assertEquals(2, f.now, "First ready tick after refilling the same box");
                    return;
                }
            }
            fail("The bounded retry deadline was lost");
        } finally {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(old);
        }
    }

    @Test void ordinaryMaterialWaitRechecksAfterTwentyTicksButNotOnNeighbourTraffic() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.now = 1;
            assertTrue(f.build(TARGET).hasAction(), "The real water task must reach its ice placement stage");
            f.workflows.onMaterialUnavailable(f.context(TARGET));
            assertFalse(f.workflows.hasReadyWorkflow());
            f.now = 6;
            f.workflows.wake(TARGET.below());
            f.workflows.tick(f.level, f.schematic);
            assertFalse(f.workflows.hasReadyWorkflow(), "Neighbour packets cannot hot-wake a missing-material stage");
            assertSame(PrintTaskBuildResult.SKIP, f.build(TARGET));
            f.now = 21;
            f.workflows.tick(f.level, f.schematic);

            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions(), "A material-bound workflow must get a bounded slow eligibility recheck");
            assertTrue(f.build(TARGET).hasAction(), "Recovery keeps the exact water stage instead of restarting discovery");
            assertTrue(f.mining.requests.isEmpty(), "Merely recovering material eligibility cannot start mining");
        }
    }

    @Test void pendingMaterialWaitCanResumeOnTheNextTick() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.now = 1;
            assertTrue(f.build(TARGET).hasAction());
            f.workflows.onMaterialUnavailable(f.context(TARGET), true);
            assertFalse(f.workflows.hasReadyWorkflow());
            assertSame(PrintTaskBuildResult.SKIP, f.build(TARGET), "A PENDING stage must still pause within its current tick");
            f.now = 2;
            f.workflows.tick(f.level, f.schematic);

            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions(), "Slot/provider confirmation may finish without increasing item totals");
            assertTrue(f.build(TARGET).hasAction());
        }
    }

    @Test void inventoryGainWakesMaterialWaitBeforeTheFallback() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.now = 1;
            assertTrue(f.build(TARGET).hasAction());
            f.workflows.onMaterialUnavailable(f.context(TARGET));
            f.workflows.onInventoryAvailabilityChanged();
            f.workflows.tick(f.level, f.schematic);

            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions());
            assertTrue(f.build(TARGET).hasAction());
        }
    }

    @Test void materialGainMatchesTheStageItemInsteadOfTheSchematicWaterBlock() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.now = 1;
            var stage = f.build(TARGET);
            assertTrue(stage.hasAction());
            var context = f.context(TARGET);
            f.workflows.onMaterialUnavailable(context, false, stage.action().getRequiredItems(context.requiredState.getBlock()));
            f.workflows.wakeMaterials(items -> java.util.Arrays.asList(items).contains(Items.DIRT));
            f.workflows.tick(f.level, f.schematic);
            assertFalse(f.workflows.hasReadyWorkflow());
            f.workflows.wakeMaterials(items -> java.util.Arrays.asList(items).contains(Items.ICE));
            f.workflows.tick(f.level, f.schematic);
            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions());
        }
    }

    @Test void naturallyFormingWaterUsesTheStockedFinalBlockWithoutWaitingForIce() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.now = 1;
            assertTrue(f.build(TARGET).hasAction());
            f.workflows.onMaterialUnavailable(f.context(TARGET), false, new Item[]{Items.ICE});
            f.client.player.getInventory().setItem(1, new ItemStack(Items.OAK_SLAB, 64));

            f.observe(TARGET, 2, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2));
            assertFalse(f.workflows.hasReadyWorkflow(), "Still-flowing water does not change the material requirement");
            assertSame(PrintTaskBuildResult.SKIP, f.build(TARGET));
            f.observe(TARGET, 3, Blocks.WATER.defaultBlockState());

            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions());
            assertSame(PrintTaskBuildResult.PASS, f.build(TARGET));
            assertNotNull(f.workflows.createActionHandle(f.context(TARGET), new Action()));
            assertTrue(f.mining.requests.isEmpty());
        }
    }

    @Test void losingTheSourceReleasesTheWaitForTheFinalBlockBeforeTheNextSchedulerTick() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            f.observe(TARGET, 1, Blocks.WATER.defaultBlockState());
            assertSame(PrintTaskBuildResult.PASS, f.build(TARGET));
            assertNotNull(f.workflows.createActionHandle(f.context(TARGET), new Action()));
            f.workflows.onMaterialUnavailable(f.context(TARGET), false, new Item[]{Items.OAK_SLAB});

            f.setCurrentState(TARGET, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2));
            var next = f.build(TARGET);
            assertTrue(next.hasAction());
            assertArrayEquals(new Item[]{Items.ICE}, next.action().getRequiredItems(Blocks.OAK_SLAB));
        }
    }

    @Test void changingStagesDoesNotCancelAnAlreadyPendingIceTransferOrStartAnotherTransfer() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var broker = new ActionBroker(() -> RuntimeEpoch.INITIAL, FeatureLifecycle::new, new ActionManager());
            var opened = new ArrayList<Item>();
            var requests = new MaterialRequestCoordinator(List.of(new InventoryProvider() {
                @Override public String id() { return "box"; }
                @Override public MaterialReservation request(MaterialRequest request) {
                    assertTrue(broker.tryAcquire(id(), EnumSet.of(ResourceLease.INVENTORY, ResourceLease.CONTAINER), 0L));
                    opened.add(request.preferredItem());
                    return status(request);
                }
                @Override public MaterialReservation status(MaterialRequest request) {
                    return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
                }
            }));
            f.now = 1;
            assertTrue(f.build(TARGET).hasAction());
            var ice = requests.request(Items.ICE, MaterialRequest.Source.PRINT);
            f.workflows.onMaterialUnavailable(f.context(TARGET), true, new Item[]{Items.ICE});

            f.observe(TARGET, 1, Blocks.WATER.defaultBlockState());
            assertEquals(List.of(TARGET), f.workflows.readyTargetPositions());
            assertTrue(broker.isResourceHeld(ResourceLease.INVENTORY));
            assertTrue(broker.isResourceHeld(ResourceLease.CONTAINER));
            assertEquals(ice.token(), requests.request(Items.OAK_SLAB, MaterialRequest.Source.PRINT).token());
            assertEquals(List.of(Items.ICE), opened);
        }
    }
}
//#endif
