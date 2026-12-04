package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage;
import net.minecraft.core.BlockPos;

import java.util.Iterator;
import java.util.concurrent.atomic.AtomicReference;

/** Consumes one feature candidate stream without owning its scan lifecycle. */
final class ModuleIterationRunner {
    private static final int BUDGET_CHECK_INTERVAL = 8;

    private ModuleIterationRunner() {
    }

    static FeatureModuleBase.IterationOutcome run(FeatureModuleBase module, PrinterBox interactionBox) {
        int maxEffectiveExec = module.getMaxEffectiveExecutionsPerTick();
        int scanGuardLimit = module.getScanGuardLimit();
        int totalIterCount = 0;
        int effectiveExecCount = 0;
        int budgetChecks = 0;
        long actionExecutionNanos = 0L;
        module.beginIterationActionAccounting();
        ScanWorkSlice workSlice = module.scanEngine.openWorkSlice(module.getId());
        try {
            boolean interrupt = false;
            boolean didWork = false;
            boolean foundCandidate = false;
            boolean prefilteredReachAndSelection = module.iterationPositionsPrefilterReachAndSelection();
            boolean prefilteredCooldown = module.iterationPositionsPrefilterCooldown();
            boolean exactCandidates = module.iterationPositionsAreExactCandidates();
            AtomicReference<Boolean> skip = new AtomicReference<>(false);

            int completedPassesBefore = module.scanEngine.metricsFor(module.getId()).completedPasses();
            Iterable<BlockPos> positions = module.getIterationPositions(interactionBox);
            module.rememberIterationPreviewScope(interactionBox);
            Iterator<BlockPos> iterator = positions.iterator();
            boolean emptyList = positions instanceof java.util.List<?> list && list.isEmpty();
            while (true) {
                if (++budgetChecks % BUDGET_CHECK_INTERVAL == 0
                        && workSlice.isExceeded(actionExecutionNanos + module.additionalIterationActionNanos())) {
                    interrupt = true;
                    break;
                }
                if (scanGuardLimit > 0 && totalIterCount >= scanGuardLimit) {
                    interrupt = true;
                    break;
                }
                // A queued click owns the current hand even when its owner is this module.
                if (skip.get() || module.actionBroker.isResourceHeld(ResourceLease.LOOK)) {
                    interrupt = true;
                    break;
                }
                // hasNext() may advance a live scan; check every iteration guard before probing it.
                if (emptyList) break;
                if (!workSlice.tryAdvance()) {
                    interrupt = true;
                    break;
                }
                if (!iterator.hasNext()) break;
                BlockPos pos = iterator.next();
                totalIterCount++;
                if (!prefilteredReachAndSelection && !module.canReachIterationPosition(pos)) {
                    module.onIterationOutsideReach(pos);
                    continue;
                }
                if (module.isSchematicBlockHandler() && !module.isSchematicBlock(pos)) {
                    continue;
                }
                if (!prefilteredReachAndSelection && !module.isInSelectionRange(pos)) {
                    continue;
                }
                if (!prefilteredCooldown && module.isBlockPosOnCooldown(pos)) {
                    foundCandidate = true;
                    module.onIterationDeferred(pos);
                    continue;
                }
                if (exactCandidates || module.canIterationBlockPos(pos)) {
                    foundCandidate = true;
                    if (module.actionBroker.isResourceHeldByOther(
                            me.aleksilassila.litematica.printer.core.action.ResourceLease.MAIN_HAND,
                            module.getId())) {
                        module.onIterationDeferred(pos);
                        interrupt = true;
                        break;
                    }
                    module.beginEffectiveExecution();
                    long diagnosticActionStart = module.timing.start();
                    long actionStart = System.nanoTime();
                    try {
                        module.executeIteration(pos, skip);
                    } finally {
                        if (module.consumedEffectiveExecution()) {
                            actionExecutionNanos += Math.max(0L, System.nanoTime() - actionStart);
                        }
                        module.timing.finish(module.getId(), Stage.ACTION_EXECUTION, diagnosticActionStart);
                    }
                    boolean consumed = module.consumedEffectiveExecution();
                    if (skip.get() || maxEffectiveExec > 0 && consumed && ++effectiveExecCount >= maxEffectiveExec) {
                        interrupt = true;
                    }
                    if (consumed) didWork = true;
                }
                if (interrupt) break;
            }
            boolean scanPaused = positions instanceof ScanCandidateIterable source
                    && source.availability() == ScanAvailability.PAUSED;
            if (scanPaused) {
                interrupt = true;
            }
            boolean completedPass = module.scanEngine.metricsFor(module.getId()).completedPasses() > completedPassesBefore
                    || positions instanceof ScanCandidateIterable source
                    && source.availability() == ScanAvailability.COMPLETE;
            module.stopIteration(interrupt, workSlice, actionExecutionNanos);
            return new FeatureModuleBase.IterationOutcome(interrupt, didWork, foundCandidate, completedPass, scanPaused);
        } finally {
            workSlice.finish(actionExecutionNanos + module.additionalIterationActionNanos());
        }
    }
}
