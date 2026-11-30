package me.aleksilassila.litematica.printer.handler.handlers.print;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.utils.ConfigUtils.InteractionRange;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SortedSchematicTargetQueueTest {
    private static MovingPrintWindow physicalWindow(double x, double y, double z, double dx, double dz, double reach) {
        return new MovingPrintWindow(x, y, z, dx, dz, 0, new InteractionRange(null, 64, reach));
    }

    @Test void aMissingHandMaterialDoesNotClassifyTheSameMovingCandidateTwice() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var positions = java.util.stream.IntStream.range(0, 128)
                .mapToObj(i -> new BlockPos(i % 16, 0, i / 16)).toList();
        var window = physicalWindow(8.5, .5, 8.5, .1, 0, 64);
        var iterator = new MaterialBatchIterator(positions, () -> Items.GLASS, () -> null, item -> false,
                () -> java.util.Set.of(Items.STONE), () -> window, pos -> {
                    reads.incrementAndGet();
                    return pos.getX() % 2 == 0 ? Items.DIRT : Items.STONE;
                }, () -> true, pos -> true, pos -> {}, List.of(), BlockPos::compareTo);
        assertTrue(iterator.hasNext());
        reads.set(0);
        assertEquals(1, iterator.next().getX());
        assertEquals(128, reads.get());
    }

    @Test void aRemappedMovingTargetUsesTheLiveHandWhileTheReserveStillWins() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var positions = List.of(BlockPos.ZERO, BlockPos.ZERO.east(), BlockPos.ZERO.east(2));
        var window = physicalWindow(.5, .5, .5, .1, 0, 6);
        for (boolean reserved : List.of(false, true)) {
            Item[] materials = {Items.DIRT, Items.STONE, Items.DIRT};
            var iterator = new MaterialBatchIterator(positions, () -> Items.GLASS, () -> Items.DIRT,
                    item -> reserved && item == Items.GLASS, () -> java.util.Set.of(Items.STONE), () -> window,
                    pos -> materials[pos.getX()], () -> true, pos -> true, pos -> {}, List.of(), BlockPos::compareTo);
            assertTrue(iterator.hasNext()); // Open the segment before the world changes.
            materials[2] = Items.GLASS;
            assertEquals(positions.get(reserved ? 1 : 2), iterator.next());
        }
    }

    @Test void nearbyDemandKeepsCubeCornersAndUsesThePlayersFeetForBlockCenteredShapes() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var corner = new BlockPos(4, 0, 4);
        var belowFeet = new BlockPos(0, -4, 0);
        for (RadiusShapeType shape : RadiusShapeType.values()) {
            var window = new MovingPrintWindow(.5, 1.62, .5, -.1, 0, 0, new InteractionRange(shape, 4, 5.5));
            var demand = window.localDemand(List.of(window.protectionBounds()), Items.DIRT, 0, b -> true,
                    pos -> pos.equals(corner) ? Items.GLASS : pos.equals(belowFeet) ? Items.STONE : Items.AIR, p -> false);
            assertEquals(shape == RadiusShapeType.CUBE, demand.protectedItems().contains(Items.GLASS));
            assertEquals(shape == RadiusShapeType.CUBE, window.inRange(corner, 0));
            assertEquals(shape != RadiusShapeType.SPHERE, demand.protectedItems().contains(Items.STONE));
        }
        var shortReach = new MovingPrintWindow(.5, 1.62, .5, -.1, 0, 0,
                new InteractionRange(RadiusShapeType.CUBE, 4, 4.5));
        assertFalse(shortReach.inRange(corner, 0), "The cube must still respect physical reach");
    }

    @Test void aMovingDeliveryRanksOnceAndUsesTheCurrentHandAndDirection() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var hand = new AtomicReference<Item>(Items.GLASS);
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, hand::get,
                p -> p.getX() % 2 == 0 ? Items.DIRT : Items.STONE, () -> true, () -> null, () -> {
                    calls.incrementAndGet();
                    return java.util.Set.of(Items.STONE, Items.DIRT);
                });
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.updateMovement(physicalWindow(8.5, .5, 8.5, .1, 0, 64));
        for (int i = 0; i < 128; i++) queue.requeue(new BlockPos(i % 16, 0, i / 16));
        var ready = scheduler.readyOrdinaryTargets(1);
        assertEquals(me.aleksilassila.litematica.printer.handler.scan.ScanAvailability.READY, ready.availability());
        var iterator = ready.iterator();
        assertTrue(iterator.hasNext());
        assertEquals(0, iterator.next().getX());
        assertEquals(1, calls.get(), "Readiness must not repeatedly rank the same 128 positions");
        assertTrue(iterator.hasNext());
        queue.updateMovement(physicalWindow(8.5, .5, 8.5, -.1, 0, 64));
        hand.set(Items.STONE);
        assertEquals(15, iterator.next().getX(), "The earlier availability check cannot pin a stale target");
    }

    @Test void walkingOrdersReachableCarriedWorkAndPlansOnlyThisConstructionSegment() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var items = Map.of(0, Items.OAK_PLANKS, 1, Items.STONE, 4, Items.GLASS, 6, Items.SAND, 8, Items.DIRT);
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.FEATHER,
                pos -> items.get(pos.getX()), () -> true, () -> null, () -> java.util.Set.of(Items.GLASS, Items.STONE));
        for (int x : new int[]{0, 1, 4, 6, 7, 8}) queue.requeue(new BlockPos(x, 0, 0));
        queue.requeue(new BlockPos(2, 1, 0));
        queue.updateMovement(physicalWindow(3.5, 1.5, .5, -.25, 0, 2.5));
        // Walking west: glass to the east goes out of reach before stone to the west.
        assertEquals(4, queue.peekPosition().getX());
        queue.updateMovement(physicalWindow(3.5, 1.5, .5, .25, 0, 2.5));
        assertEquals(1, queue.peekPosition().getX(), "Turning re-ranks the same unconsumed snapshot");
        queue.updateMovement(physicalWindow(3.5, 1.5, .5, -.25, 0, 2.5));
        assertEquals(4, queue.iterator().next().getX());
        // Wood is ahead, just beyond current reach. Sand is behind and moving farther away.
        assertEquals(List.of(Items.STONE, Items.OAK_PLANKS),
                queue.upcomingOrdinaryMaterials((pos, item) -> true));
        assertEquals(List.of(Items.OAK_PLANKS),
                queue.upcomingOrdinaryMaterials((pos, item) -> item != Items.STONE));
        assertEquals(1, queue.iterator().next().getX(), "Planning must not claim a target");
        queue.updateMovement(null);
        assertTrue(queue.upcomingOrdinaryMaterials((pos, item) -> true).isEmpty());
    }

    @Test void aMaterialPlanBelongsOnlyToAnActiveOrdinaryWithdrawalOnItsOwnLayer() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.getY() != 0 ? Items.SAND : pos.getX() == 0 ? Items.STONE : Items.GLASS);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        scheduler.updateMovement(physicalWindow(.5, 1.5, .5, .25, 0, 4.5));
        BlockPos stone = BlockPos.ZERO, glass = stone.east(), sand = stone.above();
        for (BlockPos p : List.of(stone, glass, sand)) queue.requeue(p);
        assertTrue(scheduler.upcomingOrdinaryMaterials((p, i) -> true).isEmpty());
        assertEquals(stone, scheduler.readyOrdinaryTargets(1).iterator().next());
        scheduler.waitForMaterial(stone, 1, true, new Item[]{Items.STONE});
        assertEquals(stone, scheduler.ordinaryWithdrawalFor(Items.STONE));
        org.junit.jupiter.api.Assertions.assertNull(scheduler.ordinaryWithdrawalFor(Items.DIRT));
        assertEquals(List.of(Items.GLASS), scheduler.upcomingOrdinaryMaterials((p, i) -> true));
        queue.remove(glass);
        assertTrue(scheduler.upcomingOrdinaryMaterials((p, i) -> true).isEmpty());
        scheduler.clear();
        assertTrue(scheduler.upcomingOrdinaryMaterials((p, i) -> true).isEmpty());
    }

    @Test void returnProtectionUsesCompleteNearbyDemandEvenWhenMoreThan24MaterialsArePresent() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var window = physicalWindow(.5, 1.5, .5, .25, 0, 4.5);
        var box = new me.aleksilassila.litematica.printer.printer.PrinterBox(-2, 0, -2, 2, 1, 2);
        var materials = net.minecraft.core.registries.BuiltInRegistries.ITEM.stream()
                .filter(item -> item instanceof net.minecraft.world.item.BlockItem).limit(50).toList();
        java.util.function.Function<BlockPos, Item> lookup = pos -> materials.get(
                pos.getX() + 2 + 5 * (pos.getZ() + 2) + 25 * pos.getY());
        var demand = window.localDemand(List.of(box), Items.FEATHER, 0, ignored -> true, lookup, pos -> pos.equals(BlockPos.ZERO));
        var needed = demand.protectedItems();
        assertTrue(needed.containsAll(materials));
        assertTrue(needed.contains(Items.FEATHER));
        assertEquals(51, needed.size());
        assertTrue(demand.supplies().contains(lookup.apply(new BlockPos(-1, 0, 0))));
        assertFalse(demand.supplies().contains(lookup.apply(BlockPos.ZERO)), "Pending placement protects its material without buying another stack");
        assertFalse(demand.supplies().contains(lookup.apply(BlockPos.ZERO.above())), "Another layer is only protected");
        org.junit.jupiter.api.Assertions.assertNull(window.localDemand(List.of(box), Items.FEATHER, 0,
                ignored -> false, lookup, pos -> false), "An unloaded chunk cannot relax protection");
        org.junit.jupiter.api.Assertions.assertNull(window.localDemand(List.of(box), Items.FEATHER, 0,
                ignored -> true, pos -> pos.equals(BlockPos.ZERO) ? null : lookup.apply(pos), pos -> false),
                "A device with an unresolved material requirement preserves the normal protection");
        org.junit.jupiter.api.Assertions.assertNull(physicalWindow(0, 0, 0, .25, 0, 64).protectionBounds());
    }

    private static Block block(String id) {
        return BlockUtils.getBlock(Identifier.withDefaultNamespace(id));
    }

    @Test void aChosenMaterialGroupSurvivesAHandChangeAndAnEmptyHandAcrossRounds() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var held = new AtomicReference<Item>(Items.STONE);
        var queue = new SortedSchematicTargetQueue(engine, held::get,
                pos -> pos.getX() == 0 ? Items.GLASS : pos.getX() == 4 ? null : Items.STONE, () -> true, () -> null);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        for (int i = 0; i <= 5; i++) queue.requeue(new BlockPos(i, 0, 0));
        var round = scheduler.readyOrdinaryTargets(1).iterator();
        assertEquals(1, round.next().getX());
        held.set(Items.GLASS);
        assertEquals(2, scheduler.peekReadyTarget(2).getX());
        assertEquals(2, scheduler.readyOrdinaryTargets(2).iterator().next().getX());
        held.set(Items.AIR);
        assertEquals(3, scheduler.peekReadyTarget(3).getX());
        assertEquals(3, scheduler.readyOrdinaryTargets(3).iterator().next().getX());
        // x5 is the same material on the other side of a real device.
        assertEquals(0, round.next().getX());
        assertEquals(4, round.next().getX());
        assertEquals(5, round.next().getX());
    }

    @Test void alreadyVisitedDevicesCanWaitWhileTheSameRoundPlacesTheReadyTail() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.getX() < 12 ? null : Items.STONE, () -> true, () -> null);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        for (int x = 0; x < 30; x++) queue.requeue(new BlockPos(x, 0, 0));

        var round = scheduler.readyOrdinaryTargets(10L).iterator();
        for (int x = 0; x < 30; x++) {
            assertTrue(round.hasNext(), "A visited device ended the round before x=" + x);
            var target = round.next();
            assertEquals(x, target.getX());
            scheduler.removeRetry(target);
            if (x < 12) scheduler.deferUntil(target, 14L);
            else scheduler.onResult(target, new PrintPlacementResult(true, false,
                    PrintPlacementResult.TaskEvent.SUCCESS, 8), false);
        }
        assertFalse(round.hasNext());
        assertFalse(scheduler.readyOrdinaryTargets(13L).iterator().hasNext());
        var due = scheduler.readyOrdinaryTargets(14L).iterator();
        for (int x = 0; x < 12; x++) assertEquals(x, due.next().getX());
        assertFalse(due.hasNext());
    }

    @Test void aVisitedDeviceReadyNextTickRetainsPriorityOverTheUnfinishedTail() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.getX() == 0 ? null : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        for (int x = 0; x < 12; x++) queue.requeue(new BlockPos(x, 0, 0));
        var current = scheduler.readyOrdinaryTargets(10L).iterator();
        var device = current.next();
        scheduler.deferUntil(device, 11L);
        assertEquals(1, scheduler.peekReadyTarget(10L).getX());
        assertEquals(1, current.next().getX());
        assertEquals(device, scheduler.peekReadyTarget(11L));
        assertEquals(device, scheduler.readyOrdinaryTargets(11L).iterator().next());
    }

    @Test void aNewlyDeliveredHandPrecedesCarriedStockAndThePreviousGroup() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var hand = new AtomicReference<Item>(Items.STONE);
        var stockReads = new java.util.concurrent.atomic.AtomicInteger();
        var queue = new SortedSchematicTargetQueue(engine, hand::get,
                pos -> pos.getX() < 2 ? Items.STONE : Items.GLASS, () -> true, () -> null, () -> {
                    stockReads.incrementAndGet();
                    return java.util.Set.of(Items.STONE);
                });
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        for (int x = 0; x < 3; x++) queue.requeue(new BlockPos(x, 0, 0));
        assertEquals(0, scheduler.readyOrdinaryTargets(1).iterator().next().getX());
        hand.set(Items.GLASS);
        assertEquals(2, scheduler.peekReadyTarget(2).getX());
        assertEquals(2, scheduler.readyOrdinaryTargets(2).iterator().next().getX());
        assertEquals(0, stockReads.get(), "A usable hand needs no inventory lookup");
        assertEquals(1, scheduler.readyOrdinaryTargets(2).iterator().next().getX());
    }

    @Test void confirmedMissingGroupYieldsToTheNextReadyGroupUntilStockArrives() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var held = new AtomicReference<Item>(Items.AIR);
        var queue = new SortedSchematicTargetQueue(engine, held::get,
                pos -> pos.getX() < 3 ? Items.STONE : Items.GLASS, () -> true, () -> null);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        for (int i = 0; i < 5; i++) queue.requeue(new BlockPos(i, 0, 0));
        var round = scheduler.readyOrdinaryTargets(1).iterator();
        BlockPos missing = round.next();
        assertEquals(BlockPos.ZERO, missing);
        scheduler.waitForMaterial(missing, 1, false, new Item[]{Items.STONE});
        assertEquals(3, scheduler.peekReadyTarget(1).getX());
        assertEquals(3, round.next().getX());
        scheduler.wakeMaterials(items -> items[0] == Items.STONE);
        assertEquals(4, round.next().getX());
        assertEquals(1, round.next().getX());
    }

    @Test void correctlyPlacedOrdinaryBlocksDoNotInterruptAGroupOrRemainAsRetryFences() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos glass = BlockPos.ZERO, completed = glass.east(), stone = completed.east();
        var powder = block("white_concrete_powder").defaultBlockState();
        var current = new AtomicReference<>(powder);
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE, pos -> pos.equals(completed)
                ? PrintPlanner.batchMaterial(current.get(), powder, true) : pos.equals(glass) ? Items.GLASS : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        for (var pos : List.of(glass, completed, stone)) queue.requeue(pos);
        scheduler.deferUntil(completed, 20);
        assertEquals(2, scheduler.pendingTargetCount());
        assertEquals(stone, scheduler.readyOrdinaryTargets(1).iterator().next());
        assertEquals(glass, scheduler.readyOrdinaryTargets(2).iterator().next());
        assertFalse(scheduler.readyOrdinaryTargets(20).iterator().hasNext());
        current.set(Blocks.AIR.defaultBlockState());
        queue.requeue(completed);
        assertEquals(completed, scheduler.readyOrdinaryTargets(21).iterator().next(), "A later correction can offer the position again");
        var piston = Blocks.PISTON.defaultBlockState();
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(piston, piston, true));
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(piston, powder, true));
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(Blocks.AIR.defaultBlockState(), powder, false));
    }

    @Test void aRemovedPositionInAFiniteSnapshotCannotSplitTheRemainingMaterialRun() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos glass = BlockPos.ZERO, removed = glass.east(), stone = removed.east();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE, pos -> pos.equals(stone) ? Items.STONE : Items.GLASS);
        for (var pos : List.of(glass, removed, stone)) queue.requeue(pos);
        var finite = queue.iterator();
        queue.remove(removed);
        assertEquals(stone, finite.next());
        assertEquals(glass, finite.next());
        assertFalse(finite.hasNext());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anEarlierNewDeviceOrDueDeviceRetryLimitsThePreviouslyOpenMaterialGroup(boolean retry) {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos first = BlockPos.ZERO, glass = first.east(), device = glass.east(), stone = device.east();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(device) ? null : pos.equals(glass) ? Items.GLASS : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        for (var pos : List.of(first, glass, stone)) queue.requeue(pos);
        assertEquals(first, scheduler.readyOrdinaryTargets(1).iterator().next());
        if (retry) scheduler.deferUntil(device, 2);
        else queue.requeue(device);
        assertEquals(glass, scheduler.peekReadyTarget(2));
        var round = scheduler.readyOrdinaryTargets(2).iterator();
        assertEquals(glass, round.next());
        assertEquals(device, round.next());
        scheduler.removeRetry(device);
        assertEquals(stone, round.next());
    }

    @Test void pendingOrdinaryMaterialsDoNotFenceTheirNeighboursAndRejoinTheBatchWhenDue() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos other = BlockPos.ZERO, delayed = other.east(), same = delayed.east();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(other) ? Items.GLASS : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.requeue(other);
        queue.requeue(same);
        scheduler.waitForMaterial(delayed, 1, false, new Item[]{Items.STONE});
        assertEquals(same, scheduler.readyOrdinaryTargets(2).iterator().next());
        scheduler.wakeMaterialWaits(items -> true);
        assertEquals(delayed, scheduler.readyOrdinaryTargets(3).iterator().next());
        assertEquals(other, scheduler.readyOrdinaryTargets(4).iterator().next());
        assertEquals(0, scheduler.pendingTargetCount());
    }

    @Test void aNewlyScannedHeldMaterialExtendsTheCurrentRunBeforeAnotherWithdrawal() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos first = BlockPos.ZERO, other = first.east(), later = other.east();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(other) ? Items.GLASS : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.requeue(first);
        queue.requeue(other);
        assertEquals(first, scheduler.readyOrdinaryTargets(1).iterator().next());
        queue.requeue(later);
        assertEquals(later, scheduler.peekReadyTarget(2));
        assertEquals(later, scheduler.readyOrdinaryTargets(2).iterator().next());
        assertEquals(other, scheduler.readyOrdinaryTargets(3).iterator().next());
    }

    @Test void aLocalHandWaitDoesNotTurnOrdinaryTargetsIntoGeometricRetryFences() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var held = new AtomicReference<Item>(Items.FEATHER);
        BlockPos first = BlockPos.ZERO, other = first.east(), same = other.east(), device = same.east();
        var classifications = new java.util.concurrent.atomic.AtomicInteger();
        var queue = new SortedSchematicTargetQueue(engine, held::get, pos -> {
            classifications.incrementAndGet();
            return pos.equals(device) ? null : pos.equals(other) ? Items.OAK_PLANKS : Items.STONE;
        });
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        for (var pos : List.of(first, other, same, device)) queue.requeue(pos);
        var round = scheduler.readyOrdinaryTargets(1).iterator();
        assertEquals(first, round.next());
        scheduler.waitForHandSwitch(first, 1, 31);
        var waiting = PrintPlacementResult.deferred(false);
        for (var pos : List.of(other, same, device)) {
            assertEquals(pos, round.next());
            scheduler.onResult(pos, waiting, false);
        }
        assertFalse(round.hasNext(), "A returned target cannot be offered twice by this round");
        assertEquals(2, queue.pendingTargetCount());
        assertEquals(4, classifications.get(), "Returning an ordinary target reuses its classification");
        assertTrue(scheduler.retainedTargets().contains(device));
        held.set(Items.STONE);
        scheduler.resumeHandSwitch(2, receipt -> receipt == 31);
        var resumed = scheduler.readyOrdinaryTargets(2).iterator();
        for (var expected : List.of(first, same, other, device)) {
            assertEquals(expected, resumed.next());
            scheduler.removeRetry(expected);
        }
        assertFalse(resumed.hasNext());
    }

    @Test void aHandWaitCannotReclaimAWorkflowAnExpiredDeliveryOrAGenuineRetry() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE, pos -> Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        var pos = BlockPos.ZERO;
        var waiting = PrintPlacementResult.deferred(false);
        queue.requeue(pos);
        assertEquals(pos, scheduler.readyOrdinaryTargets(1).iterator().next());
        scheduler.onResult(pos, waiting, true);
        assertFalse(queue.finishDelivery(pos, true));
        assertEquals(0, scheduler.pendingTargetCount());

        queue.requeue(pos);
        assertEquals(pos, scheduler.readyOrdinaryTargets(2).iterator().next());
        scheduler.onResult(pos, PrintPlacementResult.worldBlocked(), false);
        scheduler.deferUntil(pos, 20);
        assertFalse(scheduler.readyOrdinaryTargets(3).iterator().hasNext());
        assertEquals(List.of(pos), scheduler.retainedTargets());
        assertEquals(0, queue.pendingTargetCount());

        scheduler.removeRetry(pos);
        queue.requeue(pos);
        assertEquals(pos, scheduler.readyOrdinaryTargets(3).iterator().next());
        scheduler.setSortedMode(false);
        assertFalse(queue.finishDelivery(pos, true));
        assertEquals(0, queue.pendingTargetCount());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void confirmedHandKeepsTheRemainingSameMaterialAheadOfAnOldLookahead(boolean withdrawal) {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var held = new AtomicReference<Item>(Items.FEATHER);
        var first = BlockPos.ZERO;
        BlockPos other = first.east(), same = other.east();
        var q = new SortedSchematicTargetQueue(engine, held::get,
                p -> p.equals(other) ? Items.OAK_PLANKS : Items.STONE);
        var scheduler = new PrintTargetScheduler(q, () -> {});
        for (var p : List.of(first, other, same)) q.requeue(p);
        var oldRound = scheduler.readyOrdinaryTargets(1);
        assertEquals(first, oldRound.iterator().next());
        if (withdrawal) scheduler.waitForMaterial(first, 1, true, new Item[]{Items.STONE});
        else scheduler.waitForHandSwitch(first, 1, 31);
        assertEquals(me.aleksilassila.litematica.printer.handler.scan.ScanAvailability.READY, oldRound.availability());
        held.set(Items.STONE);
        if (withdrawal) scheduler.wakeMaterials(items -> true);
        else scheduler.resumeHandSwitch(2, receipt -> receipt == 31);
        var resumed = scheduler.readyOrdinaryTargets(2).iterator();
        assertEquals(first, resumed.next());
        scheduler.removeRetry(first);
        assertEquals(same, scheduler.peekReadyTarget(2));
        assertEquals(same, resumed.next());
        assertEquals(other, resumed.next());
    }
    @Test void supportedPowderLogsAndBottomSlabsCanShareABatchButDevicesAndWaterStagesCannot() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        for (var block : List.of(block("white_concrete_powder"), Blocks.CRYING_OBSIDIAN, Blocks.OAK_LOG,
                block("yellow_stained_glass"), Blocks.OAK_SLAB, block("red_wool"))) {
            assertEquals(block.asItem(), PrintPlanner.batchMaterial(block.defaultBlockState(), true));
        }
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(block("white_concrete_powder").defaultBlockState(), false));
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true), true));
        for (var device : List.of(Blocks.PISTON, Blocks.OBSERVER, Blocks.REDSTONE_BLOCK, Blocks.TNT, Blocks.HOPPER)) {
            org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(device.defaultBlockState(), true));
        }
    }
    @Test void currentMaterialStaysWithinItsLayerAndCannotCrossADeviceOrRetry() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var held = new AtomicReference<Item>(Items.STONE);
        var p = java.util.stream.IntStream.range(0, 7).mapToObj(i -> new BlockPos(i, 10, 0)).toList();
        var upper = p.getFirst().above();
        var materials = Map.of(p.get(0), Items.OAK_PLANKS, p.get(1), Items.STONE,
                p.get(2), Items.OAK_PLANKS, p.get(4), Items.STONE, p.get(6), Items.OAK_PLANKS, upper, Items.STONE);
        var q = new SortedSchematicTargetQueue(engine, held::get, materials::get);
        for (int i : new int[]{0, 1, 2, 3, 4, 6}) q.requeue(p.get(i));
        q.requeue(upper);
        var scheduler = new PrintTargetScheduler(q, () -> {});
        scheduler.deferUntil(p.get(5), 0);
        var round = scheduler.readyOrdinaryTargets(1).iterator();
        assertEquals(p.get(1), scheduler.peekReadyTarget(1));
        assertEquals(p.get(1), round.next());
        held.set(Items.OAK_PLANKS);
        var rest = new ArrayList<BlockPos>();
        round.forEachRemaining(rest::add);
        assertEquals(List.of(p.get(0), p.get(2), p.get(3), p.get(4), p.get(5), p.get(6), upper), rest);
    }
    @Test
    void exhaustedCleanSourceDoesNotRefillAfterQueueDrains() {
        assertFalse(SortedSchematicTargetQueue.shouldRefill(
                20L, 19L, false, false, 0, 256, 16));
    }

    @Test
    void liveSourceRefillsBelowLowWater() {
        assertTrue(SortedSchematicTargetQueue.shouldRefill(
                20L, 19L, false, true, 15, 256, 16));
    }

    @Test
    void dirtyRevisionRefillsAnExhaustedSource() {
        assertTrue(SortedSchematicTargetQueue.shouldRefill(
                20L, 19L, true, false, 0, 256, 16));
    }

    @Test
    void requeuedTargetIsDeferredToTheNextIterationPass() {
        SortedSchematicTargetQueue queue = new SortedSchematicTargetQueue(null);
        BlockPos missingTarget = new BlockPos(1, 2, 3);
        queue.requeue(missingTarget);

        var currentPass = queue.iterator();
        assertEquals(missingTarget, currentPass.next());
        queue.requeue(missingTarget);

        assertFalse(currentPass.hasNext());
        assertEquals(missingTarget, queue.iterator().next());
    }

    @Test
    void bufferedCandidatesUseStableRowsAndLayersAcrossRefillBatches() {
        ScanEngine engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        SortedSchematicTargetQueue queue = new SortedSchematicTargetQueue(engine);
        BlockPos firstRow = new BlockPos(0, 10, 0);
        BlockPos secondRowStart = new BlockPos(7, 10, 1);
        BlockPos secondRowEnd = new BlockPos(0, 10, 1);
        BlockPos upperLayer = new BlockPos(0, 11, 0);
        queue.requeue(upperLayer);
        queue.requeue(secondRowEnd);
        queue.requeue(firstRow);
        queue.requeue(secondRowStart);

        List<BlockPos> result = new ArrayList<>();
        queue.forEach(result::add);

        assertEquals(List.of(firstRow, secondRowStart, secondRowEnd, upperLayer), result);
    }

    @Test
    void insertionsCannotReplaceRemovedSnapshotTargetsWithinTheSamePass() {
        ScanEngine engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        SortedSchematicTargetQueue queue = new SortedSchematicTargetQueue(engine);
        BlockPos first = new BlockPos(0, 0, 0);
        BlockPos second = new BlockPos(1, 0, 0);
        BlockPos later = new BlockPos(2, 0, 0);
        queue.requeue(first);
        queue.requeue(second);
        var iterator = queue.iterator();
        assertEquals(first, iterator.next());
        queue.remove(second);
        queue.requeue(later);
        assertFalse(iterator.hasNext());
        assertEquals(later, queue.iterator().next());
    }
}
