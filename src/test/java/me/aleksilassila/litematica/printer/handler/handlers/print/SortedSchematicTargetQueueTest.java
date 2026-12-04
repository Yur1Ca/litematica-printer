package me.aleksilassila.litematica.printer.handler.handlers.print;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.ConfigUtils.InteractionRange;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SortedSchematicTargetQueueTest {
    private static MovingPrintWindow physicalWindow(double x, double y, double z, double dx, double dz, double reach) {
        return new MovingPrintWindow(x, y, z, dx, dz, 0, new InteractionRange(null, 64, reach));
    }

    @Test void aMissingHandMaterialRanksEachMovingCandidateOnce() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.GLASS,
                pos -> pos.getX() % 2 == 0 ? Items.DIRT : Items.STONE,
                () -> false, () -> null, () -> java.util.Set.of(Items.STONE));
        var window = physicalWindow(8.5, .5, 8.5, .1, 0, 64);
        queue.updateMovement(window);
        for (int i = 0; i < 128; i++) queue.requeue(new BlockPos(i % 16, 0, i / 16));
        assertEquals(1, queue.peekPosition(pos -> {
            checks.incrementAndGet();
            return true;
        }).getX());
        assertEquals(128, checks.get());
    }

    @Test void aMovingTargetUsesTheLiveHandWhileTheReserveStillWins() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var positions = List.of(BlockPos.ZERO, BlockPos.ZERO.east(), BlockPos.ZERO.east(2));
        var window = physicalWindow(.5, .5, .5, .1, 0, 6);
        for (boolean reserved : List.of(false, true)) {
            Item[] materials = {Items.DIRT, Items.STONE, Items.GLASS};
            var hand = new AtomicReference<>(Items.FEATHER);
            var queue = new SortedSchematicTargetQueue(engine, hand::get, pos -> materials[pos.getX()],
                    () -> true, () -> reserved ? Items.GLASS : null, () -> java.util.Set.of(Items.STONE));
            queue.updateMovement(window);
            positions.forEach(queue::requeue);
            var round = queue.iterator();
            assertTrue(round.hasNext());
            hand.set(Items.GLASS);
            assertEquals(positions.get(reserved ? 1 : 2), round.next());
        }
    }

    @Test void nearbyDemandKeepsCubeCornersAndUsesThePlayersFeetForBlockCenteredShapes() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var corner = new BlockPos(4, 0, 4);
        var belowFeet = new BlockPos(0, -4, 0);
        for (RadiusShapeType shape : RadiusShapeType.values()) {
            var window = new MovingPrintWindow(.5, 1.62, .5, -.1, 0, 0, new InteractionRange(shape, 4, 5.5));
            var demand = window.localDemand(List.of(window.protectionBounds()), Items.DIRT, 0, false, b -> true,
                    pos -> pos.equals(corner) ? Items.GLASS : pos.equals(belowFeet) ? Items.STONE : Items.AIR, p -> false);
            assertEquals(shape == RadiusShapeType.CUBE, demand.protectedItems().contains(Items.GLASS));
            assertEquals(shape == RadiusShapeType.CUBE, window.inRange(corner, 0));
            assertEquals(shape != RadiusShapeType.SPHERE, demand.protectedItems().contains(Items.STONE));
        }
        var shortReach = new MovingPrintWindow(.5, 1.62, .5, -.1, 0, 0,
                new InteractionRange(RadiusShapeType.CUBE, 4, 4.5));
        assertFalse(shortReach.inRange(corner, 0), "The cube must still respect physical reach");
    }

    @Test void nearbyBoxSuppliesPreferTargetsStillReachableAfterAWithdrawal() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var leaving = new BlockPos(5, 0, 8);
        var ahead = new BlockPos(11, 0, 8);
        var window = physicalWindow(8.5, 1.62, 8.5, .5, 0, 5.5);
        var demand = window.localDemand(List.of(window.protectionBounds()), Items.DIRT, 0, false, box -> true,
                pos -> pos.equals(leaving) ? Items.STONE : pos.equals(ahead) ? Items.GLASS : Items.AIR, pos -> false);

        assertTrue(window.inRange(leaving, 3));
        assertFalse(window.inRange(leaving, 6));
        assertTrue(window.inRange(ahead, 6));
        assertEquals(List.of(Items.GLASS, Items.STONE), demand.supplies());
        assertTrue(demand.protectedItems().containsAll(List.of(Items.GLASS, Items.STONE, Items.DIRT)));
    }

    @Test void movingWithdrawalChoosesMaterialThatWillStayReachableWhileTheBoxOpens() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var rear = new BlockPos(5, 0, 8);
        var front = new BlockPos(11, 0, 8);
        var stock = new AtomicReference<Set<Item>>(Set.of());
        var queue = new SortedSchematicTargetQueue(new ScanEngine(() -> null, () -> null, new ScanCache()),
                () -> Items.FEATHER, pos -> pos.equals(rear) ? Items.STONE : Items.GLASS,
                () -> true, () -> null, stock::get);
        queue.requeue(rear);
        queue.requeue(front);
        var east = physicalWindow(8.5, 1.62, 8.5, .5, 0, 5.5);
        queue.updateMovement(east);
        assertTrue(east.inRange(rear, 3) && east.inRange(front, 3));
        assertEquals(front, queue.peekPosition());
        queue.updateMovement(physicalWindow(8.5, 1.62, 8.5, -.5, 0, 5.5));
        assertEquals(rear, queue.peekPosition());
        queue.updateMovement(east);
        stock.set(Set.of(Items.GLASS, Items.STONE));
        assertEquals(rear, queue.peekPosition(), "Both materials can be placed before opening a box");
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

    @Test void theOpenSourceBoxCanMatchMaterialsRankedAfterTheFirst24WithinTheSameSegment() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var window = new MovingPrintWindow(.47, 1.62, .36, .1, 0, 0,
                new InteractionRange(RadiusShapeType.SPHERE, 6, 5.5));
        var positions = new ArrayList<BlockPos>();
        for (var pos : BlockPos.betweenClosed(-2, 0, -2, 2, 0, 2)) positions.add(pos.immutable());
        positions.add(new BlockPos(0, 0, 3));
        positions.sort(java.util.Comparator.comparingDouble(window::supplyOrder));

        Item blackGlass = block("black_stained_glass").asItem();
        var boxStock = List.of(Items.CRACKED_DEEPSLATE_TILES, blackGlass, Items.DIAMOND_BLOCK);
        var earlier = net.minecraft.core.registries.BuiltInRegistries.ITEM.stream()
                .filter(item -> item instanceof net.minecraft.world.item.BlockItem && item != Items.AIR && !boxStock.contains(item))
                .limit(24).toList();
        var byPos = new java.util.HashMap<BlockPos, Item>();
        for (int i = 0; i < earlier.size(); i++) byPos.put(positions.get(i), earlier.get(i));
        byPos.put(positions.get(24), Items.CRACKED_DEEPSLATE_TILES);
        byPos.put(positions.get(25), blackGlass);
        var device = new BlockPos(0, 0, 4);
        var later = new BlockPos(0, 0, 5);
        byPos.put(later, Items.DIAMOND_BLOCK);
        var queue = new SortedSchematicTargetQueue(new ScanEngine(() -> null, () -> null, new ScanCache()),
                () -> Items.FEATHER, byPos::get);
        positions.forEach(queue::requeue);
        queue.requeue(device);
        queue.requeue(later);
        queue.updateMovement(window);
        assertTrue(window.inRange(later, 6), "The device alone excludes this otherwise reachable source item");

        var plan = queue.upcomingOrdinaryMaterials((pos, item) -> true);
        assertEquals(earlier, plan.stream().limit(24).toList());
        assertEquals(List.of(Items.CRACKED_DEEPSLATE_TILES, blackGlass),
                plan.stream().filter(boxStock::contains).toList(), "The open box matches after the segment is ranked");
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
        assertEquals(stone, scheduler.withdrawalFor(Items.STONE));
        org.junit.jupiter.api.Assertions.assertNull(scheduler.withdrawalFor(Items.DIRT));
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
                .filter(item -> item instanceof net.minecraft.world.item.BlockItem && !PrintPlanner.isGuideStock(item))
                .limit(50).toList();
        java.util.function.Function<BlockPos, Item> lookup = pos -> materials.get(
                pos.getX() + 2 + 5 * (pos.getZ() + 2) + 25 * pos.getY());
        var demand = window.localDemand(List.of(box), Items.FEATHER, 0, false, ignored -> true, lookup, pos -> pos.equals(BlockPos.ZERO));
        var needed = demand.protectedItems();
        assertTrue(needed.containsAll(materials));
        assertTrue(needed.contains(Items.FEATHER));
        assertEquals(51, needed.size());
        assertTrue(demand.supplies().contains(lookup.apply(new BlockPos(-1, 0, 0))));
        assertFalse(demand.supplies().contains(lookup.apply(BlockPos.ZERO)), "Pending placement protects its material without buying another stack");
        assertFalse(demand.supplies().contains(lookup.apply(BlockPos.ZERO.above())), "Another layer is only protected");
        org.junit.jupiter.api.Assertions.assertNull(window.localDemand(List.of(box), Items.FEATHER, 0, true,
                ignored -> false, lookup, pos -> false), "An unloaded chunk cannot relax protection");
        var partial = window.localDemand(List.of(box), Items.FEATHER, 0, true, ignored -> true,
                pos -> pos.equals(BlockPos.ZERO) ? null : lookup.apply(pos), pos -> false);
        org.junit.jupiter.api.Assertions.assertNull(partial.protectedItems(),
                "A device with an unresolved material requirement preserves the normal protection");
        assertTrue(partial.supplies().contains(lookup.apply(BlockPos.ZERO.east())));
        assertFalse(partial.supplies().contains(lookup.apply(BlockPos.ZERO.above())));
        org.junit.jupiter.api.Assertions.assertNull(physicalWindow(0, 0, 0, .25, 0, 64).protectionBounds());
    }

    @Test void knownGuideMaterialsProtectStockWithoutBecomingOptionalSupplies() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var window = physicalWindow(.5, 1.5, .5, .25, 0, 5);
        var box = new PrinterBox(0, 0, 0, 2, 0, 0);
        var hopper = Blocks.HOPPER.defaultBlockState();
        var stairs = Blocks.OAK_STAIRS.defaultBlockState();
        var materials = List.of(PrintPlanner.guideStock(hopper), PrintPlanner.guideStock(stairs), Items.STONE);
        var demand = window.localDemand(List.of(box), Items.DIRT, 0, false,
                ignored -> true, pos -> materials.get(pos.getX()), pos -> false);
        assertEquals(Set.of(Items.DIRT, Items.HOPPER, Items.OAK_STAIRS, Items.STONE), demand.protectedItems());
        assertEquals(List.of(Items.STONE), demand.supplies());
        assertFalse(demand.completeSupplyForecast());
        var wetStairs = stairs.setValue(BlockStateProperties.WATERLOGGED, true);
        var unresolved = window.localDemand(List.of(box), Items.DIRT, 0, true, ignored -> true,
                pos -> pos.getX() == 1 ? PrintPlanner.guideStock(wetStairs) : materials.get(pos.getX()), pos -> false);
        org.junit.jupiter.api.Assertions.assertNull(unresolved.protectedItems());
        assertEquals(List.of(Items.STONE), unresolved.supplies());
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

    @Test void aCompletedDeviceRetryDoesNotClaimItsReadmittedAdjustment() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos device = BlockPos.ZERO, tail = device.east();
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(device) ? null : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.requeue(device);
        queue.requeue(tail);
        scheduler.sortedPositions(List.of(new PrinterBox(device, tail)), null, null, null, 0);

        assertEquals(device, scheduler.readyOrdinaryTargets(10).iterator().next());
        scheduler.waitForMaterial(device, 10, true, new Item[]{Items.REPEATER});
        scheduler.wakeMaterials(items -> items[0] == Items.REPEATER);
        assertEquals(device, scheduler.readyOrdinaryTargets(11).iterator().next());
        scheduler.removeRetry(device);
        scheduler.onResult(device, new PrintPlacementResult(true, false,
                PrintPlacementResult.TaskEvent.SUCCESS, 8), false);
        assertFalse(scheduler.retainedTargets().contains(device));

        // The next scan admits a separate repeater adjustment at the same coordinate.
        queue.requeue(device);
        scheduler.sortedPositions(List.of(new PrinterBox(device, tail.east())), null, null, null, 0);

        var resumed = scheduler.readyOrdinaryTargets(12).iterator();
        assertEquals(device, resumed.next(), "The earlier retry no longer owns the adjustment");
        assertEquals(tail, resumed.next(), "The adjustment must not stall the remaining ordinary target");
        assertFalse(resumed.hasNext());
    }

    @Test void aNewDeviceAfterScopeChangeDoesNotEndPreparedDeliveryTickEarly() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos device = BlockPos.ZERO, prepared = device.east(), tail = device.east(2);
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.OAK_SLAB,
                pos -> pos.equals(device) ? null : pos.equals(prepared) ? Items.OAK_SLAB : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.requeue(tail);
        scheduler.sortedPositions(List.of(new PrinterBox(device, tail)), null, null, null, 0);
        assertTrue(scheduler.readyOrdinaryTargets(10).iterator().hasNext());

        scheduler.waitForMaterial(prepared, 10, true, new Item[]{Items.OAK_SLAB});
        scheduler.wakeMaterials(items -> items[0] == Items.OAK_SLAB);
        scheduler.sortedPositions(List.of(new PrinterBox(device, tail.east())), null, null, null, 0);
        queue.requeue(device);

        var ready = scheduler.readyOrdinaryTargets(11);
        var round = ready.iterator();
        assertEquals(prepared, round.next());
        scheduler.removeRetry(prepared);
        scheduler.onResult(prepared, new PrintPlacementResult(true, false,
                PrintPlacementResult.TaskEvent.SUCCESS, 8), false);

        assertEquals(ScanAvailability.READY, ready.availability());
        assertTrue(round.hasNext(), "A ready device and tail must stay available in the same tick");
        assertEquals(device, round.next());
        assertEquals(tail, round.next());
        assertFalse(round.hasNext());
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anOrderedRetryInterruptsHeldMaterialOnlyAfterANeighborUpdate(boolean neighborUpdate) {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var device = BlockPos.ZERO;
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(device) ? null : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        var boxes = List.of(new PrinterBox(device, new BlockPos(3, 0, 3)));
        var range = new InteractionRange(RadiusShapeType.SPHERE, 6, 5.5);
        for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) queue.requeue(new BlockPos(x, 0, z));
        scheduler.sortedPositions(boxes, null, null, null, 0);
        assertEquals(device, scheduler.readyOrdinaryTargets(10).iterator().next());
        scheduler.deferUntil(device, 14);

        var ordinary = new java.util.HashSet<BlockPos>();
        // The unconfirmed timer expires at 14. The 15 held stone targets finish at 25.
        int retryTick = neighborUpdate ? 13 : 26;
        ScanCandidateIterable previous = null;
        for (int tick = 11; tick <= (neighborUpdate ? 14 : retryTick); tick++) {
            var window = new MovingPrintWindow(1.5 + .1 * (tick - 11), 1.62, 1.5, .1, 0, 0, range);
            queue.updateMovement(window);
            scheduler.retainWithin(boxes, pos -> window.inRange(pos, 0));
            assertTrue(window.inRange(device, 0));
            if (neighborUpdate && tick == 13) scheduler.wake(device.above());
            var ready = scheduler.readyOrdinaryTargets(tick);
            if (tick == retryTick) assertFalse(previous.iterator().hasNext(), "An old iterator cannot consume the retry");
            if (!neighborUpdate && tick == 14) assertTrue(previous.isValid(), "A timer alone preserves the held batch");
            var dispatched = ready.iterator().next();
            previous = ready;
            if (tick == retryTick) assertEquals(device, dispatched);
            else assertTrue(!device.equals(dispatched) && ordinary.add(dispatched));
            scheduler.removeRetry(dispatched);
            scheduler.onResult(dispatched, new PrintPlacementResult(true, false,
                    PrintPlacementResult.TaskEvent.SUCCESS, 8), false);
        }
        assertEquals(neighborUpdate ? 3 : 15, ordinary.size());
    }

    @Test void aDeviceThatFailsItsRetryYieldsToTheRestOfTheCurrentOrdinaryRound() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var device = BlockPos.ZERO;
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(device) ? null : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.requeue(device);
        for (int x = 2; x <= 6; x++) queue.requeue(device.east(x));
        assertEquals(device, scheduler.readyOrdinaryTargets(10).iterator().next());
        scheduler.deferUntil(device, 11);

        var targets = scheduler.readyOrdinaryTargets(11).iterator();
        assertEquals(device, targets.next());
        scheduler.removeRetry(device);
        scheduler.deferUntil(device, 12L);
        assertEquals(device.east(2), targets.next());
        // A rebuilt snapshot would insert this new ordinary block before its remaining tail.
        queue.requeue(device.east());
        for (int tick = 12; tick <= 15; tick++) {
            assertEquals(device.east(tick - 9), scheduler.readyOrdinaryTargets(tick).iterator().next());
        }
        var nextRound = scheduler.readyOrdinaryTargets(16).iterator();
        assertEquals(device, nextRound.next());
        scheduler.removeRetry(device);
        assertEquals(device.east(), nextRound.next());
    }

    @Test void aMaterialBlockedDeviceOnlyInterruptsTheWarmTailWhenItsStockArrives() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var device = BlockPos.ZERO;
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                pos -> pos.equals(device) ? null : Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        for (int x = 0; x < 5; x++) queue.requeue(device.east(x));
        assertEquals(device, scheduler.readyOrdinaryTargets(10).iterator().next());
        scheduler.waitForMaterial(device, 10, false, new Item[]{Items.COMPARATOR});
        assertEquals(device.east(), scheduler.readyOrdinaryTargets(11).iterator().next());

        scheduler.wake(device.above());
        scheduler.wakeMaterialWaits(items -> items[0] == Items.DIRT);
        assertEquals(device.east(2), scheduler.readyOrdinaryTargets(30).iterator().next());
        scheduler.wakeMaterialWaits(items -> items[0] == Items.COMPARATOR);
        assertEquals(device, scheduler.readyOrdinaryTargets(31).iterator().next());
        scheduler.removeRetry(device);
        assertEquals(device.east(3), scheduler.readyOrdinaryTargets(32).iterator().next());
    }

    @Test void deliveringWarmWorkDoesNotRepeatThePendingRetryRankCheck() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var handReads = new java.util.concurrent.atomic.AtomicInteger();
        var waiting = new BlockPos(0, 0, 7);
        var queue = new SortedSchematicTargetQueue(engine, () -> {
            handReads.incrementAndGet();
            return Items.GLASS;
        }, pos -> pos.equals(waiting) ? null : pos.getX() % 2 == 0 ? Items.DIRT : Items.STONE,
                () -> false, () -> null, () -> java.util.Set.of(Items.STONE));
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        queue.updateMovement(physicalWindow(8.5, .5, 8.5, .1, 0, 64));
        for (int i = 0; i < 112; i++) queue.requeue(new BlockPos(i % 16, 0, i / 16));
        scheduler.waitForMaterial(waiting, 1, false, new Item[]{Items.COMPARATOR});

        var positions = ScanCandidateIterable.thenBuffered(scheduler.readyOrdinaryTargets(2), () -> {
            throw new AssertionError("Ready work must not open the cold tail");
        }).iterator();
        handReads.set(0);
        assertTrue(positions.hasNext());
        assertEquals(new BlockPos(1, 0, 0), positions.next());
        assertTrue(handReads.get() <= 4, "Delivering a ready target repeated the material ranking: " + handReads.get());
    }

    @Test void aYieldedWithdrawalReentersTheQueueWithoutAStockOrBlockUpdate() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.AIR, pos -> Items.STONE);
        var scheduler = new PrintTargetScheduler(queue, () -> {});
        scheduler.setSortedMode(true);
        var missing = BlockPos.ZERO;
        var other = missing.east();
        queue.requeue(missing);
        queue.requeue(other);

        var round = scheduler.readyOrdinaryTargets(10L).iterator();
        assertEquals(missing, round.next());
        scheduler.onResult(missing, PrintPlacementResult.withdrawalDeferred(), false);
        scheduler.deferUntil(missing, 11L);
        assertEquals(other, round.next());
        scheduler.onResult(other, new PrintPlacementResult(true, false, PrintPlacementResult.TaskEvent.SUCCESS, 8), false);

        assertFalse(scheduler.readyOrdinaryTargets(10L).iterator().hasNext());
        assertEquals(missing, scheduler.readyOrdinaryTargets(11L).iterator().next());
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

    @ParameterizedTest
    @ValueSource(strings = {"white_concrete_powder", "redstone_torch", "redstone_wall_torch"})
    void completedPlacementsDoNotInterruptAGroupOrRemainAsRetryFences(String blockName) {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        BlockPos glass = BlockPos.ZERO, completed = glass.east(), stone = completed.east();
        var goal = block(blockName).defaultBlockState();
        var current = new AtomicReference<>(goal);
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE, pos -> pos.equals(completed)
                ? PrintPlanner.batchMaterial(current.get(), goal, true) : pos.equals(glass) ? Items.GLASS : Items.STONE);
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
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(piston, goal, true));
        org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(Blocks.AIR.defaultBlockState(), goal, false));
        if (goal.is(Blocks.REDSTONE_WALL_TORCH)) {
            var turned = goal.cycle(BlockStateProperties.HORIZONTAL_FACING);
            org.junit.jupiter.api.Assertions.assertNull(PrintPlanner.batchMaterial(turned, goal, true));
        }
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

    @Test void replacingTheMaterialAtAQueuedPositionDoesNotReviveItsOldGroupEntry() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        for (boolean moving : List.of(false, true)) {
            var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
            var replaced = BlockPos.ZERO;
            var retained = replaced.east();
            var material = new AtomicReference<Item>(Items.STONE);
            var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE,
                    pos -> pos.equals(replaced) ? material.get() : Items.STONE);
            if (moving) queue.updateMovement(physicalWindow(.5, .5, .5, .1, 0, 6));
            queue.requeue(replaced);
            queue.requeue(retained);
            var oldRound = queue.iterator();
            assertTrue(oldRound.hasNext());

            queue.remove(replaced);
            material.set(Items.GLASS);
            queue.requeue(replaced);

            assertEquals(retained, oldRound.next());
            assertFalse(oldRound.hasNext());
            assertEquals(replaced, queue.iterator().next());
        }
    }

    @Test void restoringAnOlderDeliveryKeepsTheMaterialOfItsReplacement() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var engine = new ScanEngine(() -> null, () -> null, new ScanCache());
        var material = new AtomicReference<Item>(Items.STONE);
        var queue = new SortedSchematicTargetQueue(engine, () -> Items.STONE, pos -> material.get());
        var pos = BlockPos.ZERO;
        queue.requeue(pos);
        assertEquals(pos, queue.iterator().next());

        material.set(Items.GLASS);
        queue.requeue(pos);
        assertTrue(queue.finishDelivery(pos, true));

        assertEquals(Items.GLASS, queue.retryMaterial(pos));
        assertEquals(1, queue.pendingTargetCount());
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

    @Test
    void aRemovedCoordinateReinsertedBeforeDeliveryBelongsToTheNextSnapshot() {
        var queue = new SortedSchematicTargetQueue(new ScanEngine(() -> null, () -> null, new ScanCache()));
        var pos = BlockPos.ZERO;
        queue.requeue(pos);
        var iterator = queue.iterator();
        queue.remove(pos);
        queue.requeue(pos);

        assertFalse(iterator.hasNext());
        assertEquals(pos, queue.iterator().next());
    }
}
