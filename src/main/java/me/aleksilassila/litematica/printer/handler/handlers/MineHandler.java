package me.aleksilassila.litematica.printer.handler.handlers;

import com.google.common.collect.Iterables;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.quickshulker.CarriedShulkerStock;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.feature.mine.MinePlanner;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.TickContext;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.RegistryFilterResolver;
import me.aleksilassila.litematica.printer.integration.tweakeroo.TweakerooAdapter;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.IntStream;


public class MineHandler extends FeatureModuleBase {
    public static final String NAME = "mine";
    private static final String DESTROY_HAND_OWNER = "mine_destroy";
    private final MineBreakExecutor analyzer;
    private final TweakerooAdapter tweakeroo;
    private final MineToolSession toolSession;
    private final MineCandidateQueue candidates = new MineCandidateQueue();
    private final TrenchFillState trenchFill = new TrenchFillState();
    private final CarriedShulkerStock trenchBoxes = new CarriedShulkerStock();
    private List<String> trenchFillFilters;
    private Item[] trenchFillItems = new Item[0];
    private boolean trenchFillStopped;
    private long lastTrenchMineTick = Long.MIN_VALUE;
    private boolean waitingForMineInterval;
    private boolean madeMiningProgress;
    private boolean resumingMineBatch;
    @Nullable private Integer observedEligibilityConfigHash;
    @Nullable
    private BlockPos activeMinePos;
    private boolean destroyHandReserved;
    private boolean releasedDestroyHandThisTick;

    public MineHandler(PrinterRuntime runtime) {
        super(runtime, NAME, PrintModeType.MINE, Configs.Core.MINE, Configs.Mine.MINE_SELECTION_TYPE, true);
        this.tweakeroo = runtime.tweakeroo();
        this.toolSession = new MineToolSession(this.tweakeroo);
        this.analyzer = new MineBreakExecutor(runtime.client(), this.tweakeroo);
        runtime.events().subscribe(event -> {
            if (event instanceof RuntimeEvent.BlockUpdated update) {
                BlockPos pos = new BlockPos(update.x(), update.y(), update.z());
                this.trenchFill.onBlockUpdated(pos,
                        this.level != null && this.isFluid(this.level.getBlockState(pos)));
            }
        });
    }

    @Override
    public void tick(TickContext context) {
        this.madeMiningProgress = false;
        if (!ConfigUtils.isEnable() || !ConfigUtils.isMineMode()) {
            this.analyzer.reset();
            this.setActiveMineTarget(null);
            this.toolSession.reset();
            this.trenchFill.clear();
        }
        super.tick(context);
    }

    public boolean madeMiningProgress() { return this.madeMiningProgress; }

    public boolean shouldKeepMiningOnIdleInput() {
        return ConfigUtils.isEnable() && ConfigUtils.isMineMode() && this.activeMinePos != null
                && this.mc != null && this.level != null && this.player != null && this.connection != null
                && this.mc.level == this.level && this.mc.player == this.player
                && this.mc.getConnection() == this.connection && this.mc.gameMode == this.gameMode
                && this.gameMode instanceof MiningInteractionPort port
                && port.isDestroying() && this.activeMinePos.equals(port.destroyPos())
                // Server wear can replace the held stack while this active hold is still valid.
                // Use the same guarded continuation policy as the mining controller.
                && (port.matchesDestroyTarget(this.activeMinePos)
                    || RuntimeAccess.get().toolSwitchService().canContinueReservedBreak(
                            this.activeMinePos, this.level.getBlockState(this.activeMinePos), port.destroyingItem()));
    }

    private boolean mineRestriction(BlockState blockState) {
        if (Configs.Mine.EXCAVATE_LIMITER.getOptionListValue().equals(ExcavateListMode.TWEAKEROO)) {
            return this.tweakeroo.allowsBreak(blockState);
        }
        return this.tweakeroo.allowsConfiguredBreak(blockState);
    }

    @Override
    protected int getTickInterval() {
        // Trench discovery and filling also run between the mining turns.
        return Configs.Mine.MINE_TRENCH_MODE.getBooleanValue() ? 0 : Configs.Break.BREAK_INTERVAL.getIntegerValue();
    }

    @Override
    protected int getMaxEffectiveExecutionsPerTick() {
        return 0;
    }

    @Override
    protected int getScanGuardLimit() {
        return 0;
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        this.resumingMineBatch = !this.candidates.isEmpty();
        if (this.hasTrenchWork()) {
            long now = this.level.getGameTime();
            if (this.canSendTrenchFill(now)) {
                List<BlockPos> fillPositions = this.trenchFill.readyFillTargets(
                        now, pos -> this.isFluid(this.level.getBlockState(pos)), this::canReachTrenchTarget);
                if (!fillPositions.isEmpty()) {
                    return Iterables.concat(
                            () -> fillPositions.stream().takeWhile(pos -> this.canSendTrenchFill(now)).iterator(),
                            () -> this.minePositions(playerInteractionBox).iterator());
                }
            }
        }
        return this.minePositions(playerInteractionBox);
    }

    private Iterable<BlockPos> minePositions(PrinterBox playerInteractionBox) {
        if (this.waitingForMineInterval) return List.of();
        if (this.hasTrenchWork() && this.trenchFill.hasBreakTargets()) {
            List<BlockPos> breakTargets = this.trenchFill.readyBreakTargets(this.level.getGameTime(),
                    pos -> this.canReachTrenchTarget(pos) && this.canBreakTrenchTarget(pos));
            if (!breakTargets.isEmpty()) {
                return this.candidates.isEmpty()
                        ? Iterables.concat(breakTargets, () -> this.getMineScanPositions(playerInteractionBox).iterator())
                        : breakTargets;
            }
        }
        return this.candidates.isEmpty() ? this.getMineScanPositions(playerInteractionBox) : List.of();
    }

    @Override
    protected List<PrinterBox> getScanSourceBoxes(PrinterBox interactionBox) {
        // Include the selection cell touching a reachable trench wall or floor in every scan phase.
        if (interactionBox != null && Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()) {
            return super.getScanSourceBoxes(interactionBox.expand(1));
        }
        return super.getScanSourceBoxes(interactionBox);
    }

    private Iterable<BlockPos> getMineScanPositions(PrinterBox playerInteractionBox) {
        List<PrinterBox> scanSourceBoxes = this.getScanSourceBoxes(playerInteractionBox);
        if (scanSourceBoxes.isEmpty()) {
            return List.of();
        }
        Predicate<BlockPos> selectionPredicate = this.createSelectionRangePredicate();
        Predicate<BlockPos> reachPredicate = this.createScanReachPredicate();
        
        return this.scanEngine.iterable(
                NAME,
                scanSourceBoxes,
                this.level,
                this.litematica.schematicWorld(),
                this.player,
                this.getScanGuardLimit(),
                ScanIntent.MINE,
                pos -> this.getMineCandidateState(pos, false) != null,
                pos -> reachPredicate.test(pos) && selectionPredicate.test(pos)
        );
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        if (this.activeMinePos != null) return this.activeMinePos;
        if (this.hasTrenchWork()) {
            BlockPos trench = this.trenchFill.peekPriorityTarget(this.level.getGameTime(),
                    pos -> this.canReachTrenchTarget(pos) && (!this.trenchFill.hasBreakTarget(pos)
                            || this.canBreakTrenchTarget(pos)));
            if (trench != null) return trench;
        }
        BlockPos next = null;
        var order = this.scanEngine.targetComparator(NAME);
        for (BlockPos pos : this.candidates.snapshot()) {
            if (next == null || order.compare(pos, next) < 0) next = pos;
        }
        return next;
    }

    @Override protected boolean isPreviewPositionAllowed(BlockPos pos) {
        return super.isPreviewPositionAllowed(pos) || this.hasTrenchWork()
                && this.trenchFill.retains(pos) && this.isWithinTrenchScope(pos) && this.canReachTrenchTarget(pos);
    }

    @Override
    protected void preprocess() {
        int eligibilityConfigHash = this.getEligibilityConfigHash();
        if (this.observedEligibilityConfigHash != null
                && this.observedEligibilityConfigHash != eligibilityConfigHash) {
            this.scanEngine.resetOwner(NAME);
            this.requestFullScan();
        }
        this.observedEligibilityConfigHash = eligibilityConfigHash;
        long now = this.level.getGameTime();
        this.trenchFillStopped = false;
        this.waitingForMineInterval = !this.beginMineTurn(now);
        this.toolSession.beginTick();
        if (!this.waitingForMineInterval) this.candidates.removeIf(pos -> !this.isInSelectionRange(pos));
        this.trenchFill.beginTick(now);
        this.refreshTrenchFillTargets();
        boolean hadDestroyHand = this.destroyHandReserved;
        this.continueActiveMineTarget();
        this.releasedDestroyHandThisTick = hadDestroyHand && !this.destroyHandReserved;
    }

    private boolean beginMineTurn(long now) {
        if (!Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()) {
            this.lastTrenchMineTick = Long.MIN_VALUE;
            return true;
        }
        int interval = Configs.Break.BREAK_INTERVAL.getIntegerValue();
        if (this.lastTrenchMineTick != Long.MIN_VALUE && now - this.lastTrenchMineTick < interval) return false;
        this.lastTrenchMineTick = now;
        return true;
    }

    private int getEligibilityConfigHash() {
        int result = Configs.Mine.EXCAVATE_LIMITER.getOptionListValue().hashCode();
        result = 31 * result + Configs.Mine.EXCAVATE_LIMIT.getOptionListValue().hashCode();
        result = 31 * result + Configs.Mine.EXCAVATE_BLACKLIST.getStrings().hashCode();
        result = 31 * result + Configs.Mine.EXCAVATE_WHITELIST.getStrings().hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Break.BREAK_CHECK_HARDNESS.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Break.BREAK_AUTO_TOOL.getBooleanValue());
        result = 31 * result + Boolean.hashCode(this.tweakeroo.isToolSwitchEnabled());
        result = 31 * result + Boolean.hashCode(this.tweakeroo.isDurabilityGuardActive());
        if (this.tweakeroo.isLoaded()
                && Configs.Mine.EXCAVATE_LIMITER.getOptionListValue() == ExcavateListMode.TWEAKEROO) {
            result = 31 * result + this.tweakeroo.breakRestrictionConfigHash();
        }
        return result;
    }

    @Override
    protected boolean hasRunnableIterationWork() {
        return !this.candidates.isEmpty() || this.hasTrenchWork();
    }

    @Override
    protected boolean hasWaitingIterationWork() {
        return this.activeMinePos != null || this.hasTrenchWork();
    }

    @Override
    protected void onRuntimeReset() {
        this.scanEngine.resetOwner("trench");
        this.candidates.clear();
        this.setActiveMineTarget(null);
        this.releasedDestroyHandThisTick = false;
        this.trenchFill.clear();
        this.trenchFillFilters = null;
        this.trenchFillItems = new Item[0];
        this.trenchFillStopped = false;
        this.lastTrenchMineTick = Long.MIN_VALUE;
        this.waitingForMineInterval = false;
        this.madeMiningProgress = false;
        this.observedEligibilityConfigHash = null;
        this.analyzer.reset();
        this.toolSession.reset();
    }

    @Override
    protected void onInventoryAvailabilityChanged() {
        super.onInventoryAvailabilityChanged();
        this.scanEngine.resetOwner("trench");
        this.trenchFill.onInventoryAvailable();
    }

    @Override
    protected boolean canIterate() {
        return !this.releasedDestroyHandThisTick && this.activeMinePos == null
                && !InteractionUtils.getRuntime().hasActiveDestroyTarget();
    }

    @Override
    protected boolean iterationPositionsPrefilterReachAndSelection() {
        return true;
    }

    @Override
    protected boolean iterationPositionsPrefilterCooldown() {
        return false;
    }

    @Override
    protected boolean iterationPositionsAreExactCandidates() {
        return true;
    }

    @Override
    public boolean canIterationBlockPos(BlockPos pos) {
        if (this.hasTrenchWork() && this.trenchFill.hasFillTarget(pos)) {
            return this.level != null
                    && this.trenchFill.canAttempt(pos, this.level.getGameTime())
                    && this.isFluid(this.level.getBlockState(pos));
        }
        if (this.hasTrenchWork() && this.trenchFill.hasBreakTarget(pos)) {
            return this.level != null && this.trenchFill.canAttempt(pos, this.level.getGameTime())
                    && this.isTrenchBreakTarget(pos, this.level.getBlockState(pos));
        }
        return this.getMineCandidateState(pos, true) != null;
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (this.hasTrenchWork() && this.trenchFill.hasFillTarget(blockPos)) {
            this.executeTrenchFill(blockPos, skipIteration);
            if (skipIteration.get()) {
                this.trenchFillStopped = true;
                skipIteration.set(this.trenchHandBusy());
            }
            return;
        }
        if (this.hasTrenchWork() && this.trenchFill.hasBreakTarget(blockPos)) {
            this.executeTrenchBreak(blockPos, skipIteration);
            return;
        }
        this.candidates.add(blockPos);
        this.setIterationConsumedEffectiveExecution(false);
    }

    @Override
    protected void stopIteration(boolean interrupt) {
        this.stopIteration(interrupt, null, 0L);
    }

    @Override
    protected void stopIteration(boolean interrupt, @Nullable ScanWorkSlice work, long actionNanos) {
        if (this.waitingForMineInterval || this.activeMinePos != null || this.candidates.isEmpty()
                || !this.toolSession.hasInstantBudget() || this.actionBroker.isResourceHeld(ResourceLease.MAIN_HAND)
                || this.trenchFillStopped && this.trenchHandBusy()) {
            return;
        }
        this.executeToolSession(work, actionNanos);
    }

    private Iterator<MineBreakExecutor.Target> refreshCandidateTargets(@Nullable ScanWorkSlice work, long actionNanos) {
        // New coordinates already paid the runner's candidate quota. For a retained batch,
        // reserve its first live recheck before copying or sorting anything.
        if (this.resumingMineBatch && work != null && !work.tryAdvance()) return java.util.Collections.emptyIterator();
        var positions = this.candidates.snapshot();
        positions.sort(this.scanEngine.targetComparator(NAME));
        this.analyzer.beginBatch();
        return IntStream.range(0, positions.size())
                .takeWhile(index -> index == 0 || work == null
                        || !work.isTimeExceeded(actionNanos + this.additionalIterationActionNanos())
                        && (!this.resumingMineBatch || work.tryAdvance()))
                .mapToObj(index -> this.refreshCandidate(positions.get(index)))
                .filter(java.util.Objects::nonNull).iterator();
    }

    @Nullable
    private MineBreakExecutor.Target refreshCandidate(BlockPos queuedPos) {
        BlockPos pos = queuedPos;
        BlockState state = this.isInSelectionRange(pos) ? this.getMineCandidateState(pos, true) : null;
        if (state != null && Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()) {
            // Keep discovery near the player and remove reachable falling blocks before their support.
            for (BlockPos above = pos.above(); ; above = above.above()) {
                BlockState upper = this.level.getBlockState(above);
                if (!(upper.getBlock() instanceof FallingBlock) || !this.isInSelectionRange(above)
                        || !this.isMineStateAllowed(above, upper, true)) break;
                if (!this.canInspectMineTarget(above)) {
                    this.candidates.remove(queuedPos);
                    this.scanEngine.reoffer(NAME, queuedPos);
                    return null;
                }
                pos = above;
                state = upper;
            }
        }
        MineBreakExecutor.Target target = state == null ? null : this.analyzer.analyze(pos, state, queuedPos);
        if (target == null) this.candidates.remove(queuedPos);
        return target;
    }

    private void continueActiveMineTarget() {
        BlockPos pos = this.activeMinePos;
        if (pos == null || this.actionBroker.isResourceHeldByOther(ResourceLease.MAIN_HAND, DESTROY_HAND_OWNER)) {
            return;
        }
        if (!this.canContinueActiveMineTarget(pos)) {
            // The server may clear the block between calls, so the controller never returns COMPLETED.
            if (this.destroyHandReserved && this.level.getBlockState(pos).isAir()) this.madeMiningProgress = true;
            // Cancel only this Mine target; another caller may now own the native session.
            if (this.gameMode instanceof MiningInteractionPort port
                    && port.isDestroying() && pos.equals(port.destroyPos())) {
                this.gameMode.stopDestroyBlock();
            }
            this.setActiveMineTarget(null);
            this.removeCandidate(pos);
            this.toolSession.reset();
            return;
        }
        if (!this.destroyHandReserved) this.setActiveMineTarget(pos);
        BlockBreakResult result = InteractionUtils.getRuntime().continueDestroyBlockForMine(pos, Direction.DOWN, true);
        this.accountMineDispatch(result);
        MineResultReporter.record(pos, result);
        boolean waiting = result == BlockBreakResult.IN_PROGRESS
                || result == BlockBreakResult.COMPLETED_WAIT && this.destroyHandReserved;
        this.setActiveMineTarget(waiting ? pos : null);
        if (result != BlockBreakResult.IN_PROGRESS) {
            if (result != BlockBreakResult.BLOCKED) this.setBlockPosCooldown(pos, ConfigUtils.getBreakCooldown());
        }
    }

    private void setActiveMineTarget(@Nullable BlockPos pos) {
        this.activeMinePos = pos;
        // A tool switch does not begin a hold. After STOP, keep an existing hold for the block confirmation.
        boolean holding = pos != null && (ConfigUtils.isMultiMode() || Configs.Mine.MINE_TRENCH_MODE.getBooleanValue())
                && (this.gameMode instanceof MiningInteractionPort port && port.isDestroying() && pos.equals(port.destroyPos())
                    || this.destroyHandReserved && InteractionUtils.getRuntime().isPendingDelayedDestroy(pos));
        if (holding && !this.destroyHandReserved) {
            this.destroyHandReserved = this.actionBroker.tryAcquire(DESTROY_HAND_OWNER, EnumSet.of(ResourceLease.MAIN_HAND), 0L);
        } else if (!holding && this.destroyHandReserved) {
            this.actionBroker.releaseOwner(DESTROY_HAND_OWNER);
            this.destroyHandReserved = false;
        }
    }

    private boolean canContinueActiveMineTarget(BlockPos pos) {
        if (pos == null) return false;
        BlockState state = this.level.getBlockState(pos);
        boolean inRange = this.isInSelectionRange(pos) ? this.canReachIterationPosition(pos)
                : Configs.Mine.MINE_TRENCH_MODE.getBooleanValue() && this.isTrenchBreakTarget(pos, state)
                        && this.isWithinTrenchScope(pos) && this.canReachTrenchTarget(pos);
        return inRange && InteractionUtils.canBreakBlock(pos) && this.mineRestriction(state);
    }

    @Nullable
    private BlockState getMineCandidateState(BlockPos pos, boolean checkReach) {
        if (pos == null || this.level == null || this.player == null || this.gameMode == null) {
            return null;
        }

        if (!this.canInspectMineTarget(pos)) return null;
        BlockState state = this.level.getBlockState(pos);
        return this.isMineStateAllowed(pos, state, checkReach) ? state : null;
    }

    private boolean canInspectMineTarget(BlockPos pos) {
        var interactions = InteractionUtils.getRuntime();
        return MinePlanner.canInspect(interactions.isRecentlyBroken(pos), interactions.isPendingDelayedDestroy(pos));
    }

    private boolean isMineStateAllowed(BlockPos pos, BlockState state, boolean checkReach) {
        if (!MinePlanner.isSolidTarget(state)) return false;
        boolean checkHardness = Configs.Break.BREAK_CHECK_HARDNESS.getBooleanValue();
        if (!MinePlanner.hardnessAllowed(checkHardness, checkHardness ? state.getDestroySpeed(this.level, pos) : 0.0F)) {
            return false;
        }

        return MinePlanner.allowed(!checkReach || this.canReachIterationPosition(pos),
                () -> !this.player.blockActionRestricted(this.level, pos, this.gameMode.getPlayerMode()),
                () -> mineRestriction(state));
    }

    private void executeToolSession(@Nullable ScanWorkSlice work, long actionNanos) {
        var orderedCandidates = this.refreshCandidateTargets(work, actionNanos);
        if (!orderedCandidates.hasNext()) return;
        MineBreakExecutor.Target firstTarget = orderedCandidates.next();
        List<BlockPos> blocked = null;
        Set<ToolPreparationKey> failedPreparations = null;
        BlockBreakResult result;
        while (true) {
            this.toolSession.startSession(firstTarget);
            var hand = this.player.getMainHandItem();
            ToolPreparationKey preparation = new ToolPreparationKey(firstTarget.state(), firstTarget.bestToolItem(),
                    hand.getItem(), hand.getComponentsPatch(), hand.getCount());
            boolean alreadyFailed = failedPreparations != null && failedPreparations.contains(preparation);
            if (!alreadyFailed && this.toolSession.ensureHandToolProtected(this.player, firstTarget)) {
                result = this.executeSessionTarget(firstTarget, !this.analyzer.isCurrentToolEffective(firstTarget));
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
                blocked.forEach(this.candidates::remove);
                return;
            }
            firstTarget = orderedCandidates.next();
        }
        // Batch dispatch: the per-tick budget lives on the session (BREAK_BLOCKS_PER_TICK,
        // 0 = unlimited). The controller has no per-call fast budget — delta>=0.7 blocks always
        // take the same-tick START+STOP path, throttled only by the session budget and the
        // durability guard.
        MineBreakExecutor.Target previousTarget = firstTarget;
        while (!this.toolSession.shouldStop(result, this.activeMinePos != null)) {
            MineBreakExecutor.Target queuedTarget = this.nextTrenchColumnTarget(previousTarget, result, work, actionNanos);
            if (queuedTarget == null) {
                if (!orderedCandidates.hasNext()) break;
                queuedTarget = orderedCandidates.next();
            }
            boolean switchTool = !this.toolSession.matchesSessionTool(this.analyzer, queuedTarget)
                    || !this.analyzer.isCurrentToolEffective(queuedTarget);
            if (!this.toolSession.ensureHandToolProtected(this.player, queuedTarget)) {
                break;
            }
            // Prepare the next construction rank now; the controller retains any switch wait.
            if (switchTool) this.toolSession.startSession(queuedTarget);
            result = this.executeSessionTarget(queuedTarget, switchTool);
            previousTarget = queuedTarget;
        }
    }

    @Nullable
    private MineBreakExecutor.Target nextTrenchColumnTarget(MineBreakExecutor.Target previous, BlockBreakResult result,
                                                            @Nullable ScanWorkSlice work, long actionNanos) {
        if (result != BlockBreakResult.COMPLETED || previous.pos().equals(previous.queuedPos())
                || !this.level.getBlockState(previous.pos()).isAir()) return null;
        if (work != null && (work.isTimeExceeded(actionNanos + this.additionalIterationActionNanos())
                || !work.tryAdvance())) return null;

        // The cleared block was reached through this column, so only recheck its immediate support.
        BlockPos pos = previous.pos().below();
        BlockState state = this.isInSelectionRange(pos) ? this.getMineCandidateState(pos, true) : null;
        return state == null ? null : this.analyzer.analyze(pos, state, previous.queuedPos());
    }

    private record ToolPreparationKey(BlockState state, Item bestToolItem, Item heldItem,
                                      net.minecraft.core.component.DataComponentPatch heldComponents, int heldCount) { }

    private BlockBreakResult executeSessionTarget(MineBreakExecutor.Target target, boolean allowToolSwitch) {
        boolean switchForRecovery = this.player != null
                && target.shouldSwitchToRecoveryTool(this.player.getMainHandItem());
        BlockBreakResult result = this.executeMineTarget(target, allowToolSwitch || switchForRecovery);
        if (result == BlockBreakResult.BLOCKED) {
            MineResultReporter.record(target.pos(), result);
            return result;
        }
        if (result != BlockBreakResult.FAILED) {
            this.setBlockPosCooldown(target.pos(), ConfigUtils.getBreakCooldown());
        }
        this.accountMineDispatch(result);
        MineResultReporter.record(target.pos(), result);
        if (result != BlockBreakResult.IN_PROGRESS) {
            this.removeCandidate(target.pos());
        }
        return result;
    }

    private void accountMineDispatch(BlockBreakResult result) {
        // A break resumed after switching tools shares the budget of the current tick.
        if (result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT) {
            this.toolSession.consumeInstantBudget();
            this.madeMiningProgress = true;
        }
    }

    private BlockBreakResult executeMineTarget(MineBreakExecutor.Target target, boolean allowToolSwitch) {
        long actionStart = System.nanoTime();
        BlockBreakResult result;
        try {
            result = InteractionUtils.getRuntime().continueDestroyBlockForMine(target.pos(), Direction.DOWN, allowToolSwitch);
        } finally {
            this.recordIterationActionNanos(System.nanoTime() - actionStart);
        }
        if (result == BlockBreakResult.IN_PROGRESS) {
            this.setActiveMineTarget(target.pos());
        }
        return result;
    }

    private void removeCandidate(BlockPos pos) {
        if (pos == null) {
            return;
        }
        this.candidates.remove(pos);
    }

    private boolean hasTrenchWork() {
        return Configs.Mine.MINE_TRENCH_MODE.getBooleanValue() && this.trenchFill.hasWork();
    }

    private void refreshTrenchFillTargets() {
        if (!Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()
                || this.level == null || this.playerInteractionBox == null) {
            this.trenchFill.clear();
            this.scanEngine.resetOwner("trench");
            return;
        }
        PrinterBox interactionBox = this.playerInteractionBox.get();
        if (interactionBox == null) return;
        ScanWorkSlice work = this.scanEngine.openWorkSlice(NAME);
        long discoveryStart = this.timing.start();
        try {
            if (work.isExceeded(0L)) return;
            List<PrinterBox> sourceBoxes = this.getScanSourceBoxes(interactionBox);
            this.trenchFill.refreshScope(sourceBoxes, this.level.getGameTime(),
                    pos -> this.isFluid(this.level.getBlockState(pos)),
                    pos -> this.isTrenchBreakTarget(pos, this.level.getBlockState(pos)));
            Predicate<BlockPos> protectedTarget = pos -> pos.equals(this.activeMinePos);
            long now = this.level.getGameTime();
            int remaining = this.trenchFill.discoveryAllowance(now, this::canReachTrenchTarget, protectedTarget);
            if (remaining == 0 || work.isExceeded(0L)) return;
            Set<BlockPos> discovered = new LinkedHashSet<>();
            Set<BlockPos> breakTargets = new LinkedHashSet<>();
            Iterable<BlockPos> source = this.scanEngine.iterable("trench", trenchSourceBoxes(sourceBoxes),
                    this.level, null, this.player, 0, ScanIntent.TRENCH, pos -> {
                        BlockState state = this.level.getBlockState(pos);
                        if (this.isFluid(state)) discovered.add(pos.immutable());
                        else if (this.isTrenchBreakTarget(pos, state)) breakTargets.add(pos.immutable());
                        else return false;
                        return true;
                    }, pos -> !this.trenchFill.retains(pos));
            var iterator = source.iterator();
            // Check capacity before hasNext(), which may advance the persistent source.
            while (discovered.size() + breakTargets.size() < remaining && !work.isExceeded(0L)
                    && iterator.hasNext()) iterator.next();
            this.trenchFill.retainBatch(discovered, breakTargets, now, this::canReachTrenchTarget, protectedTarget);
        } finally {
            work.finish(0L);
            this.timing.finish(NAME,
                    me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage.TRENCH_DISCOVERY,
                    discoveryStart);
        }
    }

    private void refreshTrenchFillMaterials() {
        List<String> filters = Configs.Mine.MINE_TRENCH_FILL_BLOCK_LIST.getStrings();
        if (!filters.equals(this.trenchFillFilters)) {
            this.trenchFillFilters = new ArrayList<>(filters);
            this.trenchFillItems = RegistryFilterResolver.resolveItems(filters).stream()
                    .filter(item -> item instanceof BlockItem)
                    .distinct()
                    .toArray(Item[]::new);
        }
    }

    private boolean canSendTrenchFill(long now) {
        return !this.trenchFillStopped && this.trenchFill.canSend(now,
                Configs.Placement.PLACE_INTERVAL.getIntegerValue(), Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue());
    }

    private boolean trenchHandBusy() {
        return this.player.containerMenu != this.player.inventoryMenu
                || this.actionBroker.isWaitingForLook()
                || this.actionBroker.isResourceHeld(ResourceLease.INVENTORY)
                || this.actionBroker.isResourceHeld(ResourceLease.CONTAINER)
                || RuntimeAccess.get().inventorySwitchGuard().isWaiting();
    }

    private void executeTrenchFill(BlockPos pos, AtomicReference<Boolean> skipIteration) {
        if (this.level == null || this.player == null || !this.isWithinTrenchScope(pos)
                || !this.isFluid(this.level.getBlockState(pos))) {
            this.trenchFill.removeFillTarget(pos);
            return;
        }
        if (!this.canReachTrenchTarget(pos)) return;
        long now = this.level.getGameTime();
        if (!this.canSendTrenchFill(now)) {
            skipIteration.set(true);
            return;
        }
        if (this.player.containerMenu != this.player.inventoryMenu) {
            this.waitForTrenchMaterialSync(pos, now, skipIteration);
            return;
        }
        this.refreshTrenchFillMaterials();
        if (this.trenchFillItems.length == 0) {
            this.hudStats.recordStatus(HudStatsManager.Mode.MINE,
                    this.trenchFillFilters.isEmpty() ? HudStatus.FILL_LIST_EMPTY : HudStatus.LIST_NO_MATCH);
            this.deferTrenchFill(pos, now + 20L);
            skipIteration.set(true);
            return;
        }
        int firstSupport = this.findTrenchSupport(pos, null, -1);
        if (firstSupport < 0) {
            this.deferUnsupportedTrenchFill(pos, now);
            return;
        }
        if (this.trenchFillItems.length == 1 && !InventoryUtils.isHoldingAnyItem(this.player, this.trenchFillItems)
                && !InventoryUtils.playerHasItemInInventory(this.player, this.trenchFillItems[0])) {
            var standard = this.trenchFillItems[0].getDefaultInstance();
            if (this.findTrenchSupport(pos, standard, firstSupport) < 0) {
                if (!this.requestTrenchVariant(pos, standard, firstSupport, now, skipIteration)) {
                    this.deferUnsupportedTrenchFill(pos, now);
                }
                return;
            }
        }
        if (!this.selectTrenchMaterial(pos, this.trenchFillItems, now, skipIteration)) return;
        var material = this.player.getMainHandItem();
        int support = this.findTrenchSupport(pos, material, firstSupport);
        if (support < 0) {
            if (InventoryUtils.switchToBlockStateVariant(this.player, this.trenchFillItems,
                    stack -> this.findTrenchSupport(pos, stack, firstSupport) >= 0)) {
                material = this.player.getMainHandItem();
                support = this.findTrenchSupport(pos, material, firstSupport);
            } else if (RuntimeAccess.get().inventorySwitchGuard().isWaiting()) {
                this.waitForTrenchMaterialSync(pos, now, skipIteration);
                return;
            }
        }
        if (support < 0) {
            Item rejected = material.getItem();
            var alternatives = Arrays.stream(this.trenchFillItems)
                    .filter(item -> item != rejected && this.findTrenchSupport(pos, item.getDefaultInstance(), firstSupport) >= 0)
                    .toArray(Item[]::new);
            if (Arrays.stream(alternatives).noneMatch(item -> InventoryUtils.playerHasItemInInventory(this.player, item))
                    && this.requestTrenchVariant(pos, material, firstSupport, now, skipIteration)) return;
            if (alternatives.length > 0) {
                if (!this.selectTrenchMaterial(pos, alternatives, now, skipIteration)) return;
                material = this.player.getMainHandItem();
                support = this.findTrenchSupport(pos, material, firstSupport);
            }
        }
        if (support < 0) {
            this.deferUnsupportedTrenchFill(pos, now);
            return;
        }
        Direction supportDirection = TRENCH_SUPPORT_ORDER[support];
        BlockPos supportPos = pos.relative(supportDirection);
        if (!this.actionBroker.queueClick(
                supportPos,
                supportDirection.getOpposite(),
                net.minecraft.world.phys.Vec3.ZERO,
                Implementation.isInteractive(this.level.getBlockState(supportPos).getBlock()),
                1,
                this.trenchFillItems.length == 1 ? this.trenchFillItems : new Item[]{material.getItem()},
                ActionPort.ActionSource.MINE)) {
            this.deferTrenchFill(pos, now + 2L);
            skipIteration.set(true);
            return;
        }
        var queuedLevel = this.level;
        var queuedPlayer = this.player;
        BlockPos queuedPos = pos.immutable();
        Object attempt = this.trenchFill.reserveQueued(queuedPos, now);
        if (!this.actionBroker.setQueueCompletionListener(completion -> {
            if (this.level != queuedLevel || this.player != queuedPlayer) return;
            long completedAt = queuedLevel.getGameTime();
            this.trenchFill.completeQueued(queuedPos, attempt, completedAt, completion.isSent());
        }) || !this.actionBroker.setQueueValidity(() -> this.level == queuedLevel && this.player == queuedPlayer
                && ConfigUtils.isEnable() && ConfigUtils.isMineMode()
                && Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()
                && this.isWithinTrenchScope(queuedPos)
                && this.isFluid(queuedLevel.getBlockState(queuedPos)) && this.canReachTrenchTarget(queuedPos))) {
            this.trenchFill.completeQueued(queuedPos, attempt, now, false);
            this.actionBroker.cancelQueue();
            this.setIterationConsumedEffectiveExecution(false);
            skipIteration.set(true);
            return;
        }
        this.actionBroker.setLook(new PlayerLook(supportDirection.getOpposite()));
        this.actionBroker.setWaitForHorizontalLook(false);
        ActionPort.SendResult result = this.actionBroker.sendQueue(this.player);
        if (!result.isSent()) {
            skipIteration.set(true);
        }
    }

    private void deferTrenchFill(BlockPos pos, long retryAt) {
        this.trenchFill.defer(pos, retryAt);
    }

    private void deferUnsupportedTrenchFill(BlockPos pos, long now) {
        this.deferTrenchFill(pos, now + 10L);
        this.setIterationConsumedEffectiveExecution(false);
    }

    private boolean selectTrenchMaterial(BlockPos pos, Item[] items, long now, AtomicReference<Boolean> skipIteration) {
        if (InventoryUtils.switchToItems(this.player, items, MaterialRequest.Source.MINE)) {
            this.missingMaterials.resolve(items, null);
            return true;
        }
        for (Item item : items) {
            if (InventoryUtils.playerHasItemInInventory(this.player, item)) {
                this.waitForTrenchMaterialSync(pos, now, skipIteration);
                return false;
            }
        }
        this.hudStats.recordStatus(HudStatsManager.Mode.MINE, HudStatus.MISSING_FILL_MATERIAL);
        this.missingMaterials.recordMissing(items, null, null, now);
        this.trenchFill.deferForInventory(pos, now + 20L);
        this.setIterationConsumedEffectiveExecution(false);
        skipIteration.set(true);
        return false;
    }

    private boolean requestTrenchVariant(BlockPos pos, ItemStack rejected, int firstSupport, long now,
                                         AtomicReference<Boolean> skipIteration) {
        if (this.player.getAbilities().instabuild) return false;
        var variant = this.trenchBoxes.findMatching(this.player, stack -> stack.is(rejected.getItem())
                && (stack.has(DataComponents.BLOCK_STATE) || rejected.has(DataComponents.BLOCK_STATE))
                && !ItemStack.isSameItemSameComponents(stack, rejected)
                && this.findTrenchSupport(pos, stack, firstSupport) >= 0);
        if (variant == null) return false;
        var state = RuntimeAccess.get().materialRequests().requestTrenchVariant(variant).state();
        if (state != MaterialReservation.State.PENDING && state != MaterialReservation.State.AVAILABLE) return false;
        this.waitForTrenchMaterialSync(pos, now, skipIteration);
        return true;
    }

    private void waitForTrenchMaterialSync(BlockPos pos, long now, AtomicReference<Boolean> skipIteration) {
        this.hudStats.recordStatus(HudStatsManager.Mode.MINE, HudStatus.WAITING_ITEM_SYNC);
        this.deferTrenchFill(pos, now + 1L);
        this.setIterationConsumedEffectiveExecution(false);
        skipIteration.set(true);
    }

    private boolean canBreakTrenchTarget(BlockPos pos) {
        if (this.level == null || !this.canInspectMineTarget(pos)) return false;
        BlockState state = this.level.getBlockState(pos);
        return this.isTrenchBreakTarget(pos, state) && InteractionUtils.canBreakBlock(pos) && this.mineRestriction(state);
    }

    private void executeTrenchBreak(BlockPos pos, AtomicReference<Boolean> skipIteration) {
        if (this.level == null || !this.isWithinTrenchScope(pos)
                || !this.isTrenchBreakTarget(pos, this.level.getBlockState(pos))) {
            this.trenchFill.removeBreakTarget(pos);
            return;
        }
        if (!this.canReachTrenchTarget(pos)) {
            skipIteration.set(true);
            return;
        }
        if (!this.trenchFill.canAttempt(pos, this.level.getGameTime())) {
            this.setIterationConsumedEffectiveExecution(false);
            return;
        }
        if (!this.canBreakTrenchTarget(pos)) {
            this.setIterationConsumedEffectiveExecution(false);
            return;
        }
        if (!this.toolSession.hasInstantBudget() || this.activeMinePos != null && !this.activeMinePos.equals(pos)) {
            this.setIterationConsumedEffectiveExecution(false);
            skipIteration.set(true);
            return;
        }
        BlockBreakResult result = InteractionUtils.getRuntime()
                .continueDestroyBlockForMine(pos, Direction.DOWN, true);
        this.accountMineDispatch(result);
        MineResultReporter.record(pos, result);
        if (result == BlockBreakResult.IN_PROGRESS) {
            this.setActiveMineTarget(pos.immutable());
        } else if (result == BlockBreakResult.BLOCKED) {
            this.trenchFill.deferForInventory(pos, this.level.getGameTime() + 20L);
            this.setIterationConsumedEffectiveExecution(false);
            return;
        } else {
            this.trenchFill.removeBreakTarget(pos);
        }
        skipIteration.set(this.toolSession.shouldStop(result, this.activeMinePos != null));
    }

    private static List<PrinterBox> trenchSourceBoxes(List<PrinterBox> boxes) {
        List<PrinterBox> result = new ArrayList<>(boxes.size() * 6);
        for (PrinterBox box : boxes) {
            result.add(box);
            result.add(new PrinterBox(box.minX - 1, box.minY, box.minZ, box.minX - 1, box.maxY, box.maxZ));
            result.add(new PrinterBox(box.maxX + 1, box.minY, box.minZ, box.maxX + 1, box.maxY, box.maxZ));
            result.add(new PrinterBox(box.minX, box.minY, box.minZ - 1, box.maxX, box.maxY, box.minZ - 1));
            result.add(new PrinterBox(box.minX, box.minY, box.maxZ + 1, box.maxX, box.maxY, box.maxZ + 1));
            result.add(new PrinterBox(box.minX, box.minY - 1, box.minZ, box.maxX, box.minY - 1, box.maxZ));
        }
        return result;
    }

    private int findTrenchSupport(BlockPos pos, @Nullable ItemStack material, int firstSupport) {
        // Selecting the stack keeps the first reachable face. Check the held stack against it before trying later faces.
        for (int i = Math.max(firstSupport, 0); i < TRENCH_SUPPORT_ORDER.length; i++) {
            Direction direction = TRENCH_SUPPORT_ORDER[i];
            BlockPos support = pos.relative(direction);
            BlockState state = this.level.getBlockState(support);
            Direction face = direction.getOpposite();
            if ((i == firstSupport || !BlockUtils.isReplaceable(state) && PrinterUtils.canBeClicked(this.level, support)
                    && this.canReachTrenchSupport(support, face))
                    && (material == null || material.getItem() instanceof BlockItem item
                    && PrinterUtils.placesDryInTargetCell(this.level, this.player, pos, support, face, material, item,
                            new PlayerLook(face), Implementation.isInteractive(state.getBlock())))) {
                return i;
            }
        }
        return -1;
    }

    private boolean canReachTrenchTarget(BlockPos pos) {
        return this.player != null && this.canReachIterationPosition(pos)
                && PlayerUtils.isWithinBlockInteractionRange(this.player, pos, 0.0D);
    }

    private boolean isWithinTrenchScope(BlockPos pos) {
        if (this.playerInteractionBox == null || this.playerInteractionBox.get() == null) return false;
        for (PrinterBox box : this.getScanSourceBoxes(this.playerInteractionBox.get())) {
            if (box.contains(pos)) return true;
            for (Direction side : TRENCH_BOUNDARY_SIDES) {
                if (box.contains(pos.relative(side.getOpposite()))) return true;
            }
        }
        return false;
    }

    private boolean canReachTrenchSupport(BlockPos support, Direction clickedFace) {
        if (this.player == null) return false;
        Vec3 faceCenter = Vec3.atCenterOf(support).add(
                clickedFace.getStepX() * 0.5D,
                clickedFace.getStepY() * 0.5D,
                clickedFace.getStepZ() * 0.5D);
        double range = PlayerUtils.getPlayerBlockInteractionRange();
        return this.player.getEyePosition().distanceToSqr(faceCenter) <= range * range;
    }

    private boolean isFluid(BlockState state) {
        return state != null && state.getBlock() instanceof LiquidBlock;
    }

    private static final Direction[] TRENCH_SUPPORT_ORDER = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP
    };

    private static final Direction[] TRENCH_BOUNDARY_SIDES = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN
    };

    private boolean isTrenchBreakTarget(BlockPos pos, BlockState state) {
        if (state == null || state.getBlock() instanceof LiquidBlock) return false;
        return !state.getFluidState().isEmpty()
                || (state.is(Blocks.BUDDING_AMETHYST) && !this.isInSelectionRange(pos));
    }

}
