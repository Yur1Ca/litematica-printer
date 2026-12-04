//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.scan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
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

import static me.aleksilassila.litematica.printer.handler.scan.ScanIntegrationFixture.drain;
import static org.junit.jupiter.api.Assertions.*;

class SortedSchematicTargetQueueIntegrationTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void denseColdLayerCollectsAcrossBoundedSlicesBeforeOpeningTheFirstGroup() throws Exception {
        try (var f = new ScanIntegrationFixture(64)) {
            me.aleksilassila.litematica.printer.config.Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(0);
            var queue = new SortedSchematicTargetQueue(f.engine(), () -> net.minecraft.world.item.Items.AIR,
                    pos -> pos.getX() % 2 == 0 ? net.minecraft.world.item.Items.GLASS : net.minecraft.world.item.Items.STONE,
                    () -> true, () -> null);
            for (int tick = 10; tick < 13; tick++) {
                f.tick(tick);
                var slice = queue.iterable(f.boxes, f.level, f.schematic, f.player, 16, false, pos -> true);
                assertEquals(ScanAvailability.PAUSED, queue.availability());
                assertFalse(slice.iterator().hasNext());
                assertNull(queue.peekPosition());
            }
            List<BlockPos> result = List.of();
            for (int tick = 13; tick < 16 && result.isEmpty(); tick++) {
                f.tick(tick);
                result = drain(queue.iterable(f.boxes, f.level, f.schematic, f.player, 16, false, pos -> true));
            }
            assertEquals(64, new HashSet<>(result).size());
            assertTrue(result.subList(0, 32).stream().allMatch(pos -> pos.getX() % 2 == 0));
            assertTrue(result.subList(32, 64).stream().allMatch(pos -> pos.getX() % 2 == 1));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void coldPlanUsesTheSharedDiscoveryAllowanceForClassification(boolean expensive) throws Exception {
        var work = me.aleksilassila.litematica.printer.config.Configs.Core.WORK_PER_TICK;
        int oldWork = work.getIntegerValue();
        try (var f = new ScanIntegrationFixture(1024)) {
            work.setIntegerValue(4096);
            me.aleksilassila.litematica.printer.config.Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(0);
            var nanos = new AtomicLong();
            var cost = new AtomicLong();
            f.useClock(nanos::get);
            var queue = new SortedSchematicTargetQueue(f.engine(), () -> net.minecraft.world.item.Items.AIR, pos -> {
                nanos.addAndGet(cost.get());
                return net.minecraft.world.item.Items.STONE;
            }, () -> true, () -> null);
            f.tick(10);
            queue.iterable(f.boxes, f.level, f.schematic, f.player, 16);
            assertEquals(ScanAvailability.PAUSED, queue.availability());
            f.tick(11);
            if (expensive) cost.set(ScanWorkSlice.configuredTimeLimitNanos() / 4);
            queue.iterable(f.boxes, f.level, f.schematic, f.player, 0);
            long accepted = f.cache.metricsFor("print").acceptedTargets();
            if (expensive) {
                assertEquals(4, accepted);
                assertTrue(drain(f.scan("next-owner", f.boxes, 0, ScanIntent.PRINT)).isEmpty());
            } else {
                assertTrue(accepted > 256 && accepted <= work.getIntegerValue());
            }
        } finally {
            work.setIntegerValue(oldWork);
        }
    }

    @Test void firstColdSliceChargesClassificationAndResumesWithoutLosingTargets() throws Exception {
        try (var f = new ScanIntegrationFixture(64)) {
            me.aleksilassila.litematica.printer.config.Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(0);
            var nanos = new AtomicLong();
            f.useClock(nanos::get);
            long classificationCost = ScanWorkSlice.configuredTimeLimitNanos() / 20;
            var queue = new SortedSchematicTargetQueue(f.engine(), () -> net.minecraft.world.item.Items.AIR, pos -> {
                nanos.addAndGet(classificationCost);
                return pos.getX() % 2 == 0 ? net.minecraft.world.item.Items.GLASS : net.minecraft.world.item.Items.STONE;
            }, () -> true, () -> null);

            f.tick(10);
            assertTrue(drain(queue.iterable(f.boxes, f.level, f.schematic, f.player, 0)).isEmpty());
            assertEquals(20, f.cache.metricsFor("print").acceptedTargets());
            assertEquals(ScanAvailability.PAUSED, queue.availability());

            List<BlockPos> result = new ArrayList<>();
            for (int tick = 11; tick <= 14 && queue.hasPendingWork(); tick++) {
                f.tick(tick);
                result.addAll(drain(queue.iterable(f.boxes, f.level, f.schematic, f.player, 0)));
            }
            assertEquals(64, result.size());
            assertEquals(new HashSet<>(ScanIntegrationFixture.positions(64)), new HashSet<>(result));
            assertTrue(result.subList(0, 32).stream().allMatch(pos -> pos.getX() % 2 == 0));
            assertTrue(result.subList(32, 64).stream().allMatch(pos -> pos.getX() % 2 == 1));
            assertEquals(ScanAvailability.COMPLETE, queue.availability());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 255, 256, 257, 300, 512, 513})
    void fullBuffersPreserveEveryCandidateAndEachBatchOrder(int count) throws Exception {
        try (var fixture = new ScanIntegrationFixture(count)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            List<BlockPos> source = orderedSource(count);
            List<BlockPos> all = new ArrayList<>();
            int consumed = 0;
            long tick = 10;
            do {
                fixture.tick(tick++);
                List<BlockPos> actual = drain(queue.iterable(
                        fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0));
                int end = Math.min(count, consumed + 256);
                assertEquals(sortedBatch(source.subList(consumed, end)), actual,
                        "The boundary candidate must remain in the next batch, with the entire batch ordered correctly");
                assertEquals(actual.size(), fixture.cache.metricsFor("print").acceptedTargets(),
                        "Checking whether the buffer is full must not prefetch or consume another source candidate");
                all.addAll(actual);
                consumed = end;
                assertTrue(tick < 20, "The source must eventually report completion");
            } while (consumed < count || queue.hasPendingWork());
            assertEquals(count, all.size());
            assertEquals(new HashSet<>(source), new HashSet<>(all));
            assertEquals(all.size(), new HashSet<>(all).size(), "Clean batches must not duplicate candidates");
            assertEquals(ScanAvailability.COMPLETE, queue.availability());

            fixture.tick(tick);
            assertTrue(drain(queue.iterable(fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)).isEmpty());
            assertEquals(0, fixture.cache.metricsFor("print").acceptedTargets(),
                    "A clean completed queue must not restart the scan");
        }
    }

    @Test void boundedPausedSourceContinuesAcrossTicksWithoutMissingOrRepeatingCandidates() throws Exception {
        try (var fixture = new ScanIntegrationFixture(30)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            List<BlockPos> source = orderedSource(30);
            List<BlockPos> all = new ArrayList<>();
            for (int offset = 0; offset < 30; offset += 7) {
                fixture.tick(10 + offset);
                List<BlockPos> actual = drain(queue.iterable(
                        fixture.boxes, fixture.level, fixture.schematic, fixture.player, 7));
                assertEquals(sortedBatch(source.subList(offset, Math.min(30, offset + 7))), actual);
                all.addAll(actual);
                if (offset + 7 < 30) assertEquals(ScanAvailability.PAUSED, queue.availability());
            }
            assertEquals(30, new HashSet<>(all).size());
            fixture.tick(50);
            assertTrue(drain(queue.iterable(fixture.boxes, fixture.level, fixture.schematic, fixture.player, 7)).isEmpty());
            assertEquals(ScanAvailability.COMPLETE, queue.availability());
        }
    }

    @Test void aChangedSourceAtTheLastOldCandidateKeepsItsFollowUpPass() throws Exception {
        try (var fixture = new ScanIntegrationFixture(257)) {
            var oldBoxes = List.of(new PrinterBox(0, 0, 0, 15, 0, 15));
            var expandedBoxes = List.of(new PrinterBox(0, 0, 0, 15, 1, 15));
            fixture.tick(10);
            assertEquals(255, drain(fixture.cache.iterable("print_sorted", oldBoxes,
                    fixture.level, fixture.schematic, fixture.player, 255, ScanIntent.PRINT, pos -> true)).size());
            var queue = new SortedSchematicTargetQueue(fixture.engine());

            assertEquals(1, drain(queue.iterable(
                    expandedBoxes, fixture.level, fixture.schematic, fixture.player, 1)).size());

            assertTrue(queue.hasPendingWork(),
                    "The old cursor ending does not complete a newer source revision");
            List<BlockPos> following = new ArrayList<>();
            for (int tick = 11; tick <= 13 && queue.hasPendingWork(); tick++) {
                fixture.tick(tick);
                following.addAll(drain(queue.iterable(
                        expandedBoxes, fixture.level, fixture.schematic, fixture.player, 0)));
            }
            assertTrue(following.contains(new BlockPos(0, 1, 0)),
                    "The newly exposed target must not depend on a future world update");
        }
    }

    @Test void duplicateRetryIsRetainedOnceAlongsideTheNextUnconsumedBatch() throws Exception {
        try (var fixture = new ScanIntegrationFixture(300)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            fixture.tick(10);
            List<BlockPos> first = drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0));
            BlockPos retry = first.getFirst();
            queue.requeue(retry);
            queue.requeue(retry);
            queue.requeue(null);
            fixture.tick(11);
            List<BlockPos> expected = new ArrayList<>(List.of(retry));
            expected.addAll(sortedBatch(orderedSource(300).subList(256, 272)));
            List<BlockPos> actual = drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0));
            assertEquals(expected, actual, "A warm refill adds a bounded slice alongside the existing target");
            fixture.tick(12);
            actual.addAll(drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)));
            expected.addAll(sortedBatch(orderedSource(300).subList(272, 300)));
            assertEquals(expected, actual);
            assertEquals(45, new HashSet<>(actual).size(), "The retry and every following candidate remain unique");
        }
    }

    @Test void aWarmRefillSkipsClassificationForPositionsAlreadyInTheQueue() throws Exception {
        try (var f = new ScanIntegrationFixture(256)) {
            var queue = new SortedSchematicTargetQueue(f.engine(), () -> Items.AIR, pos -> Items.STONE);
            List<BlockPos> expected = orderedSource(256);
            expected.subList(0, 128).forEach(queue::requeue);
            f.tick(1);

            var scope = List.of(new PrinterBox(0, 0, 0, 15, 0, 15));
            var refill = queue.iterable(scope, f.level, f.schematic, f.player, 0);

            assertEquals(16, f.cache.metricsFor("print").scannedBlocks());
            assertEquals(16, f.cache.metricsFor("print").acceptedTargets());
            assertEquals(expected.subList(0, 144), drain(refill));
        }
    }

    @Test void aBufferedDirtyTargetCanStillRetryAndBeOfferedAgainAfterItsOwnerReleasesIt() throws Exception {
        try (var f = new ScanIntegrationFixture(1)) {
            var queue = new SortedSchematicTargetQueue(f.engine(), () -> Items.COBBLESTONE, pos -> Items.COBBLESTONE);
            var scheduler = new PrintTargetScheduler(queue, () -> {});
            scheduler.setSortedMode(true);
            var target = BlockPos.ZERO;
            var scope = List.of(new PrinterBox(target));
            var permitted = new AtomicBoolean(true);
            scheduler.retainWithin(scope, pos -> permitted.get());
            queue.requeue(target);

            f.tick(1);
            f.cache.invalidate(target);
            scheduler.replenishSortedPositions(scope, f.level, f.schematic, f.player, 0);
            assertEquals(0, f.cache.metricsFor("print").acceptedTargets());
            assertEquals(target, scheduler.readyOrdinaryTargets(1).iterator().next());
            scheduler.onResult(target, PrintPlacementResult.worldBlocked(), false);
            scheduler.deferUntil(target, 3);
            assertFalse(scheduler.readyOrdinaryTargets(2).iterator().hasNext());

            f.tick(3);
            assertEquals(target, scheduler.readyOrdinaryTargets(3).iterator().next());
            scheduler.onResult(target, PrintPlacementResult.materialUnavailable(true), false);
            scheduler.waitForMaterial(target, 3, true, new Item[]{Items.COBBLESTONE});
            scheduler.releaseUnopenedWithdrawal(target);
            permitted.set(false);
            f.tick(4);
            scheduler.replenishSortedPositions(scope, f.level, f.schematic, f.player, 0);
            assertFalse(scheduler.readyOrdinaryTargets(4).iterator().hasNext());

            permitted.set(true);
            f.cache.invalidate(target);
            f.tick(5);
            scheduler.replenishSortedPositions(scope, f.level, f.schematic, f.player, 0);
            assertEquals(target, scheduler.readyOrdinaryTargets(5).iterator().next());
        }
    }

    @Test void slowConsumptionAcrossLowWaterRefillsPreservesEveryCandidate() throws Exception {
        try (var fixture = new ScanIntegrationFixture(513)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            List<BlockPos> actual = new ArrayList<>();
            long tick = 10;
            do {
                fixture.tick(tick++);
                var iterator = queue.iterable(
                        fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0).iterator();
                if (iterator.hasNext()) actual.add(iterator.next());
                assertTrue(tick < 600, "Low-water refills must eventually complete");
            } while (queue.hasPendingWork());
            assertEquals(513, actual.size());
            assertEquals(new HashSet<>(orderedSource(513)), new HashSet<>(actual));
        }
    }

    @Test void observingAFullBufferDoesNotConsumeTheSourceAgainWithinOrAcrossTicks() throws Exception {
        try (var fixture = new ScanIntegrationFixture(513)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            fixture.tick(10);
            queue.iterable(fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0);
            assertEquals(256, fixture.cache.metricsFor("print").acceptedTargets());
            for (int i = 0; i < 10; i++) {
                assertTrue(queue.iterable(fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)
                        .iterator().hasNext());
            }
            assertEquals(256, fixture.cache.metricsFor("print").acceptedTargets());
            fixture.tick(11);
            queue.iterable(fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0);
            assertEquals(0, fixture.cache.metricsFor("print").acceptedTargets());
            assertEquals(sortedBatch(orderedSource(513).subList(0, 256)), drain(queue));
        }
    }

    @Test void aReadyRoundCreatedBeforeTheFirstScanInheritsItsSourceGuard() throws Exception {
        try (var f = new ScanIntegrationFixture(4)) {
            var queue = new SortedSchematicTargetQueue(f.engine());
            queue.requeue(BlockPos.ZERO);
            queue.requeue(BlockPos.ZERO.east());
            var ready = queue.bufferedPositions();
            var iterator = ready.iterator();
            assertEquals(BlockPos.ZERO, iterator.next());
            f.tick(10);
            queue.iterable(f.boxes, f.level, f.schematic, f.player, 0, false, pos -> true);
            assertTrue(iterator.hasNext());
            f.cache.resetOwner("print_sorted");
            assertFalse(ready.isValid());
            assertFalse(iterator.hasNext());
        }
    }

    @Test void replacingTheBufferCannotReviveAnOldMergedLookahead() throws Exception {
        try (var fixture = new ScanIntegrationFixture(2)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            fixture.tick(10);
            Iterable<BlockPos> source = queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0);
            var merged = StableCandidateMerge.merge(List.of(), source, fixture.engine().targetComparator("print"));
            var oldIterator = merged.iterator();
            assertTrue(oldIterator.hasNext(), "The old view now owns one prefetched candidate");

            queue.clear();
            queue.requeue(BlockPos.ZERO);

            assertFalse(oldIterator.hasNext(), "A newly valid buffer cannot make the old view valid again");
            assertThrows(java.util.NoSuchElementException.class, oldIterator::next);
            assertEquals(ScanAvailability.COMPLETE, merged.availability());
            assertEquals(List.of(BlockPos.ZERO), drain(queue));
        }
    }

    @Test void aCompletedMatchingSourceRepairsAMissedWorldEventOnItsLazyProbe() throws Exception {
        try (var fixture = new ScanIntegrationFixture(1)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            fixture.level.world.put(BlockPos.ZERO, fixture.schematic.getBlockState(BlockPos.ZERO));
            fixture.tick(1);
            assertTrue(drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)).isEmpty());
            assertEquals(ScanAvailability.COMPLETE, queue.availability());
            long dirty = fixture.engine().dirtyVersion();

            // Model a missed block notification: change the observation without invalidation.
            fixture.level.world.put(BlockPos.ZERO, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            fixture.tick(21);

            assertEquals(List.of(BlockPos.ZERO), drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)),
                    "A completed buffer must allow the source's due repair to produce work");
            assertEquals(dirty, fixture.engine().dirtyVersion(), "Repair must not require a block invalidation event");
        }
    }

    @Test void anExplicitOwnerResetRedeliversACompletedSourceWithoutDirtyingTheWorld() throws Exception {
        try (var fixture = new ScanIntegrationFixture(1)) {
            var engine = fixture.engine();
            var queue = new SortedSchematicTargetQueue(engine);
            fixture.tick(1);
            assertEquals(List.of(BlockPos.ZERO), drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)));
            assertEquals(ScanAvailability.COMPLETE, queue.availability());
            long dirty = engine.dirtyVersion();

            engine.resetOwner("print_sorted");
            fixture.tick(2);

            assertEquals(List.of(BlockPos.ZERO), drain(queue.iterable(
                    fixture.boxes, fixture.level, fixture.schematic, fixture.player, 0)),
                    "Owner offer reset must reach the buffer even when dirty revision is unchanged");
            assertEquals(dirty, engine.dirtyVersion());
        }
    }

    private static List<BlockPos> orderedSource(int count) {
        List<BlockPos> result = ScanIntegrationFixture.positions(count);
        result.sort(referenceOrder());
        return result;
    }

    private static List<BlockPos> sortedBatch(List<BlockPos> source) {
        List<BlockPos> expected = new ArrayList<>(source);
        expected.sort(referenceOrder());
        return expected;
    }

    private static Comparator<BlockPos> referenceOrder() {
        // Independent global X-Z-Y reference, including negative world-row parity.
        return Comparator.comparingInt((BlockPos pos) -> pos.getY())
                .thenComparingInt(BlockPos::getZ)
                .thenComparingLong(pos -> Math.floorMod(pos.getZ(), 2) == 0
                        ? pos.getX() : -(long) pos.getX());
    }
}
//#endif
