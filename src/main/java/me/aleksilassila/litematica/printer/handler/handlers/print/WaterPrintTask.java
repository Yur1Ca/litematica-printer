package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.PrinterDebug;
import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import static me.aleksilassila.litematica.printer.handler.handlers.print.WaterPlacementRules.*;

/** Owns one water/ice workflow independently from the full selection scan. */
public final class WaterPrintTask implements PrintTask {
    private final BlockPos pos;
    private final LongSupplier tickClock;
    private WaterTaskStage stage = WaterTaskStage.RESERVED;
    private long stageSinceTick;
    private long retryAtTick;
    private long naturalSourceDeadline = Long.MIN_VALUE;
    private long actionGeneration;
    private boolean started;
    private long queuedActionToken = -1L;
    private @Nullable BooleanSupplier warehouseIcePending;
    private int rejectedIceNonce;
    private @Nullable BlockState rejectedIceGoal;
    private @Nullable FinalPrediction finalPrediction;
    private boolean retriedAfterRollback;

    private record FinalPrediction(int sequence, ClientLevel level, WorldSchematic schematic, BlockState goal) { }

    private WaterPrintTask(BlockPos pos, LongSupplier tickClock) {
        this.pos = pos.immutable();
        this.tickClock = tickClock;
        this.stageSinceTick = tickClock.getAsLong();
    }

    @Nullable
    public static WaterPrintTask tryCreate(SchematicBlockContext context, LongSupplier tickClock) {
        return isCandidate(context) ? new WaterPrintTask(context.blockPos, tickClock) : null;
    }

    @Override
    public BlockPos pos() {
        return this.pos;
    }

    @Override public boolean hasStarted() { return this.started || this.queuedActionToken >= 0L; }

    @Override
    public boolean hasInFlightOwnership() {
        return this.queuedActionToken >= 0L
                || this.stage == WaterTaskStage.WAIT_REMOVE_CONFIRM
                || this.stage == WaterTaskStage.WAIT_ICE_CONFIRM
                || this.stage == WaterTaskStage.WAIT_WATER_CONFIRM
                || this.stage == WaterTaskStage.WAIT_FINAL_CONFIRM;
    }

    WaterTaskStage stage() {
        return this.stage;
    }

    boolean canWaitForProjectedSupport(SchematicBlockContext context) {
        return !context.level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, this.pos)
                && supportsIceWater(context.schematic.getBlockState(this.pos.below()));
    }

    boolean isBreaking() {
        return Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()
                && (this.stage == WaterTaskStage.REMOVE_EXISTING || this.stage == WaterTaskStage.BREAK_ICE);
    }

    @Override
    public boolean shouldKeep(ClientLevel level, WorldSchematic schematic) {
        if (!Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()) {
            return false;
        }
        BlockState requiredState = schematic.getBlockState(this.pos);
        if (!BlockStateUtils.isWaterBlock(requiredState) || shouldSkipWaterloggedTarget(requiredState)) {
            return false;
        }
        this.reconcile(level, requiredState, level.getBlockState(this.pos));
        return this.stage != WaterTaskStage.COMPLETE;
    }

    @Override
    public boolean isWaitingForWorldUpdate(ClientLevel level, WorldSchematic schematic) {
        BlockState requiredState = schematic.getBlockState(this.pos);
        BlockState currentState = level.getBlockState(this.pos);
        this.reconcile(level, requiredState, currentState);
        if (this.stage == WaterTaskStage.WAIT_SUPPORT || this.stage == WaterTaskStage.WAIT_FINAL_CHANGE) {
            this.retryAtTick = this.tickClock.getAsLong() + 5L;
        }
        return this.stage.waitsForWorldUpdate()
                || this.stage == WaterTaskStage.RETRY_WAIT;
    }

    @Override
    public long nextCheckTick() {
        if (this.stage == WaterTaskStage.WAIT_NATURAL_SOURCE) return this.naturalSourceDeadline;
        if (this.warehouseIcePending != null && !this.warehouseIcePending.getAsBoolean()) {
            return this.tickClock.getAsLong();
        }
        if (this.stage == WaterTaskStage.RETRY_WAIT || this.stage == WaterTaskStage.WAIT_SUPPORT
                || this.stage == WaterTaskStage.WAIT_FINAL_CHANGE) {
            return this.retryAtTick;
        }
        if (this.stage.waitsForWorldUpdate()) return this.stageSinceTick + MIN_STALL_TICKS;
        return this.tickClock.getAsLong();
    }

    @Override
    public PrintTaskBuildResult buildAction(SchematicBlockContext context) {
        this.reconcile(context.level, context.requiredState, context.currentState);
        return switch (this.stage) {
            case COMPLETE -> PrintTaskBuildResult.SKIP;
            case REMOVE_EXISTING -> this.breakBlockForWorkflow(context, false);
            case PLACE_ICE -> this.buildIcePlacement(context);
            case BREAK_ICE -> this.breakBlockForWorkflow(context, true);
            case PLACE_FINAL_BLOCK -> PrintTaskBuildResult.PASS;
            case RESERVED, WAIT_SUPPORT, WAIT_REMOVE_CONFIRM, WAIT_NATURAL_SOURCE, WAIT_ICE_CONFIRM,
                    WAIT_WATER_CONFIRM, WAIT_FINAL_CONFIRM, WAIT_FINAL_CHANGE, RETRY_WAIT -> PrintTaskBuildResult.SKIP;
        };
    }

    @Override
    public @Nullable PrintTaskAction createActionHandle(SchematicBlockContext context, Action action) {
        this.reconcile(context.level, context.requiredState, context.currentState);
        if (this.stage != WaterTaskStage.PLACE_FINAL_BLOCK) {
            return null;
        }
        return new FinalPlacement();
    }

    private PrintTaskBuildResult buildIcePlacement(SchematicBlockContext context) {
        if (!BlockStateUtils.isReplaceable(context.currentState)
                || !canIceBecomeWaterSource(context.level, context.blockPos)) {
            return PrintTaskBuildResult.SKIP;
        }
        if (this.awaitNaturalSource(context.level, context.currentState, context.requiredState)) {
            this.transition(WaterTaskStage.WAIT_NATURAL_SOURCE);
            return PrintTaskBuildResult.SKIP;
        }
        Action action = new Action().setItem(Items.ICE).setRequiresSupport();
        return PrintTaskBuildResult.action(action, new IcePlacement());
    }

    private PrintTaskBuildResult breakBlockForWorkflow(SchematicBlockContext context, boolean ice) {
        if (!InteractionUtils.canBreakBlock(context.blockPos) || !InteractionUtils.breakRestriction(context.currentState)) {
            return PrintTaskBuildResult.SKIP;
        }
        if (ice && !IceBreakToolSelector.switchToNonSilkTouchBreakItem(context.client, context.blockPos)) {
            return PrintTaskBuildResult.SKIP;
        }

        InteractionUtils.getRuntime().suppressQueuedBreaks(2);
        BlockBreakResult result = ice
                ? InteractionUtils.getRuntime().continueDestroyBlockWithoutToolSwitch(
                        context.blockPos, Direction.DOWN, false)
                : InteractionUtils.getRuntime().continueDestroyBlockWithoutTracking(
                        context.blockPos, Direction.DOWN);
        if (result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT) {
            this.started = true;
            this.transition(ice
                    ? WaterTaskStage.WAIT_WATER_CONFIRM
                    : WaterTaskStage.WAIT_REMOVE_CONFIRM);
            return PrintTaskBuildResult.SKIP;
        }
        if (result == BlockBreakResult.IN_PROGRESS) {
            this.started = true;
            return PrintTaskBuildResult.SKIP;
        }
        this.retrySoon();
        return PrintTaskBuildResult.SKIP;
    }

    private void reconcile(ClientLevel level, BlockState requiredState, BlockState currentState) {
        // A queued click or an outstanding warehouse request can still replace a regenerated source.
        if (this.stage == WaterTaskStage.COMPLETE
                || this.stage == WaterTaskStage.WAIT_ICE_CONFIRM && (this.queuedActionToken >= 0L
                    || this.warehouseIcePending != null && this.warehouseIcePending.getAsBoolean())) {
            return;
        }
        this.warehouseIcePending = null;
        long now = this.tickClock.getAsLong();
        WaterStageResolver.Observation observation = observe(this.stage, this.pos, level, requiredState, currentState);
        if ((observation == WaterStageResolver.Observation.WITHOUT_WATER_SUPPORT
                || this.stage == WaterTaskStage.WAIT_NATURAL_SOURCE
                && observation == WaterStageResolver.Observation.REPLACEABLE_WITH_SUPPORT)
                && this.awaitNaturalSource(level, currentState, requiredState)) {
            // A fluid source below can enable natural regeneration without supporting broken ice.
            this.transition(WaterTaskStage.WAIT_NATURAL_SOURCE);
            return;
        }
        boolean stalled = this.isStageStalled(level, currentState);
        if (this.finalPrediction != null && !stalled && observation == WaterStageResolver.Observation.COMPLETE
                && this.finalPrediction.level == level && this.finalPrediction.goal == requiredState) {
            return;
        }
        this.transition(WaterStageResolver.resolve(
                this.stage,
                observation,
                isWaterloggedTarget(requiredState),
                stalled,
                now >= this.retryAtTick
        ));
    }

    private void retrySoon() {
        this.retryAtTick = this.tickClock.getAsLong() + 1L;
        this.transition(WaterTaskStage.RETRY_WAIT);
    }

    /** Give a naturally forming source one fluid update before spending ice. Server rules may disable it. */
    private boolean awaitNaturalSource(ClientLevel level, BlockState current, BlockState required) {
        long now = this.tickClock.getAsLong();
        if ((this.naturalSourceDeadline != Long.MIN_VALUE && now >= this.naturalSourceDeadline)
                || (!current.isAir() && !current.is(Blocks.WATER))
                || (required.is(Blocks.WATER) && !required.getFluidState().isSource())) return false;
        if (!canFormNaturalSource(level, this.pos, current)) return false;
        if (this.naturalSourceDeadline == Long.MIN_VALUE) {
            this.naturalSourceDeadline = now + Fluids.WATER.getTickDelay(level) + 1;
        }
        return true;
    }

    private void transition(WaterTaskStage next) {
        if (this.stage == next) {
            return;
        }
        if ((next == WaterTaskStage.RETRY_WAIT ? PrinterDebug.WATER_RETRY : PrinterDebug.WATER_STAGE).sample()) {
            PrinterDebug.log("water workflow pos={} from={} to={}", this.pos, this.stage, next);
        }
        this.stage = next;
        this.stageSinceTick = this.tickClock.getAsLong();
        if (next != WaterTaskStage.WAIT_FINAL_CONFIRM) this.finalPrediction = null;
        if (next == WaterTaskStage.COMPLETE || next == WaterTaskStage.WAIT_FINAL_CHANGE) {
            this.actionGeneration++;
        }
    }

    private boolean isStageStalled(ClientLevel level, BlockState currentState) {
        long elapsed = this.tickClock.getAsLong() - this.stageSinceTick;
        if (this.stage == WaterTaskStage.WAIT_ICE_CONFIRM) {
            // Placing ice takes the same time in air and in flow; neither cell is being mined.
            return elapsed > MIN_STALL_TICKS;
        }
        return elapsed > getStallLimit(level, currentState, this.pos);
    }

    private class WaterTaskAction implements PrintTaskAction {
        final long token = ++actionGeneration;
        private final WaterTaskStage expected;
        private final WaterTaskStage success;

        private WaterTaskAction(WaterTaskStage expected, WaterTaskStage success) {
            this.expected = expected;
            this.success = success;
        }

        @Override
        public BlockState expectedBlockState(SchematicBlockContext context, Action action) {
            return this.expected == WaterTaskStage.PLACE_ICE
                    ? Blocks.ICE.defaultBlockState()
                    : context.requiredState;
        }

        @Override
        public void onQueued(SchematicBlockContext context, Action action) {
            this.markSubmitted(false);
        }

        @Override
        public void onSuccess(SchematicBlockContext context, Action action) {
            this.markSubmitted(true);
        }

        private void markSubmitted(boolean sent) {
            if (sent) {
                started = true;
                if (queuedActionToken == this.token) queuedActionToken = -1L;
            } else {
                queuedActionToken = this.token;
            }
            if (this.token == actionGeneration
                    && (stage == this.expected || stage == this.success)) {
                transition(this.success);
            }
        }

        @Override
        public void onCancelled(SchematicBlockContext context, Action action) {
            this.retryAfterFailure(context);
        }

        @Override
        public void onFailure(SchematicBlockContext context, Action action) {
            this.retryAfterFailure(context);
        }

        final void retryAfterFailure(SchematicBlockContext context) {
            if (queuedActionToken == this.token) queuedActionToken = -1L;
            if (this.token != actionGeneration) return;
            // Deferred callbacks hold an old context; preserve a final block already present in the world.
            if (stage == WaterTaskStage.WAIT_FINAL_CONFIRM
                    && isDryWaterloggedBlock(context.requiredState, context.level.getBlockState(pos))) {
                started = true;
                return;
            }
            retrySoon();
        }
    }

    final class FinalPlacement extends WaterTaskAction {
        private FinalPlacement() {
            super(WaterTaskStage.PLACE_FINAL_BLOCK, WaterTaskStage.WAIT_FINAL_CONFIRM);
        }

        void onLocalPrediction(SchematicBlockContext context, int sequence) {
            if (this.token != actionGeneration
                    || (stage != WaterTaskStage.PLACE_FINAL_BLOCK && stage != WaterTaskStage.WAIT_FINAL_CONFIRM)) return;
            BlockState predicted = context.level.getBlockState(pos);
            if (predicted.is(context.requiredState.getBlock()) && isWaterloggedTarget(predicted)) {
                finalPrediction = new FinalPrediction(sequence, context.level, context.schematic, context.requiredState);
            }
        }

        int rejectedIceNonce(SchematicBlockContext context) {
            return rejectedIceNonce > 0 && context.requiredState.equals(rejectedIceGoal) && canSend(context)
                    ? rejectedIceNonce : 0;
        }

        boolean canSend(SchematicBlockContext context) {
            return this.token == actionGeneration && context.client.level == context.level
                    && Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()
                    && (stage == WaterTaskStage.PLACE_FINAL_BLOCK || stage == WaterTaskStage.WAIT_FINAL_CONFIRM)
                    && isWaterloggedTarget(context.requiredState)
                    && !shouldSkipWaterloggedTarget(context.requiredState)
                    && context.schematic.getBlockState(pos).equals(context.requiredState)
                    && BlockStateUtils.isCorrectWaterLevel(context.requiredState, context.level.getBlockState(pos));
        }

        @Override
        public void onSuccess(SchematicBlockContext context, Action action) {
            super.onSuccess(context, action);
            if (this.token == actionGeneration) rejectedIceNonce = 0;
        }

        void onRejected(SchematicBlockContext context) {
            if (this.token == actionGeneration && stage == WaterTaskStage.WAIT_FINAL_CONFIRM) {
                this.retryAfterFailure(context);
                reconcile(context.level, context.requiredState, context.level.getBlockState(pos));
            }
        }
    }

    boolean reconcileFinalPrediction(ClientLevel level, WorldSchematic schematic, int sequence, BlockState actual) {
        FinalPrediction prediction = this.finalPrediction;
        if (prediction == null || prediction.sequence != sequence || prediction.level != level
                || prediction.schematic != schematic) return false;
        this.finalPrediction = null;
        if (!this.retriedAfterRollback && this.stage == WaterTaskStage.WAIT_FINAL_CONFIRM
                && actual.is(Blocks.WATER) && BlockStateUtils.isCorrectWaterLevel(prediction.goal, actual)
                && schematic.getBlockState(this.pos) == prediction.goal && level.getBlockState(this.pos) == actual) {
            // A real rollback can retry once. Persistent rejection keeps the ordinary backoff.
            this.retriedAfterRollback = true;
            this.retrySoon();
        }
        return true;
    }

    final class IcePlacement extends WaterTaskAction {
        private IcePlacement() {
            super(WaterTaskStage.PLACE_ICE, WaterTaskStage.WAIT_ICE_CONFIRM);
        }

        boolean canSend(SchematicBlockContext context) {
            return this.token == actionGeneration && context.client.level == context.level
                    && Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()
                    && (stage == WaterTaskStage.PLACE_ICE || stage == WaterTaskStage.WAIT_ICE_CONFIRM)
                    && !BucketPlacement.enabledFor(context.requiredState)
                    && !shouldSkipWaterloggedTarget(context.requiredState)
                    && context.schematic.getBlockState(pos).equals(context.requiredState)
                    && observe(stage, pos, context.level, context.requiredState, context.level.getBlockState(pos))
                            == WaterStageResolver.Observation.REPLACEABLE_WITH_SUPPORT
                    && !awaitNaturalSource(context.level, context.level.getBlockState(pos), context.requiredState);
        }

        @Override
        public void onSuccess(SchematicBlockContext context, Action action) {
            super.onSuccess(context, action);
            if (this.token == actionGeneration && stage == WaterTaskStage.WAIT_ICE_CONFIRM) {
                rejectedIceNonce = 0;
                stageSinceTick = tickClock.getAsLong();
                reconcile(context.level, context.requiredState, context.level.getBlockState(pos));
            }
        }

        void onRejected(SchematicBlockContext context, int nonce) {
            if (this.token == actionGeneration && stage == WaterTaskStage.WAIT_ICE_CONFIRM) {
                warehouseIcePending = null;
                rejectedIceNonce = nonce;
                rejectedIceGoal = context.requiredState;
                retrySoon();
            }
        }

        void awaitWarehouseResult(@Nullable BooleanSupplier pendingRequest) {
            if (this.token == actionGeneration) warehouseIcePending = pendingRequest;
        }
    }
}
