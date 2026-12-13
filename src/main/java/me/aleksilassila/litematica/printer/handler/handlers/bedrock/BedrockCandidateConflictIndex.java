package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

/** Incremental occupancy index used while admitting a same-tick bedrock batch. */
final class BedrockCandidateConflictIndex {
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

    static List<BlockPos> select(List<BedrockCandidatePlan> ranked, int limit, BedrockScanMetrics metrics) {
        var conflicts = new BedrockCandidateConflictIndex();
        List<BlockPos> result = new ArrayList<>(Math.min(ranked.size(), limit));
        for (BedrockCandidatePlan candidate : ranked) {
            if (result.size() >= limit) break;
            // Exposure and cleanup probes can arm a cooldown. Run once in stable order,
            // before reserving space that an independent fallback could use this tick.
            BedrockController.primeSubmissionPlan(candidate.pos(), candidate.layout(), candidate.placement(), candidate.slimePos());
            if (!BedrockController.canAccept(candidate.pos())) continue;
            if (hasActiveConflict(candidate)) {
                metrics.event(BEDROCK_ACTIVE_CONFLICT);
            } else if (BedrockController.deferPendingCleanup(candidate)) {
                metrics.event(BEDROCK_DEFER_CLEANUP);
            } else if (!conflicts.tryReserve(candidate)) {
                metrics.event(BEDROCK_LOCAL_CONFLICT);
            } else {
                result.add(candidate.pos());
            }
        }
        return result;
    }

    private static boolean hasActiveConflict(BedrockCandidatePlan candidate) {
        for (BlockPos pos : candidate.structuralPositions()) {
            if (BedrockController.isPositionReservedByOtherTarget(pos, null)) return true;
        }
        return candidate.placement() != null
                && BedrockController.isTorchPlacementReservedByOtherTarget(candidate.placement(), null);
    }

    boolean tryReserve(BedrockCandidatePlan candidate) {
        if (intersects(candidate.structuralPositions(), this.structural)
                || intersects(candidate.structuralPositions(), this.power)
                || intersects(candidate.powerReservationPositions(), this.structural)) {
            return false;
        }
        for (BedrockCandidatePlan existing : this.selected) {
            if (candidate.layout() == null || existing.layout() == null) {
                continue;
            }
            if (candidate.placement() != null && existing.placement() != null
                    && sameTorchPlacement(candidate.placement(), existing.placement())) {
                continue;
            }
            if (isTorchPoweredBy(candidate.layout().getPistonPos(), existing.placement())
                    || isTorchPoweredBy(existing.layout().getPistonPos(), candidate.placement())) {
                return false;
            }
        }
        this.structural.addAll(candidate.structuralPositions());
        this.power.addAll(candidate.powerReservationPositions());
        this.selected.add(candidate);
        return true;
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
        return pistonPos != null
                && placement != null
                && placement.getTorchPos() != null
                && BedrockEnvironment.getTorchInfluencePositions(pistonPos).contains(placement.getTorchPos());
    }
}
