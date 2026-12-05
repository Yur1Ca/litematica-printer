package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

public final class HudStatsManager implements RuntimeComponent {
    private static final long RATE_WINDOW_NANOS = 1_000_000_000L;
    private static final int DEFAULT_CONFIRM_TIMEOUT_TICKS = 10;
    private static final int FALLBACK_CONFIRM_CHECKS_PER_MODE = 8;

    private final Minecraft client;
    private final LongSupplier tickClock;
    private final EnumMap<Mode, ModeStats> stats = new EnumMap<>(Mode.class);
    private final PrintConfirmationTracker printConfirmationTracker = new PrintConfirmationTracker();
    private final Map<BlockPos, Long> pendingMineTargets = new LinkedHashMap<>();
    private final Map<BlockPos, PendingStateChange> pendingFillTargets = new LinkedHashMap<>();
    private final Map<BlockPos, PendingStateChange> pendingFluidTargets = new LinkedHashMap<>();
    private final Map<BlockPos, PendingStateChange> pendingCoverTargets = new LinkedHashMap<>();
    private long lastFallbackFlushTick = Long.MIN_VALUE;

    public HudStatsManager(
            Minecraft client,
            LongSupplier tickClock
    ) {
        this.client = client;
        this.tickClock = tickClock;
        for (Mode mode : Mode.values()) {
            this.stats.put(mode, new ModeStats());
        }
    }

    public static HudStatsManager getRuntime() {
        return RuntimeAccess.get().hudStats();
    }

    public void resetAll() {
        this.printConfirmationTracker.clear();
        this.pendingMineTargets.clear();
        this.pendingFillTargets.clear();
        this.pendingFluidTargets.clear();
        this.pendingCoverTargets.clear();
        for (Mode mode : Mode.values()) {
            this.resetMode(mode);
        }
    }

    @Override public void onEpochChanged(RuntimeEvent.EpochChanged event) { this.resetAll(); }

    public void resetMode(Mode mode) {
        switch (mode) {
            case PRINT -> this.printConfirmationTracker.clear();
            case MINE -> this.pendingMineTargets.clear();
            case FILL -> this.pendingFillTargets.clear();
            case FLUID -> this.pendingFluidTargets.clear();
            case COVER -> this.pendingCoverTargets.clear();
            default -> {
            }
        }
        this.stats.get(mode).reset();
    }

    public void recordRateUnit(Mode mode, int count) {
        if (count <= 0) {
            return;
        }
        this.stats.get(mode).recordRateUnit(count);
    }

    public void recordFailure(Mode mode, String reason) {
        ModeStats stats = this.stats.get(mode);
        stats.recordFailure(reason);
        if (PrinterDebug.ENABLED && stats.failureLog.sample()) PrinterDebug.log("feature={} failed reason={}", mode, reason);
    }

    public void recordDeferred(Mode mode, String reason) {
        ModeStats stats = this.stats.get(mode);
        stats.recordDeferred(reason);
        if (PrinterDebug.ENABLED && stats.waitLog.sample()) PrinterDebug.log("feature={} deferred reason={}", mode, reason);
    }

    public void recordStatus(Mode mode, String reason) {
        ModeStats stats = this.stats.get(mode);
        stats.recordStatus(reason);
        if (PrinterDebug.ENABLED && !HudStatus.RUNNING.equals(reason) && !HudStatus.IDLE.equals(reason) && stats.waitLog.sample()) {
            PrinterDebug.log("feature={} status={}", mode, reason);
        }
    }

    public void trackExpectedBlockState(Mode mode, BlockPos pos, BlockState expectedState) {
        this.trackExpectedBlockState(mode, pos, expectedState, null);
    }

    public void trackExpectedBlockState(Mode mode, BlockPos pos, BlockState expectedState, @Nullable Object owner) {
        this.trackExpectedBlockState(mode, pos, expectedState, owner, false);
    }

    public void trackExpectedBlockState(Mode mode, BlockPos pos, BlockState expectedState,
                                        @Nullable Object owner, boolean initialPlacement) {
        this.trackExpectedBlockState(mode, pos, expectedState, owner, initialPlacement, 0);
    }

    public void trackExpectedBlockState(Mode mode, BlockPos pos, BlockState expectedState,
                                        @Nullable Object owner, boolean initialPlacement, int sequence) {
        if (mode != Mode.PRINT || pos == null || expectedState == null) {
            return;
        }
        long now = this.tickClock.getAsLong();
        this.printConfirmationTracker.track(pos, expectedState, now, DEFAULT_CONFIRM_TIMEOUT_TICKS, owner, initialPlacement, sequence);
    }

    public @Nullable BlockState confirmedDeviceTarget(BlockPos pos) {
        return this.printConfirmationTracker.confirmedDeviceTarget(pos, this.tickClock.getAsLong());
    }

    public @Nullable BlockPos findUnscheduledContinuation(BiPredicate<BlockPos, BlockState> eligible) {
        return this.printConfirmationTracker.findUnscheduledContinuation(eligible);
    }

    public boolean matchesUnscheduledContinuation(BlockPos pos, BlockState actual) {
        return this.printConfirmationTracker.matchesUnscheduledContinuation(pos, actual);
    }

    public void consumeContinuationPriority(BlockPos pos) {
        this.printConfirmationTracker.consumeContinuationPriority(pos);
    }

    public void trackDiodeStep(BlockPos pos, BlockState goal, BlockState before, int sequence) {
        this.printConfirmationTracker.trackDiodeStep(pos, goal, before, this.tickClock.getAsLong(), DEFAULT_CONFIRM_TIMEOUT_TICKS, sequence);
    }

    public void acknowledgeBlockAction(int sequence) {
        this.printConfirmationTracker.acknowledge(sequence);
    }

    public void reconcilePrintPrediction(BlockPos pos, int sequence, BlockState authoritativeState) {
        if (this.printConfirmationTracker.reconcile(pos, sequence, authoritativeState) == PrintConfirmationTracker.Resolution.MATCHED) {
            this.stats.get(Mode.PRINT).recordConfirmedUnit(this.tickClock.getAsLong(), 1);
        }
    }

    public boolean sentIntermediatePrintStepThisTick() {
        return this.printConfirmationTracker.sentIntermediateThisTick(this.tickClock.getAsLong());
    }

    public boolean matchesConfirmedDeviceState(BlockPos pos, BlockState actual) {
        return this.printConfirmationTracker.matchesConfirmedDeviceState(pos, actual, this.tickClock.getAsLong());
    }

    /** A late rejection must not discard another placement at the same coordinate. */
    public void discardPrintPlacement(BlockPos pos, Object owner) {
        this.printConfirmationTracker.discard(pos, owner);
    }

    public boolean isPrintPlacementPending(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        return this.printConfirmationTracker.isPending(pos);
    }

    public void trackExpectedMineClear(Mode mode, BlockPos pos) {
        if (mode != Mode.MINE || pos == null) {
            return;
        }
        long now = this.tickClock.getAsLong();
        this.pendingMineTargets.put(pos.immutable(), now + DEFAULT_CONFIRM_TIMEOUT_TICKS);
        me.aleksilassila.litematica.printer.render.OperationHighlights.emit(pos,
                me.aleksilassila.litematica.printer.enums.HighlightType.BREAK);
    }

    public void trackExpectedBlockChange(Mode mode, BlockPos pos, BlockState originalState) {
        if (pos == null || originalState == null) {
            return;
        }
        me.aleksilassila.litematica.printer.render.OperationHighlights.emit(pos,
                mode == Mode.FLUID ? me.aleksilassila.litematica.printer.enums.HighlightType.ADJUST
                        : me.aleksilassila.litematica.printer.enums.HighlightType.PLACE);
        long now = this.tickClock.getAsLong();
        PendingStateChange pending = new PendingStateChange(
                originalState,
                now + DEFAULT_CONFIRM_TIMEOUT_TICKS
        );
        if (mode == Mode.FILL) {
            this.pendingFillTargets.put(pos.immutable(), pending);
        } else if (mode == Mode.FLUID) {
            this.pendingFluidTargets.put(pos.immutable(), pending);
        } else if (mode == Mode.COVER) {
            this.pendingCoverTargets.put(pos.immutable(), pending);
        }
    }

    public void tick() {
        long now = this.tickClock.getAsLong();
        if (this.lastFallbackFlushTick == now) {
            return;
        }
        this.lastFallbackFlushTick = now;
        this.flushConfirmedActions(now, FALLBACK_CONFIRM_CHECKS_PER_MODE);
    }

    public void confirmBlockUpdate(BlockPos pos, BlockState authoritativeState) {
        if (pos == null || authoritativeState == null) {
            return;
        }
        long now = this.tickClock.getAsLong();

        PrintConfirmationTracker.Resolution printResolution =
                this.printConfirmationTracker.resolve(pos, authoritativeState);
        if (printResolution == PrintConfirmationTracker.Resolution.MATCHED) {
            this.stats.get(Mode.PRINT).recordConfirmedUnit(now, 1);
        }

        if (authoritativeState.isAir() && this.pendingMineTargets.remove(pos) != null) {
            this.stats.get(Mode.MINE).recordConfirmedUnit(now, 1);
        }

        this.confirmStateChange(now, Mode.FILL, pos, authoritativeState, this.pendingFillTargets);
        this.confirmStateChange(now, Mode.FLUID, pos, authoritativeState, this.pendingFluidTargets);
        this.confirmStateChange(now, Mode.COVER, pos, authoritativeState, this.pendingCoverTargets);
    }

    public Snapshot snapshot(Mode mode) {
        long now = this.tickClock.getAsLong();
        return this.stats.get(mode).snapshot(now);
    }

    private void confirmStateChange(
            long now,
            Mode mode,
            BlockPos pos,
            BlockState currentState,
            Map<BlockPos, PendingStateChange> pendingTargets
    ) {
        PendingStateChange pending = pendingTargets.get(pos);
        if (pending != null && !currentState.equals(pending.originalState())) {
            pendingTargets.remove(pos);
            this.stats.get(mode).recordConfirmedUnit(now, 1);
        }
    }

    private void flushConfirmedActions(long now, int maxChecksPerMode) {
        if (this.client.level == null) {
            return;
        }
        flushExpiredPrintPlacements(now, maxChecksPerMode);
        flushConfirmedMineClears(this.client, now, maxChecksPerMode);
        flushConfirmedBlockChanges(this.client, now, Mode.FILL, this.pendingFillTargets, maxChecksPerMode);
        flushConfirmedBlockChanges(this.client, now, Mode.FLUID, this.pendingFluidTargets, maxChecksPerMode);
        flushConfirmedBlockChanges(this.client, now, Mode.COVER, this.pendingCoverTargets, maxChecksPerMode);
    }

    private void flushExpiredPrintPlacements(long now, int maxChecks) {
        List<BlockPos> expired = this.printConfirmationTracker.expire(now, maxChecks);
        for (BlockPos pos : expired) {
            if (PrinterDebug.PLACE_TIMEOUT.sample()) PrinterDebug.log("placement confirmation expired pos={} tick={}", pos, now);
            RuntimeAccess.get().scanEngine().invalidate(pos);
        }
    }

    private void flushConfirmedMineClears(Minecraft client, long now, int maxChecks) {
        int checks = Math.min(maxChecks, this.pendingMineTargets.size());
        for (int checked = 0; checked < checks; checked++) {
            Iterator<Map.Entry<BlockPos, Long>> iterator = this.pendingMineTargets.entrySet().iterator();
            Map.Entry<BlockPos, Long> entry = iterator.next();
            BlockPos pos = entry.getKey();
            long expireTick = entry.getValue();
            iterator.remove();
            if (now > expireTick) {
                continue;
            }
            if (client.level.getBlockState(pos).isAir()) {
                this.stats.get(Mode.MINE).recordConfirmedUnit(now, 1);
            } else {
                this.pendingMineTargets.put(pos, expireTick);
            }
        }
    }

    private void flushConfirmedBlockChanges(
            Minecraft client,
            long now,
            Mode mode,
            Map<BlockPos, PendingStateChange> pendingTargets,
            int maxChecks
    ) {
        int checks = Math.min(maxChecks, pendingTargets.size());
        for (int checked = 0; checked < checks; checked++) {
            Iterator<Map.Entry<BlockPos, PendingStateChange>> iterator = pendingTargets.entrySet().iterator();
            Map.Entry<BlockPos, PendingStateChange> entry = iterator.next();
            BlockPos pos = entry.getKey();
            PendingStateChange pending = entry.getValue();
            iterator.remove();
            if (now > pending.expireTick()) {
                continue;
            }
            if (!client.level.getBlockState(pos).equals(pending.originalState())) {
                this.stats.get(mode).recordConfirmedUnit(now, 1);
            } else {
                pendingTargets.put(pos, pending);
            }
        }
    }

    public enum Mode {
        TOTAL,
        PRINT,
        MINE,
        FILL,
        FLUID,
        COVER,
        BEDROCK
    }

    public record Snapshot(
            long finished,
            long total,
            double progress,
            double ratePerSecond,
            double completedRatePerSecond,
            double failuresPerSecond,
            double deferredPerSecond,
            long lifetimeUnits,
            long lifetimeFailures,
            long lifetimeDeferred,
            String lastReason
    ) {
    }

    private static final class ModeStats {
        private final PrinterDebug.Window waitLog = PrinterDebug.ENABLED ? new PrinterDebug.Window() : null;
        private final PrinterDebug.Window failureLog = PrinterDebug.ENABLED ? new PrinterDebug.Window() : null;
        private final RollingCounter rateCounter = new RollingCounter();
        private final RollingCounter completedCounter = new RollingCounter();
        private final RollingCounter failureCounter = new RollingCounter();
        private final RollingCounter deferredCounter = new RollingCounter();

        private long finished;
        private long total;
        private double progress;
        private long lifetimeUnits;
        private long lifetimeFailures;
        private long lifetimeDeferred;
        private String lastReason = HudStatus.IDLE;

        private void reset() {
            this.finished = 0;
            this.total = 0;
            this.progress = 0.0D;
            this.lifetimeUnits = 0;
            this.lifetimeFailures = 0;
            this.lifetimeDeferred = 0;
            this.lastReason = HudStatus.IDLE;
            this.rateCounter.reset();
            this.completedCounter.reset();
            this.failureCounter.reset();
            this.deferredCounter.reset();
        }

        private void recordRateUnit(int count) {
            this.total += count;
            this.rateCounter.add(count);
            this.lifetimeUnits += count;
            this.updateProgress();
            this.lastReason = HudStatus.RUNNING;
        }

        private void recordConfirmedUnit(long tick, int count) {
            this.finished += count;
            this.completedCounter.add(count);
            this.updateProgress();
            this.lastReason = HudStatus.RUNNING;
        }

        private void recordFailure(String reason) {
            this.failureCounter.add(1);
            this.lifetimeFailures++;
            this.lastReason = normalizeReason(reason);
        }

        private void recordDeferred(String reason) {
            this.deferredCounter.add(1);
            this.lifetimeDeferred++;
            this.lastReason = normalizeReason(reason);
        }

        private void recordStatus(String reason) {
            this.lastReason = normalizeReason(reason);
        }

        private Snapshot snapshot(long now) {
            return new Snapshot(
                    this.finished,
                    this.total,
                    this.progress,
                    this.rateCounter.sumRecent(),
                    this.completedCounter.sumRecent(),
                    this.failureCounter.sumRecent(),
                    this.deferredCounter.sumRecent(),
                    this.lifetimeUnits,
                    this.lifetimeFailures,
                    this.lifetimeDeferred,
                    this.lastReason
            );
        }

        private void updateProgress() {
            this.progress = this.total > 0 ? (double) this.finished / (double) this.total : 0.0D;
        }

        private static String normalizeReason(String reason) {
            return reason == null || reason.isBlank() ? HudStatus.RUNNING : reason;
        }
    }

    private record PendingStateChange(BlockState originalState, long expireTick) {
    }

    private static final class RollingCounter {
        private static final int MAX_EVENTS = 32768;
        private final long[] timestamps = new long[MAX_EVENTS];
        private final int[] values = new int[MAX_EVENTS];
        private int head;
        private int size;
        private int total;

        private RollingCounter() {
            this.reset();
        }

        private void reset() {
            this.head = 0;
            this.size = 0;
            this.total = 0;
        }

        private void add(int delta) {
            long now = System.nanoTime();
            this.discardExpired(now);
            if (this.size >= MAX_EVENTS) {
                this.discardOldest();
            }
            int index = (this.head + this.size) % MAX_EVENTS;
            this.timestamps[index] = now;
            this.values[index] = delta;
            this.size++;
            this.total += delta;
        }

        private double sumRecent() {
            this.discardExpired(System.nanoTime());
            return this.total;
        }

        private void discardExpired(long now) {
            while (this.size > 0) {
                long timestamp = this.timestamps[this.head];
                if (now - timestamp < RATE_WINDOW_NANOS) {
                    break;
                }
                this.discardOldest();
            }
        }

        private void discardOldest() {
            if (this.size <= 0) {
                return;
            }
            this.total -= this.values[this.head];
            this.timestamps[this.head] = 0L;
            this.values[this.head] = 0;
            this.head = (this.head + 1) % MAX_EVENTS;
            this.size--;
        }
    }
}
