package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Merges active tasks and scan candidates, then checks the live schematic before dispatch. */
final class PrintIterationTargets {
    private static final int MAX_PREVIEW_CHECKS = 16;

    private PrintIterationTargets() {}

    static Iterable<BlockPos> getIterationPositions(PrintHandler print, PrinterBox playerInteractionBox) {
        print.placementExecutor.beginIteration();
        print.iterationBox = playerInteractionBox;
        WorldSchematic schematic = print.litematica().schematicWorld();
        List<PrinterBox> sourceBoxes = print.scanSources(playerInteractionBox);
        List<BlockPos> released = print.printTasks.retainWithin(sourceBoxes, print::hasInFlightWorkflowOwnership);
        String owner = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() ? "print_sorted" : PrintHandler.NAME;
        for (BlockPos pos : released) print.scanEngine().reoffer(owner, pos);
        print.targets.retainWithin(sourceBoxes, print.reachFilter().and(print.selectionFilter()));
        List<BlockPos> runnableTasks = print.printTasks.readyTargetPositions();
        BlockPos miningPos = print.activeWaterMiningPos();
        BlockPos continuation = schematic == null || print.player() == null
                || miningPos != null || print.player().containerMenu != print.player().inventoryMenu
                ? null : print.hudStats().findUnscheduledContinuation((pos, goal) ->
                    print.canReach(pos) && print.inSelection(pos) && print.inSchematic(pos)
                            && sourceBoxes.stream().anyMatch(box -> box.contains(pos))
                            && !print.printTasks.isActiveTaskPos(pos)
                            && schematic.getBlockState(pos) == goal
                            && print.hudStats().matchesUnscheduledContinuation(pos, print.level().getBlockState(pos)));
        ScanCandidateIterable ready = print.targets.readyOrdinaryTargets(print.level().getGameTime(), continuation,
                continuation != null && print.inventorySwitchGuard.printInventory().isConflicted(),
                pos -> {
                    // The iterator offers this position only once. Keep its priority for
                    // the next iteration if an existing resource fence prevents dispatch.
                    if (!print.inventorySwitchGuard.printInventory().isConflicted()
                            && !print.actionBroker().isResourceHeldByOther(ResourceLease.MAIN_HAND, print.getId())) {
                        print.hudStats().consumeContinuationPriority(pos);
                    }
                });
        boolean hasReady = ready.availability() == ScanAvailability.READY;
        Iterable<BlockPos> normalPositions;
        if (hasReady && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) {
            // A newly arrived device can interrupt a still-ready round. Only a drained round opens the cold tail.
            normalPositions = ScanCandidateIterable.thenBuffered(ready, () -> ready.availability() == ScanAvailability.READY
                    ? List.of() : getNormalIterationPositions(print, playerInteractionBox, schematic));
        } else {
            Iterable<BlockPos> source = getNormalIterationPositions(print, playerInteractionBox, schematic);
            normalPositions = hasReady ? ScanCandidateIterable.prepend(ready, source)
                    : print.targets.mergeOrdinaryTargets(source, print.level().getGameTime());
        }
        if (runnableTasks.isEmpty() && miningPos == null) return normalPositions;
        List<BlockPos> priority = new ArrayList<>();
        if (miningPos != null) priority.add(miningPos);
        priority.addAll(runnableTasks);
        return ScanCandidateIterable.prepend(priority, normalPositions);
    }

    static BlockPos peekQueuedIterationTarget(PrintHandler print) {
        WorldSchematic schematic = print.litematica().schematicWorld();
        if (schematic == null) return null;
        long now = print.level().getGameTime();
        long dirty = print.scanEngine().dirtyVersion();
        long source = print.scanEngine().printSourceRevision();
        if (print.previewChecks == null || print.previewChecks.tick() != now || print.previewChecks.dirtyVersion() != dirty
                || print.previewChecks.sourceRevision() != source || print.previewChecks.schematic() != schematic) {
            print.previewChecks = new PrintHandler.PreviewChecks(schematic, now, dirty, source, new HashMap<>());
        }
        BlockPos active = print.activeWaterMiningPos();
        if (active != null) return isUnfinishedPreview(print, active) ? active : null;
        Set<BlockPos> skipped = new HashSet<>();
        for (BlockPos pos : print.printTasks.readyTargetPositions()) {
            if (isUnfinishedPreview(print, pos)) return pos;
            skipped.add(pos);
            if (skipped.size() == MAX_PREVIEW_CHECKS) return null;
        }
        // Rank from queue metadata first. A moving material group may contain thousands
        // of positions; only the shortlisted heads should cause a live world lookup.
        Predicate<BlockPos> unseen = pos -> !skipped.contains(pos);
        while (skipped.size() < MAX_PREVIEW_CHECKS) {
            BlockPos next = print.targets.peekReadyTarget(now, unseen);
            if (next == null) break;
            if (!print.printTasks.isActiveTaskPos(next) && !print.targets.isWaitingForRecheck(next)
                    && isUnfinishedPreview(print, next)) return next;
            skipped.add(next);
        }
        return null;
    }

    private static boolean isUnfinishedPreview(PrintHandler print, BlockPos pos) {
        if (!PrintPlanner.canInspect(print.hudStats().isPrintPlacementPending(pos),
                InteractionUtils.getRuntime().isRecentlyBroken(pos), print.printTasks.isActiveTaskPos(pos))
                || !print.acceptsPreview(pos)) return false;
        var checked = print.previewChecks.unfinished();
        Boolean known = checked.get(pos);
        if (known != null) return known;
        if (checked.size() >= MAX_PREVIEW_CHECKS) return false;
        BlockState required = print.previewChecks.schematic().getBlockState(pos);
        BlockState current = print.level().getBlockState(pos);
        boolean unfinished = (!required.isAir() || Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue())
                && !print.shouldSkipRequiredState(required)
                && !BlockMatchResult.matchesPlacement(required, current)
                && !(required.getBlock() instanceof PistonBaseBlock && current.is(required.getBlock())
                    && required.getValue(PistonBaseBlock.FACING) == current.getValue(PistonBaseBlock.FACING));
        checked.put(pos.immutable(), unfinished);
        return unfinished;
    }

    static void stopIteration(PrintHandler print, boolean interrupt) {
        PrinterBox box = print.iterationBox;
        print.iterationBox = null;
        if (box == null || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()
                || print.level() == null || print.player() == null) return;
        WorldSchematic schematic = print.litematica().schematicWorld();
        if (schematic == null) return;
        List<PrinterBox> sourceBoxes = print.scanSources(box);
        if (!sourceBoxes.isEmpty()) {
            print.targets.replenishSortedPositions(sourceBoxes, print.level(), schematic,
                    print.player(), print.scanLimit());
        }
    }

    private static Iterable<BlockPos> getNormalIterationPositions(PrintHandler print,
            PrinterBox playerInteractionBox,
            @Nullable WorldSchematic schematic
    ) {
        if (!Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) {
            print.targets.clearSorted();
            return print.filteredPositions(
                    playerInteractionBox, ScanIntent.PRINT, print.targets::acceptScanCandidate);
        }
        if (schematic == null || print.player() == null) {
            print.targets.clearSorted();
            return playerInteractionBox;
        }
        List<PrinterBox> scanSourceBoxes = print.scanSources(playerInteractionBox);
        if (scanSourceBoxes.isEmpty()) {
            print.targets.clearSorted();
            return List.of();
        }
        return print.targets.sortedPositions(scanSourceBoxes, print.level(), schematic, print.player(), print.scanLimit());
    }

    static boolean canIterationBlockPos(PrintHandler print, BlockPos blockPos) {
        print.targets.removeRetry(blockPos);
        print.action = null;
        print.printTaskAction = null;
        print.ctx = null;
        BlockPos miningPos = print.activeWaterMiningPos();
        if (miningPos != null && !miningPos.equals(blockPos)) {
            // A slow ice break owns vanilla's single mining slot and its held item until
            // it finishes. Another workflow or placement would reset that progress.
            print.onIterationDeferred(blockPos);
            return false;
        }
        WorldSchematic schematic = print.litematica().schematicWorld();
        if (schematic == null) return false;
        if (!PrintPlanner.canInspect(print.hudStats().isPrintPlacementPending(blockPos),
                InteractionUtils.getRuntime().isRecentlyBroken(blockPos), print.printTasks.isActiveTaskPos(blockPos))) {
            print.onIterationDeferred(blockPos);
            return false;
        }
        print.ctx = new SchematicBlockContext(print.mc(), print.level(), schematic, blockPos,
                pos -> ConfigUtils.isEnable() && ConfigUtils.isPrintMode()
                        && print.canReach(pos) && print.inSelection(pos) && print.inSchematic(pos));
        if (print.ctx.requiredState.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                && print.fallingPlacements.blocks(
                        blockPos,
                        print.level().getGameTime(),
                        Configs.Placement.FALLING_CHECK.getBooleanValue(),
                        (pendingPos, expectedState) -> print.level().getBlockState(pendingPos).equals(expectedState)
                )) {
            print.targets.deferUntil(blockPos, print.level().getGameTime() + 4L);
            return false;
        }
        if (print.shouldSkipRequiredState(print.ctx.requiredState)) {
            return false;
        }
        PrintTaskBuildResult taskResult = print.printTasks.buildAction(print.ctx);
        if (taskResult.handled()) {
            if (!taskResult.hasAction()) {
                return false;
            }
            print.action = taskResult.action();
            print.printTaskAction = taskResult.actionHandle();
            return true;
        }
        Optional<Action> action = print.guides.buildAction(print.ctx, print.ctx.repairAllowed);
        if (action.isEmpty()) {
            if (!BlockMatchResult.matchesPlacement(print.ctx.requiredState, print.ctx.currentState)) {
                print.targets.deferUntil(blockPos, print.level().getGameTime() + 4L);
                print.hudStats().recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            }
            return false;
        }
        print.action = action.get();
        print.printTaskAction = print.printTasks.createActionHandle(print.ctx, print.action);
        return true;
    }
}
