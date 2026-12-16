package me.aleksilassila.litematica.printer.guide.guides;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class LeafRepairTrackerTest {
    private static final BlockPos POS = BlockPos.ZERO;
    private final LeafRepairTracker tracker = new LeafRepairTracker();

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        //#if MC >= 260100
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                //#if MC >= 260300
                //$$ .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup()).forEach(p -> p.apply());
                //#else
                .build(net.minecraft.data.registries.VanillaRegistries.createLookup()).forEach(p -> p.apply());
                //#endif
        //#endif
    }

    private BlockState goal() {
        return Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false);
    }

    private LeafRepairTracker.Ticket queue(long now) {
        var ticket = new AtomicReference<LeafRepairTracker.Ticket>();
        assertTrue(tracker.request(POS, goal(), now, false, t -> { ticket.set(t); return true; }));
        return ticket.get();
    }

    @Test void startingDoesNotConfirmRemovalAndRejectedBreakCanRetry() {
        var t = queue(0);
        tracker.started(t, 1);
        assertTrue(tracker.awaitsRemoval(POS, goal(), 2));
        tracker.serverUpdate(POS, goal().setValue(LeavesBlock.PERSISTENT, true), 3);
        assertFalse(tracker.awaitsRemoval(POS, goal(), 3));
        assertFalse(tracker.owns(t, 3));
        assertFalse(tracker.request(POS, goal(), 4, false, ignored -> true));
        assertEquals(2, queue(13).count);
    }

    @Test void onlyServerRemovalReleasesPendingPlacementAndMatchingLeafClearsHistory() {
        var t = queue(0);
        tracker.started(t, 1);
        assertTrue(tracker.awaitsRemoval(POS, goal(), 2));
        tracker.serverUpdate(POS, Blocks.AIR.defaultBlockState(), 3);
        assertEquals(LeafRepairTracker.Phase.CONFIRMED_REMOVAL, t.phase);
        assertFalse(tracker.awaitsRemoval(POS, goal(), 3));
        assertFalse(tracker.request(POS, goal(), 4, false, ignored -> true));
        tracker.serverUpdate(POS, goal().setValue(LeavesBlock.DISTANCE, 3), 5);
        assertEquals(0, tracker.size(), "Distance updates are not persistence failures");
        assertEquals(1, queue(6).count);
    }

    @Test void interruptedOrUnconfirmedOperationsExpireAndRetry() {
        var t = queue(0);
        tracker.tick(1, p -> false);
        assertFalse(tracker.owns(t, 1));
        var second = queue(11);
        tracker.started(second, 12);
        tracker.tick(112, p -> false);
        assertFalse(tracker.owns(second, 112));
        assertEquals(3, queue(122).count);
    }

    @Test void repeatedFailuresBackOffAndRejectedAdmissionDoesNotCount() {
        assertFalse(tracker.request(POS, goal(), 0, false, ignored -> false));
        assertEquals(0, tracker.size());
        for (int i = 0; i < 3; i++) {
            long tick = i * 12L;
            var t = queue(tick);
            assertEquals(i + 1, t.count);
            tracker.started(t, tick);
            tracker.serverUpdate(POS, goal().setValue(LeavesBlock.PERSISTENT, true), tick + 1);
        }
        assertFalse(tracker.request(POS, goal(), 100, false, ignored -> true));
        assertEquals(1, queue(225).count);
    }

    @Test void goalChangeAndResetInvalidateOldTickets() {
        var t = queue(0);
        assertTrue(tracker.request(POS, goal().setValue(LeavesBlock.DISTANCE, 3), 1, false, ignored -> true));
        assertFalse(tracker.owns(t, 1));
        tracker.clear();
        assertEquals(0, tracker.size());
        assertEquals(1, queue(2).count);
    }

    @Test void changingWorldOrSchematicDropsTicketsEvenAtTheSameTick() {
        var world = new Object();
        var other = new Object();
        var plan = new Object();
        tracker.switchScope(world, plan);
        var first = queue(1);
        tracker.started(first, 1);
        tracker.switchScope(world, plan);
        assertTrue(tracker.owns(first, 1));
        tracker.switchScope(other, plan);
        assertFalse(tracker.inLevel(world));
        assertFalse(tracker.owns(first, 1));
        var second = queue(1);
        tracker.started(first, 1);
        assertEquals(LeafRepairTracker.Phase.QUEUED, second.phase);
        tracker.switchScope(other, new Object());
        assertFalse(tracker.owns(second, 1));
        assertEquals(0, tracker.size());
    }

    @Test void capacityAndExpiryBoundRetainedState() {
        for (int i = 0; i <= LeafRepairTracker.CAPACITY; i++) {
            assertTrue(tracker.request(POS.offset(i, 0, 0), goal(), 0, false, ignored -> true));
        }
        assertEquals(LeafRepairTracker.CAPACITY, tracker.size());
        tracker.tick(LeafRepairTracker.ATTEMPT_TIMEOUT + LeafRepairTracker.RETENTION, p -> false);
        assertEquals(0, tracker.size());
    }

    @Test void distanceOnlyDifferencesDoNotCauseDestructiveRepair() {
        var desired = goal().setValue(LeavesBlock.DISTANCE, 2);
        assertFalse(LeavesGuide.persistenceMismatch(desired, desired.setValue(LeavesBlock.DISTANCE, 7)));
        assertTrue(LeavesGuide.persistenceMismatch(desired, desired.setValue(LeavesBlock.PERSISTENT, true)));
        assertTrue(LeavesGuide.naturalReady(desired, 2));
        assertTrue(LeavesGuide.naturalReady(desired.setValue(LeavesBlock.DISTANCE, 2), 1));
        assertTrue(LeavesGuide.naturalReady(desired.setValue(LeavesBlock.DISTANCE, 7), 6));
        assertFalse(LeavesGuide.naturalReady(desired.setValue(LeavesBlock.PERSISTENT, true), 1));
        assertFalse(LeavesGuide.naturalReady(desired, 7));
        assertFalse(LeavesGuide.naturalReady(desired.setValue(LeavesBlock.DISTANCE, 7), 7));
        assertEquals(3, LeavesGuide.neighborDistance(side -> side == net.minecraft.core.Direction.NORTH
                ? desired : Blocks.AIR.defaultBlockState()));
    }

    @Test void naturalAndPersistentItemsAreNotInterchangeable() {
        var natural = LeavesGuide.naturalStack(goal());
        assertTrue(LeavesGuide.matchesNaturalStack(natural, goal()));
        assertFalse(LeavesGuide.matchesPersistentStack(natural, goal()));
        var normal = new net.minecraft.world.item.ItemStack(Blocks.OAK_LEAVES.asItem());
        assertTrue(LeavesGuide.matchesPersistentStack(normal, goal()));
        assertFalse(LeavesGuide.matchesNaturalStack(normal, goal()));
    }
}
