package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrintConfirmationTrackerTest {
    private static final BlockPos POS = new BlockPos(1, 2, 3);

    private final PrintConfirmationTracker tracker = new PrintConfirmationTracker();

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void aRejectionOnlyReleasesTheExactPendingAction() {
        record Owner(long token) {}
        var first = new Owner(1);
        var second = new Owner(1);
        var ice = Blocks.ICE.defaultBlockState();
        this.tracker.track(POS, ice, 2L, 10, first);
        this.tracker.track(POS, ice, 2L, 10, second);
        this.tracker.discard(POS, first);
        assertTrue(this.tracker.isPending(POS));
        this.tracker.discard(POS, second);
        assertFalse(this.tracker.isPending(POS));
        assertEquals(PrintConfirmationTracker.Resolution.NOT_TRACKED, this.tracker.resolve(POS, ice));

        this.tracker.track(POS, ice, 4L, 10);
        this.tracker.discard(POS, second);
        this.tracker.discard(POS, null);
        assertTrue(this.tracker.isPending(POS));

        var placed = Blocks.REPEATER.defaultBlockState();
        var goal = placed.setValue(BlockStateProperties.DELAY, 2);
        this.tracker.track(POS, goal, 10L, 10, first, true);
        this.tracker.resolve(POS, placed);
        this.tracker.expire(21L, 8);
        this.tracker.discard(POS, second);
        assertTrue(this.tracker.matchesUnscheduledContinuation(POS, placed));
        this.tracker.discard(POS, first);
        assertFalse(this.tracker.matchesUnscheduledContinuation(POS, placed));
    }

    @Test
    void localObservationCannotResolvePendingPlacement() {
        this.tracker.track(POS, Blocks.STONE.defaultBlockState(), 10L, 80);

        assertTrue(this.tracker.expire(20L, 8).isEmpty());
        assertTrue(this.tracker.isPending(POS));
    }

    @Test
    void authoritativeMismatchResolvesAsMismatch() {
        this.tracker.track(POS, Blocks.STONE.defaultBlockState(), 10L, 80);

        assertEquals(
                PrintConfirmationTracker.Resolution.MISMATCHED,
                this.tracker.resolve(POS, Blocks.DIRT.defaultBlockState())
        );
        assertFalse(this.tracker.isPending(POS));
    }

    @Test
    void wallTorchResponseAcceptsAPowerChangeButRejectsTheWrongFacing() {
        var goal = Blocks.REDSTONE_WALL_TORCH.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        var unlit = goal.setValue(BlockStateProperties.LIT, false);
        this.tracker.track(POS, goal, 10L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MATCHED, this.tracker.resolve(POS, unlit));
        this.tracker.track(POS, goal, 20L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                this.tracker.resolve(POS, unlit.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH)));
    }

    @Test
    void repeaterResponseMatchesTheRequestedDelayInAPoweredAndLockedCircuit() {
        var goal = Blocks.REPEATER.defaultBlockState().setValue(BlockStateProperties.DELAY, 3);
        var poweredAndLocked = goal.setValue(BlockStateProperties.POWERED, true)
                .setValue(BlockStateProperties.LOCKED, true);
        this.tracker.track(POS, goal, 10L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MATCHED, this.tracker.resolve(POS, poweredAndLocked));
        this.tracker.track(POS, goal, 20L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                this.tracker.resolve(POS, poweredAndLocked.setValue(BlockStateProperties.DELAY, 2)));
    }

    @Test
    void aRepeaterStepNeedsTheExactNextDelayAndFacingWithinItsOwnDeadline() {
        var goal = Blocks.REPEATER.defaultBlockState().setValue(BlockStateProperties.DELAY, 3);
        var before = goal.setValue(BlockStateProperties.DELAY, 4);
        var next = goal.setValue(BlockStateProperties.DELAY, 1);
        tracker.trackDiodeStep(POS, goal, before, 10L, 10);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                tracker.resolve(POS, next.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST)));
        assertFalse(tracker.matchesConfirmedDeviceState(POS, next, 11L));

        tracker.trackDiodeStep(POS, goal, before, 12L, 10);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                tracker.resolve(POS, next.setValue(BlockStateProperties.DELAY, 2)));
        assertFalse(tracker.matchesConfirmedDeviceState(POS, next, 13L));

        tracker.trackDiodeStep(POS, goal, before, 14L, 10);
        assertTrue(tracker.isPending(POS));
        tracker.resolve(POS, next);
        assertTrue(tracker.matchesConfirmedDeviceState(POS, next, 15L));
        assertFalse(tracker.matchesConfirmedDeviceState(POS, next, 25L), "Expired authorization cannot skip the cooldown");
    }

    @Test
    void aSequencedPlacementCannotAdvanceFromAnUnacknowledgedPrediction() {
        var placed = Blocks.REPEATER.defaultBlockState();
        var goal = placed.setValue(BlockStateProperties.DELAY, 4);
        tracker.track(POS, goal, 10L, 10, null, true, 42);
        tracker.acknowledge(41);

        assertEquals(PrintConfirmationTracker.Resolution.NOT_TRACKED, tracker.resolve(POS, placed));
        assertEquals(PrintConfirmationTracker.Resolution.NOT_TRACKED, tracker.reconcile(POS, 41, placed));
        assertTrue(tracker.expire(25L, 8).isEmpty());
        assertTrue(tracker.isPending(POS));
        assertNull(tracker.findUnscheduledContinuation((pos, state) -> true));

        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED, tracker.reconcile(POS, 42, Blocks.AIR.defaultBlockState()));
        assertFalse(tracker.isPending(POS));
        assertNull(tracker.findUnscheduledContinuation((pos, state) -> true));
    }

    @Test
    void aLateSequencedStepSchedulesAnExactContinuationWithoutExtendingTheCooldownExemption() {
        var before = Blocks.REPEATER.defaultBlockState();
        var next = before.setValue(BlockStateProperties.DELAY, 2);
        var goal = before.setValue(BlockStateProperties.DELAY, 4);
        tracker.trackDiodeStep(POS, goal, before, 10L, 10, 42);

        assertEquals(PrintConfirmationTracker.Resolution.NOT_TRACKED, tracker.resolve(POS, before));
        assertTrue(tracker.expire(25L, 8).isEmpty());
        assertTrue(tracker.isPending(POS));
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED, tracker.reconcile(POS, 42, next));
        assertFalse(tracker.isPending(POS));
        assertNull(tracker.confirmedDeviceTarget(POS, 25L));
        assertEquals(POS, tracker.findUnscheduledContinuation((pos, state) -> state == goal));
    }

    @Test
    void aCumulativeAcknowledgementReleasesTheFallbackWhenThereWasNoLocalPrediction() {
        var goal = Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT);
        tracker.track(POS, goal, 10L, 10, null, true, 42);
        assertTrue(tracker.expire(25L, 8).isEmpty());
        tracker.acknowledge(43);
        assertEquals(List.of(POS), tracker.expire(25L, 8));
        assertFalse(tracker.isPending(POS));
    }

    @Test
    void continuationPriorityIsConsumedOnceAndRequiresAnotherExactReceipt() {
        var placed = Blocks.REPEATER.defaultBlockState();
        var goal = placed.setValue(BlockStateProperties.DELAY, 4);
        tracker.track(POS, goal, 10L, 10, null, true);

        assertNull(tracker.findUnscheduledContinuation((pos, expected) -> true));
        tracker.resolve(POS, placed);
        assertNull(tracker.findUnscheduledContinuation((pos, expected) -> false));
        assertEquals(POS, tracker.findUnscheduledContinuation((pos, expected) -> expected == goal));
        tracker.consumeContinuationPriority(POS);
        tracker.resolve(POS, placed);
        assertNull(tracker.findUnscheduledContinuation((pos, expected) -> true));
        assertTrue(tracker.matchesConfirmedDeviceState(POS, placed, 11L), "A normal retry retains its exact state check");

        tracker.trackDiodeStep(POS, goal, placed, 12L, 10);
        var next = placed.setValue(BlockStateProperties.DELAY, 2);
        tracker.resolve(POS, next);
        assertEquals(POS, tracker.findUnscheduledContinuation((pos, expected) -> true));
        tracker.expire(23L, 8);
        assertNull(tracker.confirmedDeviceTarget(POS, 23L), "Retry priority cannot extend the confirmation exemption");
        assertEquals(POS, tracker.findUnscheduledContinuation((pos, expected) -> expected == goal));
        assertTrue(tracker.matchesUnscheduledContinuation(POS, next));
        assertFalse(tracker.matchesUnscheduledContinuation(POS, goal));
        tracker.resolve(POS, goal);
        assertNull(tracker.findUnscheduledContinuation((pos, expected) -> true));
    }

    @Test
    void oldContinuationPrioritiesAreBoundedAndClearedOnReset() {
        var placed = Blocks.REPEATER.defaultBlockState();
        var goal = placed.setValue(BlockStateProperties.DELAY, 2);
        for (int x = 0; x < 80; x++) {
            var pos = new BlockPos(x, 0, 0);
            tracker.track(pos, goal, 10L, 10, null, true);
            tracker.resolve(pos, placed);
        }
        assertTrue(tracker.expire(21L, 80).isEmpty(), "Only unconfirmed operations time out");
        assertFalse(tracker.matchesUnscheduledContinuation(BlockPos.ZERO, placed));
        var newest = new BlockPos(79, 0, 0);
        assertEquals(newest, tracker.findUnscheduledContinuation((pos, state) -> pos.equals(newest)));
        tracker.clear();
        assertNull(tracker.findUnscheduledContinuation((pos, state) -> true));
    }

    @Test
    void comparatorResponseMatchesTheRequestedModeInAPoweredCircuit() {
        var goal = Blocks.COMPARATOR.defaultBlockState().setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT);
        var powered = goal.setValue(BlockStateProperties.POWERED, true);
        this.tracker.track(POS, goal, 10L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MATCHED, this.tracker.resolve(POS, powered));
        this.tracker.track(POS, goal, 20L, 80);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                this.tracker.resolve(POS, powered.setValue(ComparatorBlock.MODE, ComparatorMode.COMPARE)));
    }

    @Test
    void confirmedWireCrossAllowsDotAdjustmentEvenWhenPowerChanges() {
        var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
        var cross = dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
        tracker.track(POS, dot, 10L, 10, null, true);

        assertFalse(tracker.matchesConfirmedDeviceState(POS, cross, 11L));
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED,
                tracker.resolve(POS, cross.setValue(BlockStateProperties.POWER, 7)));
        assertEquals(dot, tracker.confirmedDeviceTarget(POS, 11L));
        assertTrue(tracker.matchesConfirmedDeviceState(POS, cross.setValue(BlockStateProperties.POWER, 3), 11L));
        assertFalse(tracker.matchesConfirmedDeviceState(POS, dot, 11L));

        tracker.track(POS, dot, 12L, 10);
        assertEquals(PrintConfirmationTracker.Resolution.MATCHED,
                tracker.resolve(POS, dot.setValue(BlockStateProperties.POWER, 11)));
        assertEquals(PrintConfirmationTracker.Resolution.NOT_TRACKED, tracker.resolve(POS, dot));
    }

    @Test
    void onlyANewConfirmedCrossAllowsDotAdjustment() {
        var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
        var cross = dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
        var notACross = cross.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.UP);
        tracker.track(POS, dot, 10L, 10, null, true);
        tracker.resolve(POS, notACross);
        assertFalse(tracker.matchesConfirmedDeviceState(POS, cross, 11L));

        tracker.track(POS, dot, 12L, 10);
        tracker.resolve(POS, cross);
        assertFalse(tracker.matchesConfirmedDeviceState(POS, cross, 13L));
    }

    @Test
    void wirePowerIsIgnoredOnlyForPrintConfirmationAndConnectionsMustStillMatch() {
        var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
        var poweredDot = dot.setValue(BlockStateProperties.POWER, 7);
        var connected = poweredDot.setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE);
        assertFalse(BlockMatchResult.matchesPlacement(dot, poweredDot));

        tracker.track(POS, dot, 10L, 10);
        assertEquals(PrintConfirmationTracker.Resolution.MATCHED, tracker.resolve(POS, poweredDot));
        tracker.track(POS, dot, 12L, 10);
        assertEquals(PrintConfirmationTracker.Resolution.MISMATCHED, tracker.resolve(POS, connected));
    }

    @Test
    void timeoutIsReportedOnceAfterDeadline() {
        this.tracker.track(POS, Blocks.STONE.defaultBlockState(), 10L, 80);

        assertTrue(this.tracker.expire(90L, 8).isEmpty());
        assertEquals(List.of(POS), this.tracker.expire(91L, 8));
        assertTrue(this.tracker.expire(92L, 8).isEmpty());
    }

    @Test
    void duplicateAuthoritativeDeliveryDoesNotResolveTwice() {
        this.tracker.track(POS, Blocks.STONE.defaultBlockState(), 10L, 80);

        assertEquals(
                PrintConfirmationTracker.Resolution.MATCHED,
                this.tracker.resolve(POS, Blocks.STONE.defaultBlockState())
        );
        assertEquals(
                PrintConfirmationTracker.Resolution.NOT_TRACKED,
                this.tracker.resolve(POS, Blocks.STONE.defaultBlockState())
        );
    }
}
