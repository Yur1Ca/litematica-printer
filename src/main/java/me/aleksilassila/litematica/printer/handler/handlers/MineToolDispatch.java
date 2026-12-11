package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.feature.mine.MinePlanner;
import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

/** Revalidates queued targets before selecting a tool or continuing a survival destroy step. */
final class MineToolDispatch {
    private record ToolPreparationKey(BlockState state, Item bestToolItem, Item heldItem,
                                      net.minecraft.core.component.DataComponentPatch heldComponents, int heldCount) { }

    private MineToolDispatch() {}

    static Iterator<MineBreakExecutor.Target> refreshCandidateTargets(MineHandler mine, @Nullable ScanWorkSlice work, long actionNanos) {
        // New coordinates already paid the runner's candidate quota. For a retained batch,
        // reserve its first live recheck before copying or sorting anything.
        if (mine.resumingMineBatch && work != null && !work.tryAdvance()) return java.util.Collections.emptyIterator();
        var positions = mine.candidates.snapshot();
        positions.sort(mine.scanEngine().targetComparator(MineHandler.NAME));
        mine.analyzer.beginBatch();
        return IntStream.range(0, positions.size())
                .takeWhile(index -> index == 0 || work == null
                        || !work.isTimeExceeded(actionNanos + mine.actionNanos())
                        && (!mine.resumingMineBatch || work.tryAdvance()))
                .mapToObj(index -> refreshCandidate(mine, positions.get(index)))
                .filter(java.util.Objects::nonNull).iterator();
    }

    static @Nullable MineBreakExecutor.Target refreshCandidate(MineHandler mine, BlockPos queuedPos) {
        BlockPos pos = queuedPos;
        BlockState state = mine.inSelection(pos) ? getMineCandidateState(mine, pos, true) : null;
        if (state != null && Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()) {
            // Keep discovery near the player and remove reachable falling blocks before their support.
            for (BlockPos above = pos.above(); ; above = above.above()) {
                BlockState upper = mine.level().getBlockState(above);
                if (!(upper.getBlock() instanceof FallingBlock) || !mine.inSelection(above)
                        || !isMineStateAllowed(mine, above, upper, true)) break;
                if (!canInspectMineTarget(mine, above)) {
                    mine.candidates.remove(queuedPos);
                    mine.scanEngine().reoffer(MineHandler.NAME, queuedPos);
                    return null;
                }
                pos = above;
                state = upper;
            }
        }
        MineBreakExecutor.Target target = state == null ? null : mine.analyzer.analyze(pos, state, queuedPos);
        if (target == null) mine.candidates.remove(queuedPos);
        return target;
    }

    static void continueActiveMineTarget(MineHandler mine) {
        BlockPos pos = mine.activeMinePos;
        if (pos == null || mine.actionBroker().isResourceHeldByOther(ResourceLease.MAIN_HAND, MineHandler.DESTROY_HAND_OWNER)) {
            return;
        }
        if (!canContinueActiveMineTarget(mine, pos)) {
            // The server may clear the block between calls, so the controller never returns COMPLETED.
            if (mine.destroyHandReserved && mine.level().getBlockState(pos).isAir()) mine.madeMiningProgress = true;
            // Cancel only this Mine target; another caller may now own the native session.
            if (mine.gameMode() instanceof MiningInteractionPort port
                    && port.isDestroying() && pos.equals(port.destroyPos())) {
                mine.gameMode().stopDestroyBlock();
            }
            setActiveMineTarget(mine, null);
            removeCandidate(mine, pos);
            mine.toolSession.reset();
            return;
        }
        if (!mine.destroyHandReserved) setActiveMineTarget(mine, pos);
        BlockBreakResult result = InteractionUtils.getRuntime().continueDestroyBlockForMine(pos, Direction.DOWN, true);
        accountMineDispatch(mine, result);
        MineResultReporter.record(pos, result);
        boolean waiting = result == BlockBreakResult.IN_PROGRESS
                || result == BlockBreakResult.COMPLETED_WAIT && mine.destroyHandReserved;
        setActiveMineTarget(mine, waiting ? pos : null);
        if (result != BlockBreakResult.IN_PROGRESS) {
            if (result != BlockBreakResult.BLOCKED) mine.setBlockPosCooldown(pos, ConfigUtils.getBreakCooldown());
        }
    }

    static void setActiveMineTarget(MineHandler mine, @Nullable BlockPos pos) {
        mine.activeMinePos = pos;
        // A tool switch does not begin a hold. After STOP, keep an existing hold for the block confirmation.
        boolean holding = pos != null && (ConfigUtils.isMultiMode() || Configs.Mine.MINE_TRENCH_MODE.getBooleanValue())
                && (mine.gameMode() instanceof MiningInteractionPort port && port.isDestroying() && pos.equals(port.destroyPos())
                    || mine.destroyHandReserved && InteractionUtils.getRuntime().isPendingDelayedDestroy(pos));
        if (holding && !mine.destroyHandReserved) {
            mine.destroyHandReserved = mine.actionBroker().tryAcquire(MineHandler.DESTROY_HAND_OWNER, EnumSet.of(ResourceLease.MAIN_HAND), 0L);
        } else if (!holding && mine.destroyHandReserved) {
            mine.actionBroker().releaseOwner(MineHandler.DESTROY_HAND_OWNER);
            mine.destroyHandReserved = false;
        }
    }

    private static boolean canContinueActiveMineTarget(MineHandler mine, BlockPos pos) {
        if (pos == null) return false;
        BlockState state = mine.level().getBlockState(pos);
        boolean inRange = mine.inSelection(pos) ? mine.canReach(pos)
                : Configs.Mine.MINE_TRENCH_MODE.getBooleanValue() && TrenchDiscovery.isTrenchBreakTarget(mine, pos, state)
                        && TrenchDiscovery.isWithinTrenchScope(mine, pos) && mine.canReachTrenchTarget(pos);
        return inRange && InteractionUtils.canBreakBlock(pos) && mine.mineRestriction(state);
    }

    static @Nullable BlockState getMineCandidateState(MineHandler mine, BlockPos pos, boolean checkReach) {
        if (pos == null || mine.level() == null || mine.player() == null || mine.gameMode() == null) {
            return null;
        }

        if (!canInspectMineTarget(mine, pos)) return null;
        BlockState state = mine.level().getBlockState(pos);
        return isMineStateAllowed(mine, pos, state, checkReach) ? state : null;
    }

    static boolean canInspectMineTarget(MineHandler mine, BlockPos pos) {
        var interactions = InteractionUtils.getRuntime();
        return MinePlanner.canInspect(interactions.isRecentlyBroken(pos), interactions.isPendingDelayedDestroy(pos));
    }

    private static boolean isMineStateAllowed(MineHandler mine, BlockPos pos, BlockState state, boolean checkReach) {
        if (!MinePlanner.isSolidTarget(state)) return false;
        boolean checkHardness = Configs.Break.BREAK_CHECK_HARDNESS.getBooleanValue();
        if (!MinePlanner.hardnessAllowed(checkHardness, checkHardness ? state.getDestroySpeed(mine.level(), pos) : 0.0F)) {
            return false;
        }

        return MinePlanner.allowed(!checkReach || mine.canReach(pos),
                () -> !mine.player().blockActionRestricted(mine.level(), pos, mine.gameMode().getPlayerMode()),
                () -> mine.mineRestriction(state));
    }

    static void executeToolSession(MineHandler mine, @Nullable ScanWorkSlice work, long actionNanos) {
        var orderedCandidates = refreshCandidateTargets(mine, work, actionNanos);
        if (!orderedCandidates.hasNext()) return;
        MineBreakExecutor.Target firstTarget = orderedCandidates.next();
        List<BlockPos> blocked = null;
        Set<ToolPreparationKey> failedPreparations = null;
        BlockBreakResult result;
        while (true) {
            mine.toolSession.startSession(firstTarget);
            var hand = mine.player().getMainHandItem();
            ToolPreparationKey preparation = new ToolPreparationKey(firstTarget.state(), firstTarget.bestToolItem(),
                    hand.getItem(), hand.getComponentsPatch(), hand.getCount());
            boolean alreadyFailed = failedPreparations != null && failedPreparations.contains(preparation);
            if (!alreadyFailed && mine.toolSession.ensureHandToolProtected(mine.player(), firstTarget)) {
                result = executeSessionTarget(mine, firstTarget, !mine.analyzer.isCurrentToolEffective(firstTarget));
                if (result != BlockBreakResult.BLOCKED) break;
            }
            if (!alreadyFailed) {
                if (failedPreparations == null) failedPreparations = new HashSet<>();
                failedPreparations.add(preparation);
            }
            if (blocked == null) blocked = new ArrayList<>();
            blocked.add(firstTarget.queuedPos());
            // Keep a durability-blocked target at its rank for the next pass, while allowing
            // a later target to prepare a different safe tool through the same guard.
            if (!orderedCandidates.hasNext()) {
                // This action batch cannot use the hand. Leave its positive scan facts and
                // source cursor intact so later source slices can discover a safe tool target.
                // Inventory wakeup or repair may offer these coordinates again at their rank.
                // A work limit may leave uninspected ranks in this queue.
                blocked.forEach(mine.candidates::remove);
                return;
            }
            firstTarget = orderedCandidates.next();
        }
        // Batch dispatch: the per-tick budget lives on the session (BREAK_BLOCKS_PER_TICK,
        // 0 = unlimited). The controller has no per-call fast budget — delta>=0.7 blocks always
        // take the same-tick START+STOP path, throttled only by the session budget and the
        // durability guard.
        MineBreakExecutor.Target previousTarget = firstTarget;
        while (!mine.toolSession.shouldStop(result, mine.activeMinePos != null)) {
            MineBreakExecutor.Target queuedTarget = nextTrenchColumnTarget(mine, previousTarget, result, work, actionNanos);
            if (queuedTarget == null) {
                if (!orderedCandidates.hasNext()) break;
                queuedTarget = orderedCandidates.next();
            }
            boolean switchTool = !mine.toolSession.matchesSessionTool(mine.analyzer, queuedTarget)
                    || !mine.analyzer.isCurrentToolEffective(queuedTarget);
            if (!mine.toolSession.ensureHandToolProtected(mine.player(), queuedTarget)) {
                break;
            }
            // Prepare the next construction rank now; the controller retains any switch wait.
            if (switchTool) mine.toolSession.startSession(queuedTarget);
            result = executeSessionTarget(mine, queuedTarget, switchTool);
            previousTarget = queuedTarget;
        }
    }

    private static @Nullable MineBreakExecutor.Target nextTrenchColumnTarget(MineHandler mine, MineBreakExecutor.Target previous, BlockBreakResult result,
                                                            @Nullable ScanWorkSlice work, long actionNanos) {
        if (result != BlockBreakResult.COMPLETED || previous.pos().equals(previous.queuedPos())
                || !mine.level().getBlockState(previous.pos()).isAir()) return null;
        if (work != null && (work.isTimeExceeded(actionNanos + mine.actionNanos())
                || !work.tryAdvance())) return null;

        // The cleared block was reached through this column, so only recheck its immediate support.
        BlockPos pos = previous.pos().below();
        BlockState state = mine.inSelection(pos) ? getMineCandidateState(mine, pos, true) : null;
        return state == null ? null : mine.analyzer.analyze(pos, state, previous.queuedPos());
    }

    private static BlockBreakResult executeSessionTarget(MineHandler mine, MineBreakExecutor.Target target, boolean allowToolSwitch) {
        boolean switchForRecovery = mine.player() != null
                && target.shouldSwitchToRecoveryTool(mine.player().getMainHandItem());
        BlockBreakResult result = executeMineTarget(mine, target, allowToolSwitch || switchForRecovery);
        if (result == BlockBreakResult.BLOCKED) {
            MineResultReporter.record(target.pos(), result);
            return result;
        }
        if (result != BlockBreakResult.FAILED) {
            mine.setBlockPosCooldown(target.pos(), ConfigUtils.getBreakCooldown());
        }
        accountMineDispatch(mine, result);
        MineResultReporter.record(target.pos(), result);
        if (result != BlockBreakResult.IN_PROGRESS) {
            removeCandidate(mine, target.pos());
        }
        return result;
    }

    static void accountMineDispatch(MineHandler mine, BlockBreakResult result) {
        // A break resumed after switching tools shares the budget of the current tick.
        if (result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT) {
            mine.toolSession.consumeInstantBudget();
            mine.madeMiningProgress = true;
        }
    }

    private static BlockBreakResult executeMineTarget(MineHandler mine, MineBreakExecutor.Target target, boolean allowToolSwitch) {
        long actionStart = System.nanoTime();
        BlockBreakResult result;
        try {
            result = InteractionUtils.getRuntime().continueDestroyBlockForMine(target.pos(), Direction.DOWN, allowToolSwitch);
        } finally {
            mine.recordActionTime(System.nanoTime() - actionStart);
        }
        if (result == BlockBreakResult.IN_PROGRESS) {
            setActiveMineTarget(mine, target.pos());
        }
        return result;
    }

    private static void removeCandidate(MineHandler mine, BlockPos pos) {
        if (pos == null) {
            return;
        }
        mine.candidates.remove(pos);
    }
}
