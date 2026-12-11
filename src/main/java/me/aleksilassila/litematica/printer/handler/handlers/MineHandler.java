package me.aleksilassila.litematica.printer.handler.handlers;

import com.google.common.collect.Iterables;
import me.aleksilassila.litematica.printer.integration.quickshulker.CarriedShulkerStock;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.handler.TickContext;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.integration.tweakeroo.TweakerooAdapter;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

public class MineHandler extends IterationHandler {
    public static final String NAME = "mine";
    static final String DESTROY_HAND_OWNER = "mine_destroy";
    final MineBreakExecutor analyzer;
    private final TweakerooAdapter tweakeroo;
    final MineToolSession toolSession;
    final MineCandidateQueue candidates = new MineCandidateQueue();
    final TrenchFillState trenchFill = new TrenchFillState();
    final CarriedShulkerStock trenchBoxes = new CarriedShulkerStock();
    List<String> trenchFillFilters;
    Item[] trenchFillItems = new Item[0];
    boolean trenchFillStopped;
    private long lastTrenchMineTick = Long.MIN_VALUE;
    private boolean waitingForMineInterval;
    boolean madeMiningProgress;
    boolean resumingMineBatch;
    @Nullable private Integer observedEligibilityConfigHash;
    @Nullable
    BlockPos activeMinePos;
    boolean destroyHandReserved;
    private boolean releasedDestroyHandThisTick;

    public MineHandler(PrinterRuntime runtime) {
        super(runtime, NAME, PrintModeType.MINE, Configs.Core.MINE, Configs.Mine.MINE_SELECTION_TYPE);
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
            MineToolDispatch.setActiveMineTarget(this, null);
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

    boolean mineRestriction(BlockState blockState) {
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
            if (TrenchFillExecutor.canSendTrenchFill(this, now)) {
                List<BlockPos> fillPositions = this.trenchFill.readyFillTargets(
                        now, pos -> this.isFluid(this.level.getBlockState(pos)), this::canReachTrenchTarget);
                if (!fillPositions.isEmpty()) {
                    return Iterables.concat(
                            () -> fillPositions.stream().takeWhile(pos -> TrenchFillExecutor.canSendTrenchFill(this, now)).iterator(),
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
                    pos -> this.canReachTrenchTarget(pos) && TrenchDiscovery.canBreakTrenchTarget(this, pos));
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
                pos -> MineToolDispatch.getMineCandidateState(this, pos, false) != null,
                pos -> reachPredicate.test(pos) && selectionPredicate.test(pos)
        );
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        if (this.activeMinePos != null) return this.activeMinePos;
        if (this.hasTrenchWork()) {
            BlockPos trench = this.trenchFill.peekPriorityTarget(this.level.getGameTime(),
                    pos -> this.canReachTrenchTarget(pos) && (!this.trenchFill.hasBreakTarget(pos)
                            || TrenchDiscovery.canBreakTrenchTarget(this, pos)));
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
                && this.trenchFill.retains(pos) && TrenchDiscovery.isWithinTrenchScope(this, pos) && this.canReachTrenchTarget(pos);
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
        MineToolDispatch.setActiveMineTarget(this, null);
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
                    && TrenchDiscovery.isTrenchBreakTarget(this, pos, this.level.getBlockState(pos));
        }
        return MineToolDispatch.getMineCandidateState(this, pos, true) != null;
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (this.hasTrenchWork() && this.trenchFill.hasFillTarget(blockPos)) {
            this.executeTrenchFill(blockPos, skipIteration);
            if (skipIteration.get()) {
                this.trenchFillStopped = true;
                skipIteration.set(TrenchFillExecutor.trenchHandBusy(this));
            }
            return;
        }
        if (this.hasTrenchWork() && this.trenchFill.hasBreakTarget(blockPos)) {
            TrenchDiscovery.executeTrenchBreak(this, blockPos, skipIteration);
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
                || this.trenchFillStopped && TrenchFillExecutor.trenchHandBusy(this)) {
            return;
        }
        MineToolDispatch.executeToolSession(this, work, actionNanos);
    }

    private Iterator<MineBreakExecutor.Target> refreshCandidateTargets(@Nullable ScanWorkSlice work, long actionNanos) {
        return MineToolDispatch.refreshCandidateTargets(this, work, actionNanos);
    }

    private void continueActiveMineTarget() {
        MineToolDispatch.continueActiveMineTarget(this);
    }

    private boolean hasTrenchWork() {
        return Configs.Mine.MINE_TRENCH_MODE.getBooleanValue() && this.trenchFill.hasWork();
    }

    private void refreshTrenchFillTargets() {
        TrenchDiscovery.refreshTrenchFillTargets(this);
    }

    private void refreshTrenchFillMaterials() {
        TrenchFillExecutor.refreshTrenchFillMaterials(this);
    }

    private void executeTrenchFill(BlockPos pos, AtomicReference<Boolean> skipIteration) {
        TrenchFillExecutor.executeTrenchFill(this, pos, skipIteration);
    }

    boolean canReachTrenchTarget(BlockPos pos) {
        return this.player != null && this.canReachIterationPosition(pos)
                && PlayerUtils.isWithinBlockInteractionRange(this.player, pos, 0.0D);
    }

    boolean isFluid(BlockState state) {
        return state != null && state.getBlock() instanceof LiquidBlock;
    }
}
