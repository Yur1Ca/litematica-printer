package me.aleksilassila.litematica.printer.interaction;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

/** One survival destroy step, including continuation, prediction and delayed confirmation. */
final class MiningDestroyStep {
    private MiningDestroyStep() {}

    static BlockBreakResult continueDestroy(MiningInteractionController controller,
            boolean localPrediction,
            BlockPos pos,
            Direction direction,
            boolean forceDelayedDestroy,
            boolean allowToolSwitch,
            boolean miningFeedback
    ) {
        LocalPlayer player = controller.port.client().player;
        ClientLevel level = controller.port.client().level;
        if (player == null || level == null || controller.port.client().gameMode == null) return BlockBreakResult.FAILED;
        boolean delayedConfirmation = MiningInteractionController.delayedConfirmation(forceDelayedDestroy);
        boolean localEffects = localPrediction || forceDelayedDestroy;
        boolean localRemoval = localPrediction && !delayedConfirmation;
        boolean manualSound = miningFeedback || forceDelayedDestroy || !localPrediction;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
            controller.feedback.removePending(pos);
            controller.feedback.resetHitSound();
            return BlockBreakResult.COMPLETED;
        }
        if (!level.getWorldBorder().isWithinBounds(pos)) {
            if (PrinterDebug.MINE_PROGRESS.sample()) PrinterDebug.log("mine blocked pos={} reason=world_border", pos);
            return BlockBreakResult.FAILED;
        }
        if (player.getAbilities().instabuild) {
            if (manualSound) controller.feedback.playHitSound(player, level, state, pos, true);
            NetworkUtils.sendPacket(sequence -> {
                if (localRemoval) controller.port.destroyBlock(pos);
                return controller.port.actionPacket(Action.START_DESTROY_BLOCK, pos, direction, sequence);
            });
            controller.feedback.resetHitSound();
            return BlockBreakResult.COMPLETED;
        }
        // continueForMine already prepared this target, including any just-sent hotbar selection.
        if (!miningFeedback) {
            BlockBreakResult preparation = controller.prepareTool(pos, state, allowToolSwitch, false);
            if (preparation != null) return preparation;
        }
        controller.port.ensureCarriedItemSent();
        if (controller.feedback.hasPending(pos) && !controller.pendingDelayedDestroys.containsKey(pos)) {
            return BlockBreakResult.COMPLETED_WAIT;
        }
        if (controller.pendingDelayedDestroys.containsKey(pos)) {
            return controller.port.isDestroying() ? BlockBreakResult.IN_PROGRESS : BlockBreakResult.COMPLETED;
        }
        if (controller.port.isDestroying() && !pos.equals(controller.port.destroyPos())) controller.abortPrevious(player, pos, direction);
        if (controller.port.isDestroying() && pos.equals(controller.port.destroyPos())) {
            long now = controller.clientTick();
            if (!pos.equals(controller.activeDestroyPos) || controller.activeDestroyStartTick == Long.MIN_VALUE) {
                // A native session can predate this controller's observation; start conservatively.
                controller.activeDestroyPos = pos.immutable();
                controller.activeDestroyStartTick = now;
            }
            long elapsed = Math.max(0L, now - controller.activeDestroyStartTick);
            float delta = controller.destroyProgress(state, player, level, pos, miningFeedback);
            controller.port.destroyProgress(delta * (elapsed + 1L));
            if (manualSound) controller.feedback.playHitSound(player, level, state, pos, false);
            if (localEffects) level.destroyBlockProgress(player.getId(), pos, controller.destroyStage());
            // STOP uses the current delta over elapsed game ticks. Jumping can lower that delta,
            // and several callbacks in the same tick cannot add mining time.
            float threshold = MiningInteractionController.completionThreshold(forceDelayedDestroy);
            if (controller.port.destroyProgress() >= threshold
                    && controller.stopProgress(delta, state, player, level, pos, miningFeedback) * (elapsed + 1L) >= threshold) {
                // In multi mode the server may still finish a slow STOP using the current tool.
                boolean waitForServer = miningFeedback && ConfigUtils.isMultiMode();
                boolean predictRemoval = localRemoval && !waitForServer;
                if (!predictRemoval) controller.feedback.playBreakSound(pos, state);
                NetworkUtils.sendPacket(sequence -> {
                    if (waitForServer || delayedConfirmation) controller.queuePendingDestroy(pos, localPrediction && !waitForServer, miningFeedback);
                    if (predictRemoval) controller.port.destroyBlock(pos);
                    controller.resetDestroyState(player, pos);
                    return controller.port.actionPacket(Action.STOP_DESTROY_BLOCK, pos, direction, sequence);
                });
                if (localEffects) level.destroyBlockProgress(player.getId(), pos, -1);
                controller.feedback.resetHitSound();
                return waitForServer ? BlockBreakResult.COMPLETED_WAIT : BlockBreakResult.COMPLETED;
            }
            controller.logProgress(pos, "in_progress");
            return BlockBreakResult.IN_PROGRESS;
        }
        if (controller.port.isDestroying()) controller.abortPrevious(player, pos, direction);
        if (controller.port.destroyProgress() == 0.0F && localEffects) state.attack(level, pos, player);
        if (manualSound) controller.feedback.playHitSound(player, level, state, pos, true);
        float progress = controller.destroyProgress(state, player, level, pos, miningFeedback);
        // Server breaks on same-tick START+STOP whenever delta >= 0.7, independent of the
        // configurable threshold. Keep this fast path so delta>=0.7 blocks are never dragged
        // down to the hold path (and don't pay a per-tick packet cost either). The session-level
        // The session-level BREAK_BLOCKS_PER_TICK budget (MineToolSession) is the per-tick batch
        // ceiling; here only suppressFastBreak propagates the durability downgrade from
        // continueForMine so the Tweakeroo near-broken-tool protection is never punched through.
        float threshold = MiningInteractionController.completionThreshold(forceDelayedDestroy);
        if (!controller.suppressFastBreak && progress >= threshold
                && controller.stopProgress(progress, state, player, level, pos, miningFeedback) >= threshold) {
            if (!controller.toolSwitchService.reserveForBreak(pos, state)) return BlockBreakResult.BLOCKED;
            if (!localRemoval) controller.feedback.playBreakSound(pos, state);
            controller.sendStart(pos, direction, miningFeedback);
            NetworkUtils.sendPacket(sequence -> {
                if (delayedConfirmation) controller.queuePendingDestroy(pos, localPrediction, miningFeedback);
                if (localRemoval) controller.port.destroyBlock(pos);
                controller.resetDestroyState(player, pos);
                return controller.port.actionPacket(Action.STOP_DESTROY_BLOCK, pos, direction, sequence);
            });
            if (localEffects) level.destroyBlockProgress(player.getId(), pos, -1);
            controller.feedback.resetHitSound();
            return BlockBreakResult.COMPLETED;
        }
        if (!localPrediction) {
            if (!controller.toolSwitchService.reserveForBreak(pos, state)) return BlockBreakResult.BLOCKED;
            // Server-authoritative callers (e.g. bedrock cleanup) need START before STOP so the
            // server tracks this position and can finish a slower break. The client waits for the
            // server update instead of removing the block locally. Cleanup handles several positions
            // per tick, so it cannot hold one mining session open across ticks.
            controller.sendStart(pos, direction, miningFeedback);
            NetworkUtils.sendPacket(sequence -> {
                controller.queuePendingDestroy(pos, false, miningFeedback);
                controller.resetDestroyState(player, pos);
                return controller.port.actionPacket(Action.STOP_DESTROY_BLOCK, pos, direction, sequence);
            });
            level.destroyBlockProgress(player.getId(), pos, controller.destroyStage());
            controller.feedback.resetHitSound();
            return BlockBreakResult.COMPLETED_WAIT;
        }
        // delta < 0.7 with local prediction: open a hold-OPEN session (single server mining slot).
        // Later calls use the current delta and game ticks since this START, then STOP breaks it
        // through the server's accumulated elapsed. This is the only path that avoids
        // the failedToMine queue, which auto-breaks at progress>=1.0 → the 10/s single-slot dead end.
        if (!controller.toolSwitchService.reserveForBreak(pos, state)) return BlockBreakResult.BLOCKED;
        controller.sendStart(pos, direction, miningFeedback);
        controller.activeDestroyPos = pos.immutable();
        controller.activeDestroyStartTick = controller.clientTick();
        controller.activeReservedSlot = InventoryUtils.getSelectedSlot(player.getInventory());
        controller.activeReservedTool = player.getMainHandItem().copy();
        controller.port.isDestroying(true);
        controller.port.destroyPos(pos);
        controller.port.destroyProgress(progress);
        controller.port.destroyingItem(player.getMainHandItem());
        if (localEffects) level.destroyBlockProgress(player.getId(), pos, controller.destroyStage());
        return BlockBreakResult.IN_PROGRESS;
    }
}
