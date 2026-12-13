package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.TickContext;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockCandidatePlanner;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockController;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockEnvironment;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockInventory;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockScanMetrics;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockTargetBlocks;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.minecraft.MessageUtils;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class BedrockHandler extends FeatureModuleBase {
    private static final ResourceLease[] CONTINUATION_RESOURCES = {
            ResourceLease.LOOK, ResourceLease.MAIN_HAND, ResourceLease.INVENTORY,
            ResourceLease.CONTAINER, ResourceLease.INTERACTION
    };
    private final BedrockCandidatePlanner candidatePlanner;
    private final BedrockScanMetrics scanMetrics;
    private boolean materialsPrepared;
    private boolean discoverBeforeRestock;
    private boolean controllerTickStarted;

    public BedrockHandler(PrinterRuntime runtime) {
        super(runtime, "bedrock", PrintModeType.BEDROCK, Configs.Hotkeys.BEDROCK, null, true);
        this.scanMetrics = runtime.bedrockEngine().scanMetrics();
        this.candidatePlanner = new BedrockCandidatePlanner(this.scanEngine, this.litematica, this.scanMetrics);
    }

    @Override
    protected void onInventoryAvailabilityChanged() {
        this.scanMetrics.inventoryReset();
        super.onInventoryAvailabilityChanged();
    }

    @Override
    protected int getTickInterval() {
        return 0;
    }

    @Override
    protected int getMaxEffectiveExecutionsPerTick() {
        return Math.max(1, Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK.getIntegerValue());
    }

    @Override
    public void tick(TickContext context) {
        this.controllerTickStarted = false;
        try {
            super.tick(context);
        } finally {
            if (this.controllerTickStarted) {
                this.controllerTickStarted = false;
                BedrockController.finishTick(this.canMutateController());
            }
        }
    }

    @Override
    protected void preprocess() {
        // Service work which already owns its materials before a new supply request
        // can acquire its inventory/hand leases or start a strong reconciliation.
        BedrockController.beginTick(this.canMutateController());
        this.controllerTickStarted = true;
        // Scan with the existing budget before borrowing a machine's supplies. An empty
        // selection after the last machine must not fetch the just-returned leftovers again.
        this.discoverBeforeRestock = false;
        if (!this.canMutateController()) {
            this.materialsPrepared = false;
            return;
        }
        if (BedrockController.awaitingSupplies() && !BedrockController.hasActiveWork()) {
            var scope = this.playerInteractionBox.get();
            if (scope != null && this.candidatePlanner.hasPendingCandidates()) {
                this.candidatePlanner.retainSupplyCandidates(scope, this.level);
            }
            this.discoverBeforeRestock = !this.candidatePlanner.hasPendingCandidates();
        }
        this.materialsPrepared = this.discoverBeforeRestock || BedrockController.prepareMaterials();
    }

    public boolean needsMaterial(Item item) {
        return (item == Items.PISTON || item == Items.REDSTONE_TORCH || item == Items.SLIME_BLOCK)
                && (this.candidatePlanner.hasPendingCandidates() || BedrockController.hasActiveWork());
    }

    @Override
    protected boolean canExecute() {
        if (player.isCreative()) {
            BedrockController.clearHorizontalLookState();
            MessageUtils.setOverlayMessage(I18n.BEDROCK_CREATIVE_MODE.getName());
            return false;
        }
        if (!this.canMutateController()) {
            return false;
        }
        String warning = BedrockInventory.warningMessage();
        if (warning != null) {
            MessageUtils.setOverlayMessage(me.aleksilassila.litematica.printer.utils.minecraft.StringUtils.translatable(warning));
            if (this.materialsPrepared && !this.discoverBeforeRestock && !BedrockController.hasActiveWork()) {
                BedrockController.clearHorizontalLookState();
                return false;
            }
        }
        return this.materialsPrepared;
    }

    @Override
    protected boolean canIterate() {
        if (this.candidatePlanner.refreshEligibility(this.level, this.player)) this.requestFullScan();
        if (this.discoverBeforeRestock) return true;
        // A full active-target lane may temporarily reject new submissions, but it must not
        // prevent already discovered candidates from reaching the controller. Previously this
        // gate made the last cached bedrock positions wait until player movement rebuilt the
        // interaction window and invoked the scanner again.
        if (!BedrockController.canSubmitInCurrentWindow()) {
            return false;
        }
        return this.candidatePlanner.hasPendingCandidates()
                || BedrockController.canScanForTargets();
    }

    @Override
    protected boolean hasPendingIterationWork() {
        return BedrockController.hasPendingScanWork()
                || this.candidatePlanner.hasPendingCandidates()
                || this.candidatePlanner.hasPendingScanSource();
    }

    @Override
    public int getPendingIterationWorkCount() {
        return BedrockController.getPendingScanWorkCount() + this.candidatePlanner.getPendingCandidateCount();
    }

    @Override
    protected void onRuntimeReset() {
        this.materialsPrepared = false;
        this.discoverBeforeRestock = false;
        this.controllerTickStarted = false;
        this.candidatePlanner.reset();
        BedrockController.reset();
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        BedrockController.clearSubmissionPlans();
        if (playerInteractionBox == null || this.level == null || this.player == null) {
            return List.of();
        }

        return this.candidatePlanner.iterable(
                playerInteractionBox,
                this.level,
                this.player,
                this.getMaxEffectiveExecutionsPerTick(),
                this.getScanGuardLimit(), this.discoverBeforeRestock
        );
    }

    @Override
    public boolean canIterationBlockPos(BlockPos pos) {
        if (level == null || !BedrockTargetBlocks.isTargetBlock(level.getBlockState(pos))) {
            return false;
        }
        return BedrockController.canAccept(pos);
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        return this.candidatePlanner.peekCandidate();
    }

    @Override
    protected boolean canReachIterationPosition(BlockPos pos) {
        return BedrockEnvironment.canInteract(pos);
    }

    @Override
    protected boolean requiresSelection1ModeRangeCheck() {
        return false;
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (level == null || !BedrockTargetBlocks.isTargetBlock(level.getBlockState(blockPos))) {
            this.candidatePlanner.discard(blockPos);
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        boolean submitted = BedrockController.submit(blockPos);
        if (submitted) me.aleksilassila.litematica.printer.render.OperationHighlights.emit(blockPos,
                me.aleksilassila.litematica.printer.enums.HighlightType.BREAK);
        this.candidatePlanner.recordSubmissionResult(blockPos, submitted);
        setIterationConsumedEffectiveExecution(submitted);
        if (submitted) {
            // Allow a second same-tick submit when the controller still has safe capacity.
            skipIteration.set(!BedrockController.canScanForTargets());
        }
    }

    private boolean canMutateController() {
        if (this.player == null || this.player.getAbilities().instabuild
                || this.player.containerMenu != this.player.inventoryMenu
                || !this.player.containerMenu.getCarried().isEmpty()
                || me.aleksilassila.litematica.printer.runtime.RuntimeAccess.get().inventorySwitchGuard().isWaiting()) {
            return false;
        }
        // Existing machines act before the candidate runner's resource checks. A previous
        // feature may also acquire inventory ownership after the shared scheduler precheck.
        for (ResourceLease resource : CONTINUATION_RESOURCES) {
            if (this.actionBroker.isResourceHeldByOther(resource, this.getId())) {
                return false;
            }
        }
        return true;
    }

}
