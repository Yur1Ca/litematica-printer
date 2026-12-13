package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Paces the first real construction use; already-started cycles never wait for another start. */
final class BedrockThroughputScheduler<K> {
    enum CycleState { RUNNING, UNMEASURED, COMPLETE, DISCARDED }

    // Only the local comparison JAR carries this package resource. Normal builds retain
    // adaptive pacing without changing the user's interval or adding a saved setting.
    private static final boolean UNPACED_AUTO =
            BedrockThroughputScheduler.class.getResource("unpaced-auto") != null;

    private final Map<K, Long> started = new HashMap<>();
    private final RuntimeTiming timing;
    private long tick = Long.MIN_VALUE;
    private long lastStart = Long.MIN_VALUE;
    private int capacity;
    private int startsThisTick;
    private int cleanupOverlap;
    private int interval = -1;
    private double nextStart;
    private double cycleTicks;
    private boolean learning;

    BedrockThroughputScheduler() { this(RuntimeTiming.disabled()); }

    BedrockThroughputScheduler(RuntimeTiming timing) { this.timing = timing; }

    private boolean immediate() { return UNPACED_AUTO && this.interval == 0; }

    boolean waitingForInterval() {
        return !this.immediate() && this.tick != Long.MIN_VALUE && this.freeSlots() > 0 && this.availableStarts() == 0;
    }

    void reset() {
        this.started.clear();
        this.tick = this.lastStart = Long.MIN_VALUE;
        this.capacity = 0;
        this.startsThisTick = 0;
        this.cleanupOverlap = 0;
        this.interval = -1;
        this.nextStart = this.cycleTicks = 0;
        this.learning = false;
    }

    void beginTick(long now, int capacity, int interval, boolean learning) {
        int cap = Math.max(1, capacity);
        int delay = Math.max(0, interval);
        if (!learning || this.tick != Long.MIN_VALUE && now - this.tick > 1) {
            this.started.replaceAll((owner, start) -> Long.MIN_VALUE);
        }
        if (this.tick != now) this.startsThisTick = 0;
        this.tick = now;
        this.learning = learning;
        if (cap != this.capacity || delay != this.interval) {
            this.capacity = cap;
            this.interval = delay;
            this.cleanupOverlap = 0;
            this.nextStart = this.immediate() || this.lastStart == Long.MIN_VALUE ? now : this.lastStart + this.period();
        }
    }

    boolean hasStarted(K owner) { return this.started.containsKey(owner); }

    boolean startedThisTick() { return this.tick != Long.MIN_VALUE && this.lastStart == this.tick; }

    boolean allowsOverlap() { return BedrockSchedulingPolicy.overlapLimit(this.capacity, this.interval) > 0; }

    // Keep the original timestamps through authoritative AIR, even when a hand is free early.
    void updateCleanup(BedrockCleanupCoordinator.Load load) {
        this.cleanupOverlap = load.overlap();
    }

    private int freeSlots() { return this.capacity + this.cleanupOverlap - this.started.size(); }

    boolean limitReservations() {
        return this.interval == 0 && this.learning && this.cycleTicks > 0 && this.waitingForInterval();
    }

    boolean canStart(K owner) {
        return this.hasStarted(owner) || this.availableStarts() > 0;
    }

    int availableStarts() {
        if (this.tick == Long.MIN_VALUE) return 0;
        if (this.immediate()) {
            // A cleanup confirmation can return a slot between beginTick and finishTick,
            // but it cannot give this tick another construction budget.
            return Math.max(0, Math.min(this.freeSlots(), this.capacity - this.startsThisTick));
        }
        // Keep only this tick's fractional allowance. Time spent idle cannot buy a later burst.
        double due = this.tick + 1.0 - Math.max(this.nextStart, this.tick);
        int allowance = (int) Math.ceil(Math.max(0, due / this.period() - 1.0e-9));
        return Math.max(0, Math.min(this.freeSlots(), allowance));
    }

    record StartWindow(int due, boolean pair) {
        int limit() { return pair ? due + 1 : due; }
    }

    StartWindow initialWindow(int free, boolean toolPending) {
        int due = Math.min(this.availableStarts(), free);
        if (this.immediate()) return new StartWindow(due, false);
        // Bring forward at most one torch use due within the next two ticks.
        boolean pair = due == 1 && free >= 2 && this.freeSlots() >= 2 && !toolPending
                && this.learning && this.interval == 0 && this.cycleTicks > 0
                && Math.max(this.nextStart, this.tick) + this.period() < this.tick + 3.0;
        return new StartWindow(due, pair);
    }

    void startedBatch(List<K> owners, StartWindow window) {
        int count = 0;
        for (K owner : owners) {
            if (this.hasStarted(owner)) continue;
            if (++count > window.limit()) throw new IllegalStateException("Bedrock construction exceeded its batch window");
            this.recordStart(owner);
        }
        if (count > window.due()) this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_PAIRED_STARTS, 1);
    }

    void started(K owner) {
        if (this.hasStarted(owner)) return;
        if (this.availableStarts() == 0) throw new IllegalStateException("No bedrock construction start available");
        this.recordStart(owner);
    }

    private void recordStart(K owner) {
        this.started.put(owner, this.learning ? this.tick : Long.MIN_VALUE);
        this.startsThisTick++;
        this.lastStart = this.tick;
        if (!this.immediate()) this.nextStart = Math.max(this.nextStart, this.tick) + this.period();
        this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_STARTS, 1);
    }

    void observeCycles(Function<K, CycleState> observation) {
        var iterator = this.started.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            CycleState state = observation.apply(entry.getKey());
            if (state == CycleState.RUNNING) continue;
            if (state == CycleState.UNMEASURED) { entry.setValue(Long.MIN_VALUE); continue; }
            if (state == CycleState.COMPLETE && entry.getValue() != Long.MIN_VALUE && this.learning) {
                double elapsed = Math.max(1, this.tick - entry.getValue());
                this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_MEASURED_CYCLES, 1);
                this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_CYCLE_TICKS, (long) elapsed);
                if (!UNPACED_AUTO) {
                    this.cycleTicks = this.cycleTicks == 0 ? elapsed : this.cycleTicks + (elapsed - this.cycleTicks) / 4;
                }
            }
            iterator.remove();
        }
    }

    private double period() {
        if (this.interval > 0) return this.interval;
        return this.cycleTicks > 0 ? this.cycleTicks / (this.capacity + this.cleanupOverlap) : 1;
    }

}
