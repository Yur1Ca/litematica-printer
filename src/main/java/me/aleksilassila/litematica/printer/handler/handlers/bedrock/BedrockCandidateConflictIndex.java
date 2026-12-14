package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockAdmissionController.PowerCheck;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

/** Incremental occupancy index used while admitting a same-tick bedrock batch. */
final class BedrockCandidateConflictIndex {
    private static final int MAX_ALTERNATES_PER_PASS = 2;
    private final Set<BlockPos> structural = new HashSet<>();
    private final Set<BlockPos> power = new HashSet<>();
    private final List<BedrockCandidatePlan> selected = new ArrayList<>();

    // A cache entry may still be owned by a live machine. Keep its rank for later,
    // but do not let it suppress discovery. Power sharing stays in the real admission pass.
    static boolean needsDiscovery(List<BedrockCandidatePlan> cached, int limit) {
        if (cached.size() < limit) return true;
        Set<BlockPos> occupied = BedrockController.reservedPositions();
        if (occupied.isEmpty()) return false;
        int available = 0;
        for (var plan : cached) {
            if (!intersects(plan.structuralPositions(), occupied) && ++available >= limit) return false;
        }
        return true;
    }

    static List<BlockPos> select(ClientLevel level, List<BedrockCandidatePlan> ranked, int limit, BedrockScanMetrics metrics) {
        var conflicts = new BedrockCandidateConflictIndex();
        List<BlockPos> result = new ArrayList<>(Math.min(ranked.size(), limit));
        var retry = new ArrayList<BedrockCandidatePlan>(MAX_ALTERNATES_PER_PASS);
        for (BedrockCandidatePlan candidate : ranked) {
            if (result.size() >= limit) break;
            // Exposure and cleanup probes can arm a cooldown. Run once in stable order,
            // before reserving space that an independent fallback could use this tick.
            BedrockController.primeSubmissionPlan(candidate.pos(), candidate.layout(), candidate.placement(), candidate.slimePos());
            if (!BedrockController.canAccept(candidate.pos())) continue;
            if (hasStructuralConflict(candidate)) {
                metrics.event(BEDROCK_ACTIVE_CONFLICT);
                continue;
            }
            // A pending deletion still owns the target's wakeup even if another
            // machine takes the last slot before the alternate pass.
            var check = BedrockController.checkPrimaryPower(candidate);
            if (check == PowerCheck.CLEANUP) {
                metrics.event(BEDROCK_DEFER_CLEANUP);
                continue;
            }
            if (conflicts.structuralConflict(candidate)) {
                metrics.event(BEDROCK_LOCAL_CONFLICT);
                continue;
            }
            if (check == PowerCheck.CLEAR && conflicts.tryReservePower(candidate)) {
                result.add(candidate.pos());
                continue;
            }
            metrics.event(check == PowerCheck.OCCUPIED ? BEDROCK_ACTIVE_CONFLICT : BEDROCK_LOCAL_CONFLICT);
            if (candidate.placement() != null && !candidate.layout().isHorizontal()
                    && retry.size() < MAX_ALTERNATES_PER_PASS) {
                retry.add(candidate);
            }
        }
        // Preserve ordinary winners and their order. Only fill otherwise unused places.
        for (var plan : retry) {
            if (result.size() >= limit) break;
            if (conflicts.structuralConflict(plan)) continue;
            metrics.event(BEDROCK_ALTERNATE_PROBES);
            var alternate = plan.alternate(level, placement ->
                    !sameTorchPlacement(placement, plan.placement())
                    && !conflicts.structural.contains(placement.getSupportPos())
                    && !conflicts.structural.contains(placement.getTorchPos())
                    && !conflicts.powerConflict(plan.layout(), placement)
                    && BedrockController.canUseAlternatePower(plan, placement));
            if (alternate == null) continue;
            conflicts.reserve(alternate);
            BedrockController.primeSubmissionPlan(plan.pos(), plan.layout(), alternate.placement(), alternate.slimePos());
            result.add(plan.pos());
            metrics.event(BEDROCK_ALTERNATE_SELECTED);
        }
        return result;
    }

    private static boolean hasStructuralConflict(BedrockCandidatePlan candidate) {
        for (BlockPos pos : candidate.structuralPositions()) {
            if (BedrockController.isPositionReservedByOtherTarget(pos, null)) return true;
        }
        return false;
    }

    boolean tryReserve(BedrockCandidatePlan candidate) {
        return !structuralConflict(candidate) && tryReservePower(candidate);
    }

    private boolean tryReservePower(BedrockCandidatePlan candidate) {
        if (intersects(candidate.powerReservationPositions(), this.structural)
                || powerConflict(candidate.layout(), candidate.placement())) return false;
        reserve(candidate);
        return true;
    }

    private boolean structuralConflict(BedrockCandidatePlan candidate) {
        return intersects(candidate.structuralPositions(), this.structural)
                || intersects(candidate.structuralPositions(), this.power);
    }

    private boolean powerConflict(BedrockMachineLayout layout, BedrockTorchPlacement placement) {
        for (BedrockCandidatePlan existing : this.selected) {
            if (layout == null || existing.layout() == null) {
                continue;
            }
            if (placement != null && existing.placement() != null
                    && sameTorchPlacement(placement, existing.placement())) {
                continue;
            }
            if (isTorchPoweredBy(layout.getPistonPos(), existing.placement())
                    || isTorchPoweredBy(existing.layout().getPistonPos(), placement)) {
                return true;
            }
        }
        return false;
    }

    private void reserve(BedrockCandidatePlan candidate) {
        this.structural.addAll(candidate.structuralPositions());
        this.power.addAll(candidate.powerReservationPositions());
        this.selected.add(candidate);
    }

    private static boolean intersects(Iterable<BlockPos> positions, Set<BlockPos> occupied) {
        for (BlockPos pos : positions) {
            if (occupied.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameTorchPlacement(BedrockTorchPlacement left, BedrockTorchPlacement right) {
        return left.getClickedFace() == right.getClickedFace()
                && left.getSupportPos() != null
                && left.getSupportPos().equals(right.getSupportPos())
                && left.getTorchPos() != null
                && left.getTorchPos().equals(right.getTorchPos());
    }

    private static boolean isTorchPoweredBy(BlockPos pistonPos, BedrockTorchPlacement placement) {
        return pistonPos != null && placement != null && BedrockPlacementQuery.inTorchRange(pistonPos, placement.getTorchPos());
    }
}
