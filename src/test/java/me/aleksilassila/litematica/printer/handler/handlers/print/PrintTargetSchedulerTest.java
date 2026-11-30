package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrintTargetSchedulerTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anExpiredUnopenedWithdrawalCanBeDiscoveredAgainWithoutAnInventoryGain(boolean sorted) {
        var targets = ordinaryTargets();
        targets.setSortedMode(sorted);
        BlockPos pos = new BlockPos(3, 1, 4);
        targets.waitForMaterial(pos, 10L, true, new Item[]{Items.QUARTZ_SLAB});
        assertFalse(targets.acceptScanCandidate(pos));
        targets.releaseUnopenedWithdrawal(pos);
        assertTrue(targets.acceptScanCandidate(pos));
        assertFalse(targets.needsMaterial(Items.QUARTZ_SLAB));
    }

    private static PrintTargetScheduler ordinaryTargets() {
        var engine = new me.aleksilassila.litematica.printer.handler.scan.ScanEngine(
                () -> null, () -> null, new me.aleksilassila.litematica.printer.handler.scan.ScanCache());
        return new PrintTargetScheduler(new SortedSchematicTargetQueue(engine), () -> {});
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmedLocalHandSwapResumesItsConsumerWithoutAnInventoryGain(boolean sorted) {
        var targets = ordinaryTargets();
        targets.setSortedMode(sorted);
        BlockPos stone = BlockPos.ZERO, bricks = stone.east();
        targets.deferUntil(stone, 10);
        targets.deferUntil(bricks, 10);
        assertEquals(stone, targets.readyOrdinaryTargets(10).iterator().next());
        targets.removeRetry(stone);
        targets.waitForHandSwitch(stone, 10, 31);

        targets.resumeHandSwitch(10, receipt -> {
            throw new AssertionError("A same-tick hand prediction cannot approve a placement");
        });
        assertEquals(bricks, targets.peekReadyTarget(10));
        // The two stacks only exchanged slots. There is no inventory gain or provider callback.
        targets.resumeHandSwitch(11, receipt -> receipt == 31);
        assertEquals(stone, targets.peekReadyTarget(11));
        var resumed = targets.readyOrdinaryTargets(11).iterator();
        assertEquals(stone, resumed.next());
        targets.removeRetry(stone);
        assertEquals(bricks, resumed.next());
    }

    @Test
    void rejectedHandSwitchCannotBlockAnotherMaterialOrReclaimItsOldPosition() {
        var targets = ordinaryTargets();
        BlockPos stone = BlockPos.ZERO, bricks = stone.east();
        targets.deferUntil(stone, 3);
        targets.deferUntil(bricks, 3);
        assertEquals(stone, targets.readyOrdinaryTargets(3).iterator().next());
        targets.removeRetry(stone);
        targets.waitForHandSwitch(stone, 3, 17);
        targets.resumeHandSwitch(4, receipt -> false);
        assertEquals(bricks, targets.peekReadyTarget(4));
        targets.resumeHandSwitch(9, receipt -> {
            throw new AssertionError("A rejected swap cannot regain priority after its confirmation window");
        });
        assertEquals(bricks, targets.readyOrdinaryTargets(9).iterator().next());
        targets.removeRetry(bricks);
        assertEquals(stone, targets.readyOrdinaryTargets(10).iterator().next(),
                "The old target remains available for an ordinary retry");

        targets.removeRetry(stone);
        targets.waitForHandSwitch(stone, 10, 18);
        targets.retainWithin(List.of(new PrinterBox(bricks)), pos -> true);
        targets.resumeHandSwitch(11, receipt -> true);
        assertFalse(targets.readyOrdinaryTargets(11).iterator().hasNext(),
                "A late confirmation cannot revive a target outside the current selection");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deliveredMaterialResumesItsTargetBeforeTheRestOfAnOpenRound(boolean sorted) {
        var targets = ordinaryTargets();
        targets.setSortedMode(sorted);
        BlockPos first = BlockPos.ZERO, second = first.above();
        targets.deferUntil(first, 10L);
        targets.deferUntil(second, 10L);
        var round = targets.readyOrdinaryTargets(10L).iterator();
        assertEquals(first, round.next());
        targets.removeRetry(first);
        var requirement = new Item[]{Items.STONE};
        targets.waitForMaterial(first, 10L, true, requirement);
        assertTrue(targets.needsMaterial(Items.STONE));
        assertFalse(targets.needsMaterial(Items.BRICKS));

        targets.wakeMaterials(items -> false);
        targets.wakeMaterialWaits(items -> true);
        assertEquals(second, targets.peekReadyTarget(10L));
        targets.wakeMaterials(items -> items == requirement);
        assertEquals(first, targets.peekReadyTarget(11L));
        var resumed = targets.readyOrdinaryTargets(11L).iterator();
        assertEquals(first, resumed.next());
        assertFalse(targets.needsMaterial(Items.STONE));
        targets.removeRetry(first);
        assertEquals(second, resumed.next());
        targets.removeRetry(second);
        assertFalse(resumed.hasNext());
    }

    @Test
    void previewFindsColdRefillWithoutOpeningOrConsumingAnotherRound() {
        var engine = new me.aleksilassila.litematica.printer.handler.scan.ScanEngine(
                () -> null, () -> null, new me.aleksilassila.litematica.printer.handler.scan.ScanCache());
        var fresh = new SortedSchematicTargetQueue(engine);
        var targets = new PrintTargetScheduler(fresh, () -> {});
        targets.readyOrdinaryTargets(10L);
        var pos = new BlockPos(3, 4, 5);
        fresh.requeue(pos);
        for (int i = 0; i < 100; i++) assertEquals(pos, targets.peekReadyTarget(10L));
        assertEquals(1, fresh.pendingTargetCount());
        assertEquals(pos, targets.readyOrdinaryTargets(11L).iterator().next());
        assertFalse(targets.readyOrdinaryTargets(11L).iterator().hasNext());
        var later = pos.above();
        fresh.requeue(later);
        assertEquals(later, targets.peekReadyTarget(11L));
        assertEquals(later, targets.readyOrdinaryTargets(12L).iterator().next());
    }

    @Test
    void previewMergesNewDueRetriesOnlyAfterTheCurrentRoundIsExhausted() {
        var engine = new me.aleksilassila.litematica.printer.handler.scan.ScanEngine(
                () -> null, () -> null, new me.aleksilassila.litematica.printer.handler.scan.ScanCache());
        var fresh = new SortedSchematicTargetQueue(engine);
        var targets = new PrintTargetScheduler(fresh, () -> {});
        BlockPos first = BlockPos.ZERO, second = first.above(), future = first.above(2);
        fresh.requeue(first);
        fresh.requeue(second);
        var round = targets.readyOrdinaryTargets(10L).iterator();
        assertEquals(first, round.next());
        targets.deferUntil(first, 10L);
        targets.deferUntil(future, 30L);
        assertEquals(second, targets.peekReadyTarget(10L));
        assertEquals(second, round.next());
        assertEquals(first, targets.peekReadyTarget(10L));
        targets.removeRetry(first);
        assertEquals(null, targets.peekReadyTarget(29L));
        assertEquals(future, targets.peekReadyTarget(30L));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ordinaryRetrySurvivesACompletedScanUntilSuccess(boolean sorted) {
        SortedSchematicTargetQueue freshTargets = new SortedSchematicTargetQueue(null);
        PrintTargetScheduler targets = new PrintTargetScheduler(freshTargets, () -> {});
        BlockPos pos = new BlockPos(1, 2, 3);
        targets.setSortedMode(sorted);

        targets.onResult(pos, PrintPlacementResult.deferred(false), false);
        assertTrue(targets.hasRunnableWork());
        assertEquals(List.of(pos), targets.retainedTargets());
        assertFalse(freshTargets.iterator().hasNext(), "A retry must not occupy the fresh target buffer");
        assertFalse(targets.acceptScanCandidate(pos));

        targets.onResult(pos, new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, -1), false);
        assertFalse(targets.hasRunnableWork());
        assertTrue(targets.acceptScanCandidate(pos));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transientRetriesAreRetainedOnceOutsideTheFreshBuffer(boolean sorted) {
        SortedSchematicTargetQueue freshTargets = new SortedSchematicTargetQueue(null);
        PrintTargetScheduler targets = new PrintTargetScheduler(freshTargets, () -> {});
        BlockPos pos = new BlockPos(1, 2, 3);
        targets.setSortedMode(sorted);

        for (PrintPlacementResult result : List.of(
                PrintPlacementResult.deferred(false),
                PrintPlacementResult.failure(false, false),
                PrintPlacementResult.cancelled(false))) {
            targets.onResult(pos, result, false);
            targets.onResult(pos, result, false);

            assertEquals(List.of(pos), targets.retainedTargets(), result.taskEvent().name());
            assertFalse(freshTargets.iterator().hasNext(), "Deferred work must leave capacity for new targets");
            assertFalse(targets.acceptScanCandidate(pos));

            targets.removeRetry(pos);
            assertTrue(targets.retainedTargets().isEmpty());
            assertTrue(targets.acceptScanCandidate(pos));
            assertFalse(targets.hasRunnableWork());
        }
    }

    @Test
    void sortedModeChangeAndMaterialRefreshDiscardOldCandidates() {
        AtomicInteger sourceResets = new AtomicInteger();
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), sourceResets::incrementAndGet);
        BlockPos pos = new BlockPos(4, 5, 6);
        targets.setSortedMode(false);
        targets.onResult(pos, PrintPlacementResult.failure(false, false), false);

        assertTrue(targets.setSortedMode(true));
        assertFalse(targets.hasRunnableWork());
        assertEquals(1, sourceResets.get());

        targets.onResult(pos, PrintPlacementResult.failure(false, false), false);
        assertTrue(targets.hasRunnableWork());
        targets.invalidateCandidates();
        assertFalse(targets.hasRunnableWork());
        assertEquals(2, sourceResets.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryOutsideCurrentScanScopeIsDiscarded(boolean sorted) {
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), () -> {});
        BlockPos pos = new BlockPos(20, 2, 3);
        targets.setSortedMode(sorted);
        targets.onResult(pos, PrintPlacementResult.deferred(false), false);

        targets.retainWithin(List.of(new PrinterBox(0, 0, 0, 5, 5, 5)), posInRange -> true);

        assertFalse(targets.hasRunnableWork());
        assertTrue(targets.acceptScanCandidate(pos));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryRejectedByCurrentReachIsDiscardedWithoutRemovingInScopeWork(boolean sorted) {
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), () -> {});
        BlockPos reachable = new BlockPos(1, 2, 3);
        BlockPos unreachable = new BlockPos(4, 2, 3);
        targets.setSortedMode(sorted);
        targets.onResult(reachable, PrintPlacementResult.deferred(false), false);
        targets.onResult(unreachable, PrintPlacementResult.deferred(false), false);

        targets.retainWithin(List.of(new PrinterBox(0, 0, 0, 5, 5, 5)), reachable::equals);

        assertEquals(List.of(reachable), targets.retainedTargets());
        assertFalse(targets.acceptScanCandidate(reachable));
        assertTrue(targets.acceptScanCandidate(unreachable));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void materialUnavailableStopsAnEarlierTransientRetry(boolean sorted) {
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), () -> {});
        BlockPos pos = new BlockPos(1, 2, 3);
        targets.setSortedMode(sorted);
        targets.onResult(pos, PrintPlacementResult.deferred(false), false);

        targets.onResult(pos, PrintPlacementResult.materialUnavailable(false), false);

        assertFalse(targets.hasRunnableWork(), "Missing material must wait for an inventory wake-up");
        assertTrue(targets.retainedTargets().isEmpty());
        assertTrue(targets.acceptScanCandidate(pos));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void worldBlockedStopsAnEarlierTransientRetry(boolean sorted) {
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), () -> {});
        BlockPos pos = new BlockPos(1, 2, 3);
        targets.setSortedMode(sorted);
        targets.onResult(pos, PrintPlacementResult.deferred(false), false);

        targets.onResult(pos, PrintPlacementResult.worldBlocked(), false);

        assertFalse(targets.hasRunnableWork(), "An unsupported falling target must wait for a world update");
        assertTrue(targets.retainedTargets().isEmpty());
        assertTrue(targets.acceptScanCandidate(pos));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void submittedPlacementStopsAnEarlierTransientRetry(boolean sorted) {
        PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(null), () -> {});
        BlockPos pos = new BlockPos(1, 2, 3);
        targets.setSortedMode(sorted);
        targets.onResult(pos, PrintPlacementResult.deferred(false), false);

        targets.onResult(pos, new PrintPlacementResult(
                true, false, PrintPlacementResult.TaskEvent.QUEUED, 8), false);

        assertFalse(targets.hasRunnableWork(), "A submitted placement must wait for its existing confirmation path");
        assertTrue(targets.retainedTargets().isEmpty());
        assertTrue(targets.acceptScanCandidate(pos));
    }
    @Test
    void ordinaryRetriesShareTheFreshCandidateRankInsteadOfPrepending() {
        var engine = new me.aleksilassila.litematica.printer.handler.scan.ScanEngine(
                () -> null, () -> null, new me.aleksilassila.litematica.printer.handler.scan.ScanCache());
        var targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(engine), () -> {});
        BlockPos first = new BlockPos(0, 10, 0);
        BlockPos retry = new BlockPos(7, 10, 1);
        BlockPos last = new BlockPos(0, 10, 1);
        targets.onResult(retry, PrintPlacementResult.deferred(false), false);
        var selected = targets.mergeOrdinaryTargets(List.of(first, last));
        var result = new java.util.ArrayList<BlockPos>();
        selected.forEach(result::add);
        assertEquals(List.of(first, retry, last), result);
    }
}
