package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

final class PrintConfirmationTracker {
    private static final int MAX_UNSCHEDULED_CONTINUATIONS = 64;
    private final Map<BlockPos, PendingBlockState> pendingStates = new LinkedHashMap<>();
    private final LinkedHashMap<BlockPos, PendingBlockState> unscheduledContinuations = new LinkedHashMap<>();
    private long lastIntermediateSendTick = Long.MIN_VALUE;
    private int acknowledgedSequence;

    void track(BlockPos pos, BlockState expectedState, long sentTick, int timeoutTicks) {
        this.track(pos, expectedState, sentTick, timeoutTicks, null);
    }

    void track(BlockPos pos, BlockState expectedState, long sentTick, int timeoutTicks, @Nullable Object owner) {
        this.track(pos, expectedState, sentTick, timeoutTicks, owner, false);
    }

    void track(BlockPos pos, BlockState expectedState, long sentTick, int timeoutTicks,
               @Nullable Object owner, boolean initialPlacement) {
        this.track(pos, expectedState, sentTick, timeoutTicks, owner, initialPlacement, 0);
    }

    void track(BlockPos pos, BlockState expectedState, long sentTick, int timeoutTicks,
               @Nullable Object owner, boolean initialPlacement, int sequence) {
        BlockState intermediate = initialPlacement ? initialDeviceState(expectedState) : null;
        if (intermediate != null) this.lastIntermediateSendTick = sentTick;
        this.unscheduledContinuations.remove(pos);
        this.pendingStates.put(
                pos.immutable(),
                new PendingBlockState(expectedState, sentTick + timeoutTicks, owner, null, intermediate, false, sequence)
        );
    }

    void trackDiodeStep(BlockPos pos, BlockState goal, BlockState before, long sentTick, int timeoutTicks) {
        this.trackDiodeStep(pos, goal, before, sentTick, timeoutTicks, 0);
    }

    void trackDiodeStep(BlockPos pos, BlockState goal, BlockState before, long sentTick, int timeoutTicks, int sequence) {
        var next = before.is(Blocks.COMPARATOR) ? before.cycle(ComparatorBlock.MODE)
                : before.cycle(BlockStateProperties.DELAY);
        if (!BlockMatchResult.matchesPlacement(goal, next)) this.lastIntermediateSendTick = sentTick;
        this.unscheduledContinuations.remove(pos);
        this.pendingStates.put(pos.immutable(), new PendingBlockState(goal, sentTick + timeoutTicks,
                null, before, next, false, sequence));
    }

    boolean sentIntermediateThisTick(long now) {
        return this.lastIntermediateSendTick == now;
    }

    private static @Nullable BlockState initialDeviceState(BlockState goal) {
        if (goal.is(Blocks.REPEATER) && goal.getValue(BlockStateProperties.DELAY) != 1) {
            return goal.setValue(BlockStateProperties.DELAY, 1);
        }
        if (goal.is(Blocks.COMPARATOR) && goal.getValue(ComparatorBlock.MODE) != ComparatorMode.COMPARE) {
            return goal.setValue(ComparatorBlock.MODE, ComparatorMode.COMPARE);
        }
        if (goal.is(Blocks.REDSTONE_WIRE)
                && BlockMatchResult.matchesPlacementConfirmation(Blocks.REDSTONE_WIRE.defaultBlockState(), goal)) {
            return goal.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
        }
        return null;
    }

    void discard(BlockPos pos, Object owner) {
        PendingBlockState pending = this.pendingStates.get(pos);
        if (pending == null) pending = this.unscheduledContinuations.get(pos);
        if (owner != null && pending != null && pending.owner() == owner) {
            this.pendingStates.remove(pos);
            this.unscheduledContinuations.remove(pos);
        }
    }

    boolean isPending(BlockPos pos) {
        var pending = this.pendingStates.get(pos);
        return pending != null && !pending.readyToConfigure();
    }

    @Nullable BlockState confirmedDeviceTarget(BlockPos pos, long tick) {
        var pending = this.pendingStates.get(pos);
        return pending != null && pending.readyToConfigure() && tick <= pending.expireTick() ? pending.expectedState() : null;
    }

    boolean matchesConfirmedDeviceState(BlockPos pos, BlockState actual, long tick) {
        var pending = this.pendingStates.get(pos);
        return pending != null && pending.readyToConfigure() && tick <= pending.expireTick() && pending.matchesDeviceStep(actual);
    }

    boolean matchesUnscheduledContinuation(BlockPos pos, BlockState actual) {
        var continuation = this.unscheduledContinuations.get(pos);
        return continuation != null && continuation.matchesDeviceStep(actual);
    }

    @Nullable BlockPos findUnscheduledContinuation(BiPredicate<BlockPos, BlockState> eligible) {
        for (var entry : this.unscheduledContinuations.entrySet()) {
            if (eligible.test(entry.getKey(), entry.getValue().expectedState())) return entry.getKey();
        }
        return null;
    }

    void consumeContinuationPriority(BlockPos pos) {
        this.unscheduledContinuations.remove(pos);
    }

    Resolution resolve(BlockPos pos, BlockState authoritativeState) {
        PendingBlockState pending = this.pendingStates.get(pos);
        // Position updates can still describe the state before a sequenced click reaches the server.
        if (pending != null && pending.sequence() > this.acknowledgedSequence) return Resolution.NOT_TRACKED;
        return this.resolve(pos, authoritativeState, pending);
    }

    Resolution reconcile(BlockPos pos, int sequence, BlockState authoritativeState) {
        PendingBlockState pending = this.pendingStates.get(pos);
        if (sequence <= 0 || pending == null || pending.sequence() != sequence) return Resolution.NOT_TRACKED;
        return this.resolve(pos, authoritativeState, pending);
    }

    void acknowledge(int sequence) {
        this.acknowledgedSequence = Math.max(this.acknowledgedSequence, sequence);
    }

    private Resolution resolve(BlockPos pos, BlockState authoritativeState, @Nullable PendingBlockState pending) {
        if (pending == null || pending.readyToConfigure()) {
            var confirmed = pending == null ? this.unscheduledContinuations.get(pos) : pending;
            if (confirmed != null && !confirmed.matchesDeviceStep(authoritativeState)) {
                this.pendingStates.remove(pos);
                this.unscheduledContinuations.remove(pos);
            }
            return Resolution.NOT_TRACKED;
        }
        boolean matched = BlockMatchResult.matchesPlacementConfirmation(pending.expectedState(), authoritativeState);
        if (pending.matchesDeviceStep(authoritativeState) && !matched) {
            var confirmed = new PendingBlockState(pending.expectedState(), pending.expireTick(),
                    pending.owner(), null, pending.deviceStep(), true, 0);
            var key = pos.immutable();
            this.pendingStates.put(key, confirmed);
            // Preserve scheduling priority through a trip out of reach. Older positions can still be scanned normally.
            this.unscheduledContinuations.put(key, confirmed);
            if (this.unscheduledContinuations.size() > MAX_UNSCHEDULED_CONTINUATIONS) {
                this.unscheduledContinuations.pollFirstEntry();
            }
            return Resolution.MISMATCHED;
        }
        // An update with the previous delay or mode may report a signal change before our click arrives.
        if (pending.sequence() == 0 && pending.beforeDeviceStep() != null
                && BlockMatchResult.matchesPlacement(pending.beforeDeviceStep(), authoritativeState)) {
            return Resolution.NOT_TRACKED;
        }
        this.pendingStates.remove(pos);
        if ((matched ? PrinterDebug.PLACE_CONFIRMED : PrinterDebug.PLACE_MISMATCH).sample()) {
            PrinterDebug.log("placement confirmation matched={} pos={} sequence={} expected={} actual={}",
                    matched, pos, pending.sequence(), pending.expectedState(), authoritativeState);
        }
        return matched ? Resolution.MATCHED : Resolution.MISMATCHED;
    }

    List<BlockPos> expire(long currentTick, int maxChecks) {
        List<BlockPos> expired = new ArrayList<>();
        int checks = Math.min(maxChecks, this.pendingStates.size());
        for (int checked = 0; checked < checks; checked++) {
            Iterator<Map.Entry<BlockPos, PendingBlockState>> iterator =
                    this.pendingStates.entrySet().iterator();
            Map.Entry<BlockPos, PendingBlockState> entry = iterator.next();
            iterator.remove();
            var pending = entry.getValue();
            if (currentTick > pending.expireTick() && pending.sequence() <= this.acknowledgedSequence) {
                if (!pending.readyToConfigure()) expired.add(entry.getKey());
            } else {
                this.pendingStates.put(entry.getKey(), pending);
            }
        }
        return expired;
    }

    void clear() {
        this.pendingStates.clear();
        this.unscheduledContinuations.clear();
        this.lastIntermediateSendTick = Long.MIN_VALUE;
        this.acknowledgedSequence = 0;
    }

    enum Resolution {
        NOT_TRACKED,
        MATCHED,
        MISMATCHED
    }

    private record PendingBlockState(BlockState expectedState, long expireTick, @Nullable Object owner,
                                     @Nullable BlockState beforeDeviceStep, @Nullable BlockState deviceStep,
                                     boolean readyToConfigure, int sequence) {
        boolean matchesDeviceStep(BlockState actual) {
            return this.deviceStep != null && BlockMatchResult.matchesPlacementConfirmation(this.deviceStep, actual);
        }
    }
}
