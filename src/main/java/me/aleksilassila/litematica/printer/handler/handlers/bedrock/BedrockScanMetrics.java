package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

/** Observations from the existing planner and admission decisions. Never polls a gate. */
public final class BedrockScanMetrics {
    private final RuntimeTiming timing;
    private Reason outcome = BEDROCK_GAP_NO_PASS;

    BedrockScanMetrics(RuntimeTiming timing) { this.timing = timing; }

    void reset() { this.outcome = BEDROCK_GAP_NO_PASS; }

    void count(Reason reason, int n) { this.timing.count("bedrock", reason, n); }

    void event(Reason reason) { this.count(reason, 1); }

    public void inventoryReset() { this.event(BEDROCK_RESET_INVENTORY); }

    void submission() { this.event(BEDROCK_SUBMISSIONS); }

    void beforeScan(int free, int allowance, int budget) {
        this.count(BEDROCK_SCAN_OPEN_SLOTS, Math.max(0, free));
        this.count(BEDROCK_SCAN_ALLOWANCE, allowance);
        this.count(BEDROCK_SCAN_BUDGET, budget);
    }

    void pass(int backlog, int eligible, int live, int selected, boolean more) {
        if (!this.timing.enabled()) return;
        this.event(BEDROCK_PASSES);
        this.count(BEDROCK_BACKLOG_SIZE, backlog);
        this.count(BEDROCK_BACKLOG_COOLDOWN, backlog - eligible);
        this.count(BEDROCK_SELECTED, selected);
        if (selected > 0) this.outcome = BEDROCK_GAP_SELECTED;
        else if (live > 0) this.outcome = BEDROCK_GAP_REJECTED;
        else if (eligible > 0) this.outcome = BEDROCK_GAP_LAYOUT;
        else if (backlog > 0) this.outcome = BEDROCK_GAP_COOLDOWN;
        else if (more) this.outcome = BEDROCK_GAP_PAUSED;
        else if (this.outcome != BEDROCK_GAP_LAYOUT) this.outcome = BEDROCK_GAP_EMPTY;
    }

    void noLayout(boolean side) {
        if (!this.timing.enabled()) return;
        this.event(side ? BEDROCK_NO_SIDE : BEDROCK_NO_LAYOUT);
        this.outcome = BEDROCK_GAP_LAYOUT;
    }

    // A candidate can be probed more than once. These count rejections of checks,
    // while SUBMISSIONS and ADMITTED count real calls and accepted owners.
    void rejected(String reason) {
        if (!this.timing.enabled()) return;
        this.outcome = BEDROCK_GAP_REJECTED;
        this.event(switch (reason) {
            case "interval_window", "submit_cap" -> BEDROCK_REJECT_BUDGET;
            case "active_cap" -> BEDROCK_REJECT_CAP;
            case "side_lane_busy", "side_disabled" -> BEDROCK_REJECT_SIDE;
            case "accept_backpressure" -> BEDROCK_REJECT_PRESSURE;
            case "outside_selection" -> BEDROCK_REJECT_SELECTION;
            case "retry_cooldown" -> BEDROCK_REJECT_COOLDOWN;
            case "reserved_by_active_target", "duplicate_active_target", "occupied_by_active_piston" -> BEDROCK_REJECT_RESERVED;
            case "out_of_range_bedrock", "out_of_range_machine" -> BEDROCK_REJECT_RANGE;
            case "await_target_exposure" -> BEDROCK_REJECT_EXPOSURE;
            case "missing_resources" -> BEDROCK_REJECT_RESOURCES;
            case "target_failed_on_create" -> BEDROCK_REJECT_CREATE;
            case "pending_cleanup" -> BEDROCK_REJECT_CLEANUP;
            case "machine_overlap" -> BEDROCK_REJECT_OVERLAP;
            case "target_gone" -> BEDROCK_REJECT_BLOCK;
            default -> BEDROCK_REJECT_OTHER;
        });
    }

    void admitted(BedrockTarget target) {
        if (!this.timing.enabled()) return;
        this.event(BEDROCK_ADMITTED);
        if (target.getSlimePos() != null) this.event(BEDROCK_ADMITTED_SLIME);
        this.outcome = BEDROCK_GAP_PARTIAL;
    }

    /** GAP_* partitions end-of-tick admission headroom by observed context, not proven causality.
     * Pacing is orthogonal: a reservation can still be made while first uses are paced. */
    void sampleGap(int open, boolean processed, boolean supplies, boolean fence,
                   boolean mutationsAllowed, boolean mining, boolean hasBudget) {
        if (open <= 0) return;
        this.count(BEDROCK_OPEN_SLOTS, open);
        Reason gap = this.outcome;
        if (!processed) gap = BEDROCK_GAP_SKIPPED;
        else if (supplies) gap = BEDROCK_GAP_SUPPLY;
        else if (fence) gap = BEDROCK_GAP_FENCE;
        else if (!mutationsAllowed) gap = BEDROCK_GAP_MUTATION;
        else if (mining) gap = BEDROCK_GAP_MINING;
        else if (!hasBudget) gap = BEDROCK_GAP_BUDGET;
        this.count(gap, open);
    }
}
