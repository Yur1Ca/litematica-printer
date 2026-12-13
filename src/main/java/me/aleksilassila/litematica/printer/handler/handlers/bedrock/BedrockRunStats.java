package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;

/** Mutable counters owned by one runtime epoch. */
final class BedrockRunStats {
    final BedrockScanMetrics scan;
    int acceptedThisTick;
    int rejectedThisTick;
    int confirmedSuccesses;
    int submittedTargets;
    int failedTargets;
    int stuckTargets;
    String lastReason = "idle";

    BedrockRunStats() { this(RuntimeTiming.disabled()); }

    BedrockRunStats(RuntimeTiming timing) { this.scan = new BedrockScanMetrics(timing); }

    void reject(String reason) {
        this.lastReason = reason;
        this.scan.rejected(reason);
    }

    void reset() {
        this.scan.reset();
        this.acceptedThisTick = 0;
        this.rejectedThisTick = 0;
        this.confirmedSuccesses = 0;
        this.submittedTargets = 0;
        this.failedTargets = 0;
        this.stuckTargets = 0;
        this.lastReason = "idle";
    }

    void beginTick() {
        this.scan.reset();
        this.acceptedThisTick = 0;
        this.rejectedThisTick = 0;
    }

    double successRate() {
        int failures = this.failedTargets + this.stuckTargets;
        int resolved = this.confirmedSuccesses + failures;
        return resolved > 0 ? (double) this.confirmedSuccesses / (double) resolved : 0.0D;
    }
}
