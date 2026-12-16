package me.aleksilassila.litematica.printer.core.diagnostics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/** Client-thread diagnostics only. Inclusive durations are never inputs to scheduling or budgets. */
public final class RuntimeTiming {
    public enum Stage {
        RUNTIME_TICK, MATERIAL_TICK, MINING_TICK, MODULE_TICK, MODULE_PREPROCESS,
        MODULE_ITERATION, ACTION_EXECUTION, CANDIDATE_SETUP, CANDIDATE_LOOKUP,
        INDEX_CHECK, INDEX_BUILD, CURSOR_BUILD, INDEX_FILTER, INDEX_SORT, INDEX_COPY,
        CLASSIFICATION, EXACT_FILTER, PRINT_COLLECTION, PRINT_SORT, TRENCH_DISCOVERY,
        SHADOW_SNAPSHOT, SHADOW_QUEUE, SHADOW_COMPUTE, SHADOW_READY
    }

    public enum Reason {
        NEW_SESSION, REGION_REPLACED, OWNER_RESET, CHUNK_REPLACED, CURSOR_CREATED,
        PASS_RESTART, SOURCE_CHANGED, INDEX_REBUILT, INDEX_WAITING,
        INDEX_POSITIONS_VISITED, INDEX_CANDIDATES,
        BEDROCK_ATTEMPTS, BEDROCK_RETRIES, BEDROCK_CONFIRMED_ATTEMPTS, BEDROCK_DISCARDED_ATTEMPTS,
        BEDROCK_ATTEMPT_TIMEOUTS, BEDROCK_FIRST_UPDATES, BEDROCK_FIRST_UPDATE_TICKS,
        BEDROCK_FINISHED_ATTEMPTS, BEDROCK_ATTEMPT_TICKS,
        BEDROCK_SAMPLES, BEDROCK_CAPACITY_TICKS, BEDROCK_AUTO_TICKS, BEDROCK_INTERVAL_SUM,
        BEDROCK_FULL_TICKS, BEDROCK_OVER_CAP_TICKS, BEDROCK_SKIPPED_TICKS,
        BEDROCK_RESERVED_SLOTS, BEDROCK_BUILD_SLOTS, BEDROCK_EXTENSION_SLOTS,
        BEDROCK_READY_SLOTS, BEDROCK_CONFIRM_SLOTS, BEDROCK_RECOVERY_SLOTS, BEDROCK_CLEANUP_SLOTS,
        BEDROCK_PACED_RESERVATIONS, BEDROCK_RESERVED_10_PLUS_TICKS, BEDROCK_SLIME_SLOTS,
        BEDROCK_SUPPLY_TICKS, BEDROCK_MUTATIONS_DISABLED_TICKS, BEDROCK_CLEANUP_MINING_TICKS,
        BEDROCK_INVENTORY_FENCE_TICKS, BEDROCK_REFRESH_TICKS, BEDROCK_TOOL_PENDING_TICKS,
        BEDROCK_READY_TOOL_PENDING_SLOTS, BEDROCK_READY_INVENTORY_SLOTS,
        BEDROCK_TOOL_MARKERS, BEDROCK_TOOL_ACKS, BEDROCK_TOOL_INVALIDATIONS, BEDROCK_TOOL_ACK_CARRY_TICKS,
        BEDROCK_CLEANUP_REQUEUED, BEDROCK_STARTS, BEDROCK_MEASURED_CYCLES, BEDROCK_CYCLE_TICKS,
        BEDROCK_CLEANUP_OVERLAP_SLOTS, BEDROCK_PAIRED_STARTS,
        BEDROCK_RESET_EYE, BEDROCK_RESET_SETTINGS, BEDROCK_RESET_RULES, BEDROCK_RETRY_REOFFERED,
        BEDROCK_MEMO_RETAINED, BEDROCK_DEFER_CLEANUP,
        BEDROCK_OPEN_IDLE_MAX_TICKS, BEDROCK_SUPPLY_MAX_TICKS,
        BEDROCK_RESET_INVENTORY, BEDROCK_MEMO_CHANGED, BEDROCK_MEMO_EXPIRED, BEDROCK_MEMO_CLEARED,
        BEDROCK_SCAN_OPEN_SLOTS, BEDROCK_SCAN_ALLOWANCE, BEDROCK_SCAN_BUDGET, BEDROCK_PASSES,
        BEDROCK_SOURCE_COMPLETE, BEDROCK_SOURCE_PAUSED, BEDROCK_SOURCE_LIMIT, BEDROCK_MODEL_YIELD,
        BEDROCK_FILTER_RANGE, BEDROCK_FILTER_SELECTION, BEDROCK_FILTER_BLOCK, BEDROCK_FILTER_CACHED,
        BEDROCK_FILTER_REJECTED, BEDROCK_SCANNED, BEDROCK_MODELED, BEDROCK_NO_LAYOUT, BEDROCK_NO_SIDE,
        BEDROCK_BACKLOG_ADDED, BEDROCK_BACKLOG_FULL, BEDROCK_BACKLOG_SIZE, BEDROCK_BACKLOG_COOLDOWN,
        BEDROCK_DROP_RANGE, BEDROCK_DROP_SELECTION, BEDROCK_DROP_BLOCK, BEDROCK_DROP_LAYOUT,
        BEDROCK_REBUILD_REACH, BEDROCK_REBUILD_DIRTY, BEDROCK_PLAN_REUSED,
        BEDROCK_ACTIVE_CONFLICT, BEDROCK_LOCAL_CONFLICT, BEDROCK_SELECTED, BEDROCK_DELIVERED,
        BEDROCK_ALTERNATE_PROBES, BEDROCK_ALTERNATE_SELECTED,
        BEDROCK_SUBMISSIONS, BEDROCK_ADMITTED, BEDROCK_ADMITTED_SLIME,
        BEDROCK_REJECT_BUDGET, BEDROCK_REJECT_CAP, BEDROCK_REJECT_SIDE, BEDROCK_REJECT_PRESSURE,
        BEDROCK_REJECT_SELECTION, BEDROCK_REJECT_COOLDOWN, BEDROCK_REJECT_RESERVED, BEDROCK_REJECT_RANGE,
        BEDROCK_REJECT_EXPOSURE, BEDROCK_REJECT_RESOURCES, BEDROCK_REJECT_CREATE, BEDROCK_REJECT_CLEANUP,
        BEDROCK_REJECT_OVERLAP, BEDROCK_REJECT_BLOCK, BEDROCK_REJECT_OTHER,
        BEDROCK_OPEN_SLOTS, BEDROCK_UNSTARTED_SLOTS, BEDROCK_DUE_UNUSED, BEDROCK_OPEN_PACED_SLOTS,
        BEDROCK_GAP_SKIPPED, BEDROCK_GAP_SUPPLY, BEDROCK_GAP_FENCE, BEDROCK_GAP_MUTATION,
        BEDROCK_GAP_MINING, BEDROCK_GAP_BUDGET, BEDROCK_GAP_REJECTED, BEDROCK_GAP_NO_PASS,
        BEDROCK_GAP_PAUSED, BEDROCK_GAP_EMPTY, BEDROCK_GAP_COOLDOWN, BEDROCK_GAP_LAYOUT,
        BEDROCK_GAP_SELECTED, BEDROCK_GAP_PARTIAL,
        BEDROCK_PROFILE_ERRORS,
        SHADOW_MATCHED, SHADOW_MISMATCHED, SHADOW_STALE, SHADOW_FAILED,
        SHADOW_SUPERSEDED, SHADOW_OVERWRITTEN
    }

    public record Sample(String owner, Stage stage, long calls, long totalNanos, long maxNanos) { }
    public record Counter(String owner, Reason reason, long count) { }
    public record Snapshot(List<Sample> samples, List<Counter> counters) { }

    private static final RuntimeTiming DISABLED = new RuntimeTiming(false, () -> 0L);
    private static final int MAX_OWNERS = 16;
    private final boolean enabled;
    private final LongSupplier clock;
    private final Map<String, Totals> owners;

    public RuntimeTiming(boolean enabled, LongSupplier clock) {
        this.enabled = enabled;
        this.clock = clock;
        this.owners = enabled ? new LinkedHashMap<>() : null;
    }

    public static RuntimeTiming disabled() { return DISABLED; }
    public boolean enabled() { return this.enabled; }
    public long start() { return this.enabled ? this.clock.getAsLong() : 0L; }

    public void finish(String owner, Stage stage, long start) {
        if (!this.enabled) return;
        this.recordElapsed(owner, stage, this.clock.getAsLong() - start);
    }

    /** Import a completed worker duration on the client thread; never call this from the worker. */
    public void recordElapsed(String owner, Stage stage, long durationNanos) {
        if (!this.enabled) return;
        long elapsed = Math.max(0L, durationNanos);
        Totals totals = this.totals(owner);
        int index = stage.ordinal();
        totals.calls[index]++;
        totals.nanos[index] += elapsed;
        totals.maximum[index] = Math.max(totals.maximum[index], elapsed);
    }

    public void count(String owner, Reason reason, long amount) {
        if (this.enabled && amount > 0L) this.totals(owner).counts[reason.ordinal()] += amount;
    }

    public void maximum(String owner, Reason reason, long value) {
        if (!this.enabled || value <= 0L) return;
        long[] counts = this.totals(owner).counts;
        counts[reason.ordinal()] = Math.max(counts[reason.ordinal()], value);
    }

    private Totals totals(String owner) {
        Totals totals = this.owners.get(owner);
        if (totals != null) return totals;
        // Bound diagnostic memory even if a future caller accidentally supplies position-based keys.
        String key = this.owners.size() < MAX_OWNERS ? owner : "other";
        return this.owners.computeIfAbsent(key, ignored -> new Totals());
    }

    public Snapshot snapshot() {
        if (!this.enabled) return new Snapshot(List.of(), List.of());
        List<Sample> samples = new ArrayList<>();
        List<Counter> counters = new ArrayList<>();
        this.owners.forEach((owner, totals) -> {
            for (Stage stage : Stage.values()) {
                int index = stage.ordinal();
                if (totals.calls[index] > 0) samples.add(new Sample(owner, stage, totals.calls[index],
                        totals.nanos[index], totals.maximum[index]));
            }
            for (Reason reason : Reason.values()) {
                long count = totals.counts[reason.ordinal()];
                if (count > 0) counters.add(new Counter(owner, reason, count));
            }
        });
        return new Snapshot(List.copyOf(samples), List.copyOf(counters));
    }

    public void reset() { if (this.enabled) this.owners.clear(); }

    private static final class Totals {
        final long[] calls = new long[Stage.values().length];
        final long[] nanos = new long[Stage.values().length];
        final long[] maximum = new long[Stage.values().length];
        final long[] counts = new long[Reason.values().length];
    }
}
