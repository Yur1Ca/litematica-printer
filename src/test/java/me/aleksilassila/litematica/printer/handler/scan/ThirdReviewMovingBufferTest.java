//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.handler.handlers.print.MovingPrintWindow;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.utils.ConfigUtils.InteractionRange;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static me.aleksilassila.litematica.printer.handler.scan.RawPrinterBoxFixture.rawBox;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThirdReviewMovingBufferTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void aMovingPlayerScansEachCompletedWindowOnlyOnce() throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            Configs.Core.ITERATOR_SHAPE.setOptionListValue(RadiusShapeType.SPHERE);
            var position = Entity.class.getDeclaredField("position");
            position.setAccessible(true);
            var engine = fixture.engine();

            for (int startX = 0; startX < 8; startX++) {
                position.set(fixture.player, new Vec3(startX + 2.5, 0, 0.5));
                fixture.tick(startX + 1L);
                var scope = List.of(rawBox(startX, 0, 0, startX + 4, 0, 0));
                var visits = new AtomicInteger();
                var source = engine.iterable("print", scope, fixture.level, fixture.schematic, fixture.player,
                        0, ScanIntent.PRINT, pos -> true, pos -> {
                            visits.incrementAndGet();
                            return true;
                        });

                var expected = IntStream.rangeClosed(startX, startX + 4).mapToObj(x -> new BlockPos(x, 0, 0))
                        .sorted(engine.targetComparator("print")).toList();
                assertEquals(expected, ScanIntegrationFixture.drain(source));
                assertEquals(expected.size(), visits.get(), "Changing both the box and reach must rebuild only once");
            }
            assertEquals(1, fixture.level.readsAt(new BlockPos(4, 0, 0)), "The overlapping cells keep their cached facts");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aSmallScopeChangeKeepsEarlierPrefetchedTargetsAndInvalidatesTheOldView(boolean shrink) throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            fixture.tick(1);
            var original = (ScanCandidateIterable) queue.iterable(
                    List.of(rawBox(0, 0, 0, 15, 0, 0)), fixture.level, fixture.schematic,
                    fixture.player, 8, false, pos -> true);
            assertEquals(8, fixture.cache.metricsFor("print").acceptedTargets(),
                    "The first source slice must already have prefetched the complete first row");
            var oldIterator = original.iterator();
            assertTrue(oldIterator.hasNext());
            assertEquals(BlockPos.ZERO, oldIterator.next());

            fixture.tick(2);
            var moved = (ScanCandidateIterable) queue.iterable(
                    List.of(shrink ? rawBox(1, 0, 0, 15, 0, 0) : rawBox(0, 0, 0, 16, 0, 0)),
                    fixture.level, fixture.schematic, fixture.player, 8, false, pos -> true);

            assertFalse(original.isValid(), "A changed scope must invalidate an already-created buffer view");
            assertFalse(oldIterator.hasNext(), "The old iterator must not consume entries from the new view");
            assertEquals(List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0), new BlockPos(3, 0, 0),
                            new BlockPos(4, 0, 0), new BlockPos(5, 0, 0), new BlockPos(6, 0, 0), new BlockPos(7, 0, 0)),
                    ScanIntegrationFixture.drain(moved),
                    "Still-in-scope prefetched coordinates must remain ahead of the cursor's next row starting at X=8");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aScopeChangeRetainsTheSchedulersUnconsumedWarmLookahead(boolean shrink) throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            fixture.tick(1);
            queue.iterable(List.of(rawBox(0, 0, 0, 15, 0, 0)), fixture.level,
                    fixture.schematic, fixture.player, 8, false, targets::acceptScanCandidate);
            assertEquals(8, queue.pendingTargetCount());

            var ready = targets.readyOrdinaryTargets(1L);
            assertEquals(ScanAvailability.READY, ready.availability());
            assertEquals(BlockPos.ZERO, ready.iterator().next());
            targets.onResult(BlockPos.ZERO,
                    new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, -1), false);
            // Reading availability leaves X=1 in the same queue until a target is actually selected.
            assertEquals(ScanAvailability.READY, ready.availability());
            assertEquals(7, queue.pendingTargetCount());
            assertEquals(7, targets.pendingTargetCount());

            fixture.tick(2);
            var movedScope = List.of(shrink ? rawBox(1, 0, 0, 15, 0, 0) : rawBox(0, 0, 0, 16, 0, 0));
            targets.retainWithin(movedScope, pos -> true);
            queue.iterable(movedScope, fixture.level, fixture.schematic, fixture.player, 8, false,
                    targets::acceptScanCandidate);

            assertEquals(IntStream.range(1, 8).mapToObj(x -> new BlockPos(x, 0, 0)).toList(),
                    ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(2L)),
                    "The still-in-scope scheduler lookahead must precede the retained buffer after movement");
        }
    }

    @Test void aScopeChangeDiscardsTheSchedulersNowOutOfScopeWarmLookahead() throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            fixture.tick(1);
            queue.iterable(List.of(rawBox(0, 0, 0, 15, 0, 0)), fixture.level,
                    fixture.schematic, fixture.player, 8, false, targets::acceptScanCandidate);
            var ready = targets.readyOrdinaryTargets(1L);
            assertEquals(BlockPos.ZERO, ready.iterator().next());
            assertEquals(ScanAvailability.READY, ready.availability());
            assertEquals(7, queue.pendingTargetCount());

            fixture.tick(2);
            var movedScope = List.of(rawBox(2, 0, 0, 15, 0, 0));
            targets.retainWithin(movedScope, pos -> true);
            queue.iterable(movedScope, fixture.level, fixture.schematic, fixture.player, 8, false,
                    targets::acceptScanCandidate);

            assertEquals(IntStream.range(2, 8).mapToObj(x -> new BlockPos(x, 0, 0)).toList(),
                    ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(2L)),
                    "Retaining a lookahead must still respect the latest source scope");
        }
    }

    @Test void anOutOfScopeDeviceStopsFencingReadyMaterialsUntilItsScopeReturns() throws Exception {
        try (var fixture = new ScanIntegrationFixture(64)) {
            var missing = new BlockPos(2, 0, 0);
            var device = new BlockPos(1, 0, 1);
            var held = new BlockPos(2, 0, 2);
            var positions = Set.of(missing, device, held);
            var originalScope = List.of(rawBox(1, 0, 0, 3, 0, 2));
            var movedScope = List.of(rawBox(2, 0, 0, 3, 0, 2));
            var queue = new SortedSchematicTargetQueue(fixture.engine(), () -> Items.WHITE_STAINED_GLASS,
                    pos -> pos.equals(device) ? null : pos.equals(held) ? Items.WHITE_STAINED_GLASS : Items.BIRCH_LOG,
                    () -> true, () -> null, () -> Set.of(Items.WHITE_STAINED_GLASS));
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            fixture.tick(1);
            targets.retainWithin(originalScope, positions::contains);
            targets.replenishSortedPositions(originalScope, fixture.level, fixture.schematic, fixture.player, 8);
            assertEquals(3, queue.pendingTargetCount());
            assertEquals(ScanAvailability.READY, targets.readyOrdinaryTargets(1L).availability());
            assertEquals(missing, targets.peekReadyTarget(1L), "An in-scope device must still fence the later group");

            fixture.tick(2);
            targets.retainWithin(movedScope, positions::contains);
            assertEquals(List.of(held, missing), ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(2L)),
                    "The current scope must apply before warm dispatch or any cold refill");
            for (var pos : List.of(held, missing)) {
                fixture.level.world.put(pos, fixture.schematic.getBlockState(pos));
                fixture.cache.invalidate(pos);
                targets.onResult(pos, new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, 8), false);
            }
            targets.replenishSortedPositions(movedScope, fixture.level, fixture.schematic, fixture.player, 8);
            assertEquals(0, queue.pendingTargetCount());

            fixture.tick(3);
            targets.retainWithin(originalScope, positions::contains);
            assertEquals(List.of(device), ScanIntegrationFixture.drain(
                    targets.sortedPositions(originalScope, fixture.level, fixture.schematic, fixture.player, 8)),
                    "The returning scope must discover the unchanged device exactly once");
        }
    }

    @Test void aDeviceLeavingTheWorkSphereStopsFencingHeldMaterialUntilReentry() throws Exception {
        try (var fixture = new ScanIntegrationFixture(64)) {
            var missing = new BlockPos(2, 0, 0);
            var device = new BlockPos(1, 0, 1);
            var held = new BlockPos(2, 0, 2);
            var secondHeld = new BlockPos(3, 0, 2);
            var positions = Set.of(missing, device, held, secondHeld);
            var scope = List.of(rawBox(1, 0, 0, 3, 0, 2));
            var range = new InteractionRange(RadiusShapeType.SPHERE, 6, 5.5);
            var inside = new MovingPrintWindow(6.90, 2.8, .5, -.09, 0, 0, range);
            var outside = new MovingPrintWindow(6.99, 2.8, .5, .09, 0, 0, range);
            Predicate<BlockPos> initialReach = pos -> positions.contains(pos) && range.contains(pos, inside.x(), inside.y(), inside.z(), 0);
            Predicate<BlockPos> movedReach = pos -> positions.contains(pos) && range.contains(pos, outside.x(), outside.y(), outside.z(), 0);
            var queue = new SortedSchematicTargetQueue(fixture.engine(), () -> Items.CYAN_STAINED_GLASS,
                    pos -> pos.equals(device) ? null : pos.equals(missing) ? Items.BIRCH_LOG : Items.CYAN_STAINED_GLASS,
                    () -> true, () -> null, () -> Set.of(Items.CYAN_STAINED_GLASS));
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            assertTrue(range.contains(device, inside.x(), inside.y(), inside.z(), 0));
            assertFalse(range.contains(device, outside.x(), outside.y(), outside.z(), 0));
            assertTrue(range.contains(held, outside.x(), outside.y(), outside.z(), 0));
            assertTrue(range.contains(secondHeld, outside.x(), outside.y(), outside.z(), 0));

            fixture.tick(1);
            targets.updateMovement(inside);
            targets.retainWithin(scope, initialReach);
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 8);
            assertEquals(4, queue.pendingTargetCount());
            assertEquals(ScanAvailability.READY, targets.readyOrdinaryTargets(1).availability());
            assertEquals(missing, targets.peekReadyTarget(1), "The reachable device must fence held materials behind it");

            fixture.tick(2);
            targets.updateMovement(outside);
            var rechecked = new java.util.ArrayList<BlockPos>();
            targets.retainWithin(scope, pos -> {
                rechecked.add(pos);
                return movedReach.test(pos);
            });
            assertEquals(List.of(device), rechecked, "Only buffered construction barriers need an extra reach check");
            var placed = targets.readyOrdinaryTargets(2).iterator().next();
            assertTrue(placed.equals(held) || placed.equals(secondHeld),
                    () -> "An out-of-range device still fenced the held glass; selected " + placed);
            fixture.level.world.put(placed, fixture.schematic.getBlockState(placed));
            fixture.cache.invalidate(placed);
            targets.onResult(placed, new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, 8), false);

            fixture.tick(3);
            targets.updateMovement(inside);
            targets.retainWithin(scope, initialReach);
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 8);
            assertEquals(List.of(missing, device, placed.equals(held) ? secondHeld : held),
                    ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(3)),
                    "Re-entering the sphere must restore the device fence and deliver the device exactly once");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDeliveredOrdinaryBlockCanReturnToTheBufferAfterBrieflyLeavingReach(boolean satisfiedWhileAway) throws Exception {
        try (var fixture = new ScanIntegrationFixture(64)) {
            var edge = new BlockPos(1, 0, 1);
            var furtherIn = new BlockPos(3, 0, 2);
            var scope = List.of(rawBox(1, 0, 0, 3, 0, 2));
            var range = new InteractionRange(RadiusShapeType.SPHERE, 6, 5.5);
            Predicate<BlockPos> inside = pos -> range.contains(pos, 6.90, 2.8, .5, 0);
            Predicate<BlockPos> outside = pos -> range.contains(pos, 6.99, 2.8, .5, 0);
            var queue = new SortedSchematicTargetQueue(fixture.engine(), () -> Items.STONE,
                    pos -> fixture.level.getBlockState(pos).isAir() ? Items.STONE : Items.AIR);
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            assertTrue(inside.test(edge));
            assertFalse(outside.test(edge));
            assertTrue(outside.test(furtherIn));

            fixture.tick(1);
            targets.retainWithin(scope, pos -> pos.equals(edge) && inside.test(pos));
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 8);
            assertEquals(1, queue.pendingTargetCount());

            fixture.tick(2);
            targets.retainWithin(scope, outside);
            assertEquals(edge, targets.readyOrdinaryTargets(2L).iterator().next());
            // The execution runner rejects the consumed warm candidate at the live reach boundary.
            targets.retainOutsideReach(edge);
            queue.requeue(furtherIn);
            if (satisfiedWhileAway) fixture.level.world.put(edge, Blocks.STONE.defaultBlockState());

            fixture.tick(3);
            targets.retainWithin(scope, outside);
            assertEquals(List.of(furtherIn), ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(3L)));

            fixture.tick(4);
            targets.retainWithin(scope, inside);
            assertEquals(satisfiedWhileAway ? List.of() : List.of(edge),
                    ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(4L)),
                    "Re-entering reach must recover the known candidate without waiting for a new source pass");
        }
    }

    @Test void hiddenDevicesAtTheRefillThresholdLeaveRoomForTheNextSourceTarget() throws Exception {
        try (var fixture = new ScanIntegrationFixture(32)) {
            var devices = IntStream.range(0, 16).mapToObj(x -> new BlockPos(x, 0, 0)).toList();
            var ordinary = new BlockPos(15, 0, 1);
            var scope = List.of(rawBox(0, 0, 0, 15, 0, 1));
            var queue = new SortedSchematicTargetQueue(fixture.engine(), () -> Items.STONE,
                    pos -> pos.getZ() == 0 ? null : Items.STONE);
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);

            fixture.tick(1);
            targets.retainWithin(scope, pos -> pos.getZ() == 0 || pos.equals(ordinary));
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 16);
            assertEquals(devices.size(), queue.pendingTargetCount());
            assertEquals(devices.getFirst(), targets.peekReadyTarget(1));

            fixture.tick(2);
            targets.retainWithin(scope, ordinary::equals);
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 1);
            assertEquals(List.of(ordinary), ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(2)),
                    "Sixteen hidden devices must not suppress a one-target refill from the same clean source");
            targets.onResult(ordinary, new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, 8), false);

            fixture.tick(3);
            targets.retainWithin(scope, pos -> pos.getZ() == 0);
            targets.replenishSortedPositions(scope, fixture.level, fixture.schematic, fixture.player, 16);
            assertEquals(devices, ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(3)),
                    "Every returned device must be dispatched once in its original construction order");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"source", "epoch", "clear", "mode"})
    void aReplacedSourceDoesNotResurrectTheSchedulersWarmLookahead(String replacement) throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            var targets = new PrintTargetScheduler(queue, () -> {});
            targets.setSortedMode(true);
            var scope = List.of(rawBox(0, 0, 0, 15, 0, 0));
            targets.retainWithin(scope, pos -> true);
            fixture.tick(1);
            queue.iterable(scope, fixture.level, fixture.schematic, fixture.player, 8, false,
                    targets::acceptScanCandidate);
            var ready = targets.readyOrdinaryTargets(1L);
            assertEquals(BlockPos.ZERO, ready.iterator().next());
            assertEquals(ScanAvailability.READY, ready.availability());
            assertEquals(7, queue.pendingTargetCount());

            switch (replacement) {
                case "source" -> {
                    fixture.replaceTarget(Blocks.AIR.defaultBlockState());
                    fixture.tick(2);
                    queue.iterable(scope, fixture.level, fixture.schematic, fixture.player, 8, false,
                            targets::acceptScanCandidate);
                }
                case "epoch" -> {
                    for (BlockPos pos : ScanIntegrationFixture.positions(16)) {
                        fixture.level.world.put(pos, fixture.schematic.getBlockState(pos));
                    }
                    fixture.epoch = fixture.epoch.next();
                    fixture.tick(2);
                    queue.iterable(scope, fixture.level, fixture.schematic, fixture.player, 8, false,
                            targets::acceptScanCandidate);
                }
                case "clear" -> targets.clearSorted();
                case "mode" -> assertTrue(targets.setSortedMode(false));
                default -> throw new AssertionError(replacement);
            }

            assertEquals(List.of(), ScanIntegrationFixture.drain(targets.readyOrdinaryTargets(2L)),
                    "A source, epoch or explicit clear must discard the old held coordinate instead of reoffering it");
            assertEquals(0, queue.pendingTargetCount());
            assertEquals(0, targets.pendingTargetCount());
        }
    }

    @Test void aNewEarlierDirtySourceOfferStillPrecedesTheRetainedBuffer() throws Exception {
        try (var fixture = new ScanIntegrationFixture(16)) {
            var queue = new SortedSchematicTargetQueue(fixture.engine());
            var scope = List.of(rawBox(0, 0, 0, 15, 0, 0));
            fixture.tick(1);
            var initial = queue.iterable(scope, fixture.level, fixture.schematic, fixture.player, 8).iterator();
            assertEquals(BlockPos.ZERO, initial.next());

            fixture.cache.invalidate(BlockPos.ZERO);
            fixture.tick(2);
            var repaired = queue.iterable(scope, fixture.level, fixture.schematic, fixture.player, 8).iterator();
            assertEquals(BlockPos.ZERO, repaired.next(), "An earlier dirty offer must not remain behind the old buffer tail");
            assertEquals(new BlockPos(1, 0, 0), repaired.next());
        }
    }

    @Test void aWarm4096TargetBufferDoesNotSortAgainForEveryShortIteration() {
        var timing = new RuntimeTiming(true, new AtomicLong()::incrementAndGet);
        var queue = timedQueue(timing);
        for (int x = 0; x < 4096; x++) queue.requeue(new BlockPos(x, 0, 0));
        List<BlockPos> actual = new ArrayList<>();
        for (int slice = 0; slice < 32; slice++) actual.add(queue.iterator().next());

        assertEquals(IntStream.range(0, 32).mapToObj(x -> new BlockPos(x, 0, 0)).toList(), actual);
        assertEquals(0, sortCalls(timing),
                "Already-monotone retained work must not perform a full-buffer sort for every one-target slice");
    }

    @Test void anInverseInsertionSortsOnceWithoutJoiningAnAlreadyCreatedIterator() {
        var timing = new RuntimeTiming(true, new AtomicLong()::incrementAndGet);
        var queue = timedQueue(timing);
        queue.requeue(new BlockPos(1, 0, 0));
        queue.requeue(new BlockPos(2, 0, 0));
        var oldIterator = queue.iterator();
        assertEquals(new BlockPos(1, 0, 0), oldIterator.next());
        queue.requeue(BlockPos.ZERO);

        var nextIterator = queue.iterator();
        assertEquals(BlockPos.ZERO, nextIterator.next());
        assertEquals(new BlockPos(2, 0, 0), oldIterator.next(),
                "Reordering live storage must not add the new coordinate to an older finite snapshot");
        assertFalse(nextIterator.hasNext());
        assertFalse(queue.iterator().hasNext());
        assertEquals(1, sortCalls(timing), "One inverse insertion requires one repair sort, not a sort per iterator");
    }

    private static SortedSchematicTargetQueue timedQueue(RuntimeTiming timing) {
        return new SortedSchematicTargetQueue(new ScanEngine(() -> RuntimeEpoch.INITIAL, () -> null, new ScanCache(timing)));
    }

    private static long sortCalls(RuntimeTiming timing) {
        return timing.snapshot().samples().stream().filter(sample -> sample.stage() == RuntimeTiming.Stage.PRINT_SORT)
                .mapToLong(RuntimeTiming.Sample::calls).sum();
    }
}
//#endif
