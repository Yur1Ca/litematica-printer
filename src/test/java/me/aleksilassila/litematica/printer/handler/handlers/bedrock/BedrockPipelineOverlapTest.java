//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.get;
import static org.junit.jupiter.api.Assertions.*;

class BedrockPipelineOverlapTest {
    private static final BlockPos FIRST = new BlockPos(0, 64, 0);
    private static final BlockPos OLD = FIRST.west(4).above();
    private static final List<BlockPos> NEXT = List.of(FIRST, FIRST.east(4), FIRST.east(8), FIRST.south(4));

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void dispatchedCleanupCanOverlapIndependentUsesWithoutDroppingItsReservation() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 2);
            enqueue(f, cleanup, OLD);
            var starts = scheduler(f);
            starts.beginTick(0, 2, 0, true);
            starts.started(OLD.below());
            f.advance(1);
            assertTrue(f.enginePlacer.isCleanupPendingAt(OLD));
            assertTrue(submit(f, 0));
            assertTrue(submit(f, 1), "The pending server update does not need either construction hand");
            assertFalse(submit(f, 2));
            f.engine.finishTick(true);
            f.advance(2);
            f.engine.finishTick(true);
            assertEquals(2, uses(f, InteractionHand.OFF_HAND));
            assertTrue(starts.hasStarted(OLD.below()), "Only confirmed cleanup may end the timing sample");
            assertTrue(cleanup.contains(OLD));
            assertEquals(1, cleanup.reachableCycleCount());
            assertTrue(f.enginePlacer.isCleanupPendingAt(OLD));
            assertEquals(2, f.engine.getHudSnapshot().verticalActiveTargets());
            assertEquals(0, f.engine.getHudSnapshot().confirmedSuccesses());
        }
    }

    @Test void pendingCleanupCannotTakeTheOnlySelectionSlotFromAReadyNeighbor() throws Exception {
        for (boolean adjacent : List.of(false, true)) {
            try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
                var cleanup = setup(f, 2);
                var scan = new ScanEngine(f.runtime);
                var planner = new BedrockCandidatePlanner(scan, new LitematicaAdapter());
                @SuppressWarnings("unchecked")
                var backlog = (BedrockCandidateBacklog<BedrockCandidatePlan>) get(
                        planner, BedrockCandidatePlanner.class, "candidateBacklog");
                var ready = NEXT.get(1);
                var torch = (adjacent ? FIRST.west() : FIRST.east()).above();
                enqueue(f, cleanup, torch);
                f.advance(0);
                assertTrue(f.enginePlacer.isCleanupPendingAt(torch));
                for (BlockPos pos : List.of(FIRST, ready)) {
                    var plan = BedrockCandidatePlan.build(f.client.level, pos, scan::dirtyVersion);
                    assertNotNull(plan.layout());
                    if (pos.equals(FIRST)) {
                        var pendingPower = new BedrockTorchPlacement(torch.below(), Direction.UP);
                        assertFalse(BedrockController.canUseAlternatePower(plan, pendingPower));
                        assertFalse(f.engine.isPositionOnRetryCooldown(FIRST), "An alternate probe cannot defer the target");
                    }
                    assertTrue(backlog.offer(pos, plan));
                }
                assertTrue(scan.targetComparator("bedrock").compare(FIRST, ready) < 0);
                var batch = planner.iterable(new PrinterBox(FIRST, ready), f.client.level, f.client.player, 1, 10, false);
                var it = batch.iterator();
                assertTrue(it.hasNext());
                assertEquals(ready, it.next(), "A pending deletion must not consume the only batch slot");
                assertFalse(it.hasNext());
                assertTrue(f.engine.submit(ready));
                assertTrue(backlog.contains(FIRST));
                assertTrue(cleanup.contains(torch));
                assertTrue(f.engine.isPositionOnRetryCooldown(FIRST));
                f.level.blocks.remove(torch);
                var admission = (BedrockAdmissionController) get(f.engine, BedrockEngine.class, "admission");
                admission.onServerBlockUpdate(torch);
                assertFalse(f.engine.isPositionOnRetryCooldown(FIRST));
            }
        }
    }

    @Test void aSharedSlotCannotReuseAPendingTorchOrLoseItsUpdate() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 2);
            var torch = FIRST.east().above();
            enqueue(f, cleanup, torch);
            f.advance(0);
            assertTrue(f.enginePlacer.isCleanupPendingAt(torch));
            assertFalse(submit(f, 0));
            assertEquals("pending_cleanup", f.engine.getHudSnapshot().lastReason());
            assertTrue(submit(f, 1));
            assertTrue(submit(f, 2));
            assertTrue(cleanup.contains(torch));
            assertFalse(cleanup.isCycleClear(torch.below()));
            f.level.blocks.remove(torch);
            cleanup.onServerBlockUpdate(torch);
            assertFalse(cleanup.contains(torch));
            assertEquals(2, f.targets.size());
        }
    }

    @Test void aPendingTorchAndPistonAlsoProtectTheirAdjacentPowerFootprint() throws Exception {
        for (boolean oldTorch : List.of(true, false)) {
            try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
                var cleanup = setup(f, 2);
                var residue = oldTorch ? FIRST.west().above() : FIRST.east(2).above();
                f.level.blocks.put(residue, (oldTorch ? Blocks.REDSTONE_TORCH : Blocks.PISTON).defaultBlockState());
                cleanup.enqueueCycle(residue.below(), Set.of(residue), false);
                f.advance(0);
                assertTrue(f.enginePlacer.isCleanupPendingAt(residue));
                assertFalse(submit(f, 0), "A different block can still power or be powered by the pending machine");
                assertEquals("pending_cleanup", f.engine.getHudSnapshot().lastReason());
                assertTrue(submit(f, 2));
            }
        }
    }

    @Test void latePowerConflictStopsAnAlreadyReservedStartUntilAir() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 2);
            f.advance(0);
            assertTrue(submit(f, 0));
            var residue = FIRST.west().above();
            enqueue(f, cleanup, residue);
            f.engine.finishTick(true);
            assertTrue(f.enginePlacer.isCleanupPendingAt(residue));
            assertEquals(0, uses(f, InteractionHand.OFF_HAND));
            f.level.blocks.remove(residue);
            cleanup.onServerBlockUpdate(residue);
            f.advance(1);
            assertEquals(1, uses(f, InteractionHand.OFF_HAND));
        }
    }

    @Test void aPartialCleanupOrChangedStateCannotLendItsSlot() throws Exception {
        for (boolean changed : List.of(false, true)) {
            try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
                var cleanup = setup(f, 2);
                enqueue(f, cleanup, OLD);
                if (!changed) {
                    f.level.blocks.put(OLD.above(), Blocks.MOVING_PISTON.defaultBlockState());
                    cleanup.enqueueCycle(OLD.below(), Set.of(OLD.above()), false);
                }
                f.advance(0);
                assertTrue(f.enginePlacer.isCleanupPendingAt(OLD));
                if (changed) f.level.blocks.put(OLD, Blocks.MOVING_PISTON.defaultBlockState());
                assertTrue(submit(f, 0));
                assertFalse(submit(f, 1));
            }
        }
    }

    @Test void overlapIsBoundedAndManualIntervalsKeepTheWholeCycleLimit() throws Exception {
        for (int interval : List.of(0, 1)) {
            try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
                var cleanup = setup(f, 4);
                Configs.Bedrock.BEDROCK_INTERVAL.setIntegerValue(interval);
                for (var pos : List.of(OLD, OLD.north(4), OLD.south(4))) enqueue(f, cleanup, pos);
                f.advance(0);
                assertEquals(3, cleanup.reachableCycleCount());
                assertTrue(submit(f, 0));
                if (interval == 0) {
                    assertTrue(submit(f, 1));
                    assertTrue(submit(f, 2));
                }
                assertFalse(submit(f, 3));
            }
        }
    }

    @Test void measuredCadenceUsesOnlyTheExtraCapacityThatIsCurrentlySafe() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 6);
            var starts = learn(f, 18);
            for (var pos : List.of(OLD, OLD.north(4), OLD.south(4))) enqueue(f, cleanup, pos);
            f.advance(18);
            starts.started(FIRST);
            starts.beginTick(19, 6, 0, true);
            assertEquals(0, starts.availableStarts());
            starts.beginTick(20, 6, 0, true);
            assertEquals(1, starts.availableStarts(), "18 ticks / (6 slots + 3 passive recoveries)");
            assertEquals(3, cleanup.reachableCycleCount());
        }
    }

    @Test void aBlockedPositionKeepsPriorityIntoTheNextCleanupPass() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 6);
            enqueue(f, cleanup, OLD);
            var blocker = OLD.north(4);
            enqueue(f, cleanup, blocker);
            cleanup.markBlocked(blocker);
            f.advance(1);
            assertEquals(blocker, f.transport.packets.stream()
                    .filter(ServerboundPlayerActionPacket.class::isInstance)
                    .map(ServerboundPlayerActionPacket.class::cast).findFirst().orElseThrow().getPos());
        }
    }

    @Test void aRealBlockedReservationSurvivesSeveralTicksWithoutMutationPermission() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            var cleanup = setup(f, 6);
            enqueue(f, cleanup, OLD);
            enqueue(f, cleanup, FIRST.above());
            f.tick(1);
            f.engine.beginTick(false);
            f.passInitialExposureDeferral(FIRST);
            assertFalse(submit(f, 0));
            assertEquals("pending_cleanup", f.engine.getHudSnapshot().lastReason());
            for (long tick = 2; tick <= 3; tick++) {
                f.tick(tick);
                f.engine.beginTick(false);
            }
            assertTrue(f.transport.packets.isEmpty());
            f.advance(4);
            assertEquals(FIRST.above(), f.transport.packets.stream()
                    .filter(ServerboundPlayerActionPacket.class::isInstance)
                    .map(ServerboundPlayerActionPacket.class::cast).findFirst().orElseThrow().getPos());
        }
    }

    @Test void twoDueSoonMachinesShareOneTorchSwitchAndPayForBothStarts() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            setup(f, 6);
            var starts = learn(f, 12);
            f.advance(12);
            assertTrue(submit(f, 0));
            assertTrue(submit(f, 1));
            assertTrue(submit(f, 2));
            f.engine.finishTick(true);
            assertEquals(2, uses(f, InteractionHand.OFF_HAND));
            assertEquals(2, uses(f, InteractionHand.MAIN_HAND));
            assertEquals(List.of(1, 0, 0), f.transport.packets.stream()
                    .filter(ServerboundSetCarriedItemPacket.class::isInstance)
                    .map(ServerboundSetCarriedItemPacket.class::cast).map(ServerboundSetCarriedItemPacket::getSlot).toList(),
                    "One torch selection and restore, then the required explicit tool slot for the marker");
            assertEquals(1, f.transport.packets.stream().filter(ServerboundUseItemPacket.class::isInstance).count());
            assertTrue(f.enginePlacer.isToolSettling());
            for (int tick = 13; tick < 16; tick++) {
                starts.beginTick(tick, 6, 0, true);
                assertEquals(0, starts.availableStarts());
            }
            starts.beginTick(16, 6, 0, true);
            assertEquals(1, starts.availableStarts());
        }
    }

    @Test void anInsufficientTorchStackCannotBorrowASecondPistonStart() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            setup(f, 6);
            f.put(1, Items.REDSTONE_TORCH, 1);
            var starts = learn(f, 12);
            f.advance(12);
            assertTrue(submit(f, 0));
            assertTrue(submit(f, 1));
            f.engine.finishTick(true);
            assertEquals(1, uses(f, InteractionHand.OFF_HAND));
            assertEquals(1, uses(f, InteractionHand.MAIN_HAND));
            starts.beginTick(14, 6, 0, true);
            assertEquals(1, starts.availableStarts());
        }
    }

    @Test void aPacedTickReservesOnlyTheNextPairAndReopensWhenDue() throws Exception {
        try (var f = new BedrockAdmissionPipelineTest.Fixture()) {
            setup(f, 6);
            var starts = learn(f, 18);
            starts.started(OLD);
            f.advance(19);
            assertTrue(submit(f, 0));
            assertTrue(submit(f, 1));
            assertFalse(submit(f, 2), "Avoid holding the whole footprint while no first use is due");
            f.advance(20);
            assertFalse(submit(f, 2));
            f.advance(21);
            assertTrue(submit(f, 2));
        }
    }

    private static BedrockCleanupCoordinator setup(BedrockAdmissionPipelineTest.Fixture f, int cap) throws Exception {
        f.cleanupWorld();
        f.level.blocks.remove(FIRST.above());
        Configs.Bedrock.BEDROCK_INTERVAL.setIntegerValue(0);
        Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK.setIntegerValue(cap);
        f.transport.packets.clear();
        return (BedrockCleanupCoordinator) get(f.engine, BedrockEngine.class, "cleanup");
    }

    private static void enqueue(BedrockAdmissionPipelineTest.Fixture f, BedrockCleanupCoordinator cleanup, BlockPos pos) {
        f.level.blocks.put(pos, Blocks.REDSTONE_TORCH.defaultBlockState());
        cleanup.enqueueCycle(pos.below(), Set.of(pos), false);
    }

    private static boolean submit(BedrockAdmissionPipelineTest.Fixture f, int index) throws Exception {
        var pos = NEXT.get(index);
        f.plan(pos, Direction.UP);
        return f.engine.submit(pos);
    }

    @SuppressWarnings("unchecked")
    private static BedrockThroughputScheduler<BlockPos> scheduler(BedrockAdmissionPipelineTest.Fixture f)
            throws Exception {
        return (BedrockThroughputScheduler<BlockPos>) get(f.engine, BedrockEngine.class, "throughputScheduler");
    }

    private static BedrockThroughputScheduler<BlockPos> learn(BedrockAdmissionPipelineTest.Fixture f, int duration)
            throws Exception {
        var starts = scheduler(f);
        starts.beginTick(0, 6, 0, true);
        starts.started(OLD);
        for (int tick = 1; tick <= duration; tick++) starts.beginTick(tick, 6, 0, true);
        starts.observeCycles(owner -> BedrockThroughputScheduler.CycleState.COMPLETE);
        return starts;
    }

    private static long uses(BedrockAdmissionPipelineTest.Fixture f, InteractionHand hand) {
        return f.transport.packets.stream().filter(ServerboundUseItemOnPacket.class::isInstance)
                .map(ServerboundUseItemOnPacket.class::cast).filter(use -> use.getHand() == hand).count();
    }
}
//#endif
