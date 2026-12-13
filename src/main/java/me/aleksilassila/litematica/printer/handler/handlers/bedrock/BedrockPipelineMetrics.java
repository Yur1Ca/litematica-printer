package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason;
import net.minecraft.core.BlockPos;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

/** End-of-client-tick occupancy. Each HUD slot contributes one stage per sample.
 * Hand, supply and pacing observations can overlap these stages and each other. */
final class BedrockPipelineMetrics {
    record Hands(boolean fence, boolean refresh, int marker) {
        boolean tool() { return this.marker >= 0; }
    }

    private final RuntimeTiming timing;
    private final BedrockScanMetrics scan;
    private boolean entered;
    private long idleTicks;
    private long supplyTicks;
    private int previousMarker = -1;

    BedrockPipelineMetrics(RuntimeTiming timing, BedrockScanMetrics scan) {
        this.timing = timing;
        this.scan = scan;
    }

    void entered() { this.entered = true; }
    void reset() {
        this.entered = false;
        this.previousMarker = -1;
        this.idleTicks = this.supplyTicks = 0;
    }

    // Track consecutive samples, even across profile windows. A free slot does not
    // prove there was a reachable target. Restocks are reported separately.
    void observeWait(boolean idle, boolean supplies) {
        this.supplyTicks = supplies ? this.supplyTicks + 1 : 0;
        this.idleTicks = idle && !supplies ? this.idleTicks + 1 : 0;
        this.timing.maximum("bedrock", BEDROCK_OPEN_IDLE_MAX_TICKS, this.idleTicks);
        this.timing.maximum("bedrock", BEDROCK_SUPPLY_MAX_TICKS, this.supplyTicks);
    }

    void sample(BedrockTargetRegistry targets, BedrockCleanupCoordinator cleanup, BedrockPlacer placer,
                BedrockThroughputScheduler<BlockPos> starts, BedrockAdmissionController admission,
                boolean awaitingSupplies, boolean mutationsAllowed) {
        boolean processed = this.entered;
        this.entered = false;
        if (!processed && targets.isEmpty() && cleanup.isEmpty()) {
            this.reset();
            return;
        }
        try {
            // Polling isSettling() or isPending() can advance the inventory or invalidate a marker.
            Hands hands = placer.profileHands();
            var load = admission.cleanupLoad();
            int cap = admission.activeCap();
            int interval = admission.configuredInterval();
            boolean mining = placer.hasActiveCleanupMining();
            boolean paced = processed && starts.waitingForInterval();
            int active = 0;
            int running = 0;
            int reserved = 0;
            for (var it = targets.iterator(); it.hasNext();) {
                var target = it.next();
                if (target == null || !BedrockSchedulingPolicy.countsTowardsActiveCap(target.getStatus())) continue;
                active++;
                boolean started = starts.hasStarted(target.getBedrockPos());
                if (started) running++;
                var phase = stage(target.getStatus(), target.hasTried(), started,
                        target.initializeTick(), target.hasDeferredInitialTorch());
                this.count(phase, 1);
                if (target.getSlimePos() != null) this.count(BEDROCK_SLIME_SLOTS, 1);
                if (phase == BEDROCK_RESERVED_SLOTS) {
                    reserved++;
                    if (target.tickTimes() >= 10) this.count(BEDROCK_RESERVED_10_PLUS_TICKS, 1);
                }
                if (phase == BEDROCK_READY_SLOTS) {
                    if (hands.tool()) this.count(BEDROCK_READY_TOOL_PENDING_SLOTS, 1);
                    if (hands.fence()) this.count(BEDROCK_READY_INVENTORY_SLOTS, 1);
                }
            }
            int shared = load.usedOverlap(active, cap);
            // Reservations already consume admission capacity. Late residue can also take back
            // a construction slot while the unstarted owner is still in the registry.
            int open = Math.max(0, cap - active - load.occupied());
            this.observeWait(processed && mutationsAllowed && open > 0 && !starts.startedThisTick(), awaitingSupplies);
            int room = Math.max(0, cap - running - load.occupied());
            this.count(BEDROCK_UNSTARTED_SLOTS, active - running);
            if (processed) this.count(BEDROCK_DUE_UNUSED, Math.min(room, starts.availableStarts()));
            if (paced) this.count(BEDROCK_OPEN_PACED_SLOTS, open);
            this.scan.sampleGap(open, processed, awaitingSupplies, hands.fence(),
                    mutationsAllowed, mining, admission.hasSubmissionBudget());
            this.count(BEDROCK_CLEANUP_OVERLAP_SLOTS, shared);
            this.occupancy(cap, interval, active, load.total() - shared);
            if (paced && running + load.occupied() < cap) this.count(BEDROCK_PACED_RESERVATIONS, reserved);
            if (!processed) this.count(BEDROCK_SKIPPED_TICKS, 1);
            if (processed && !mutationsAllowed) this.count(BEDROCK_MUTATIONS_DISABLED_TICKS, 1);
            if (awaitingSupplies) this.count(BEDROCK_SUPPLY_TICKS, 1);
            if (mining) this.count(BEDROCK_CLEANUP_MINING_TICKS, 1);
            if (hands.fence()) this.count(BEDROCK_INVENTORY_FENCE_TICKS, 1);
            if (hands.refresh()) this.count(BEDROCK_REFRESH_TICKS, 1);
            if (hands.tool()) {
                this.count(BEDROCK_TOOL_PENDING_TICKS, 1);
                if (this.previousMarker == hands.marker()) this.count(BEDROCK_TOOL_ACK_CARRY_TICKS, 1);
            }
            this.previousMarker = hands.marker();
        } catch (RuntimeException ignored) {
            this.reset();
            this.count(BEDROCK_PROFILE_ERRORS, 1);
        }
    }

    static Reason stage(BedrockTarget.Status status, boolean attempted, boolean started,
                        int initialized, boolean deferredTorch) {
        if (attempted) return BEDROCK_CONFIRM_SLOTS;
        if (status == BedrockTarget.Status.RECOVERING) return BEDROCK_RECOVERY_SLOTS;
        if (status == BedrockTarget.Status.EXTENDED) return BEDROCK_READY_SLOTS;
        if (!started) return BEDROCK_RESERVED_SLOTS;
        if (initialized < 0 || deferredTorch || status == BedrockTarget.Status.UNEXTENDED_WITHOUT_POWER_SOURCE) {
            return BEDROCK_BUILD_SLOTS;
        }
        return BEDROCK_EXTENSION_SLOTS;
    }

    private void occupancy(int capacity, int interval, int active, int reachable) {
        this.count(BEDROCK_SAMPLES, 1);
        this.count(BEDROCK_CAPACITY_TICKS, capacity);
        if (interval == 0) this.count(BEDROCK_AUTO_TICKS, 1);
        else this.count(BEDROCK_INTERVAL_SUM, interval);
        this.count(BEDROCK_CLEANUP_SLOTS, reachable);
        if (active + reachable >= capacity) this.count(BEDROCK_FULL_TICKS, 1);
        if (active + reachable > capacity) this.count(BEDROCK_OVER_CAP_TICKS, 1);
    }

    private void count(Reason reason, int amount) {
        this.timing.count("bedrock", reason, amount);
    }
}
