package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.RedstoneWireGuide;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementNetwork;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.printer.action.BucketPlacementAction;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.printer.action.IronTrapdoorDebugAction;
import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Inputs captured before switching hands. Deferred sends must refer to the original target and player. */
record PrintPlacementPlan(
        PrintPlacementExecutor executor,
        SchematicBlockContext context,
        Action action,
        @Nullable PrintTaskAction taskAction,
        @Nullable Runnable onDeferredCancel,
        BlockPos blockPos,
        LocalPlayer player,
        Item[] requiredItems,
        @Nullable Predicate<ItemStack> requiredStackPredicate,
        boolean warehousePlace,
        boolean diodeAdjustment,
        boolean wireAdjustment,
        Direction side,
        @Nullable BooleanSupplier collisionFree,
        @Nullable Vec3 hitModifier,
        int rejectedIceNonce
) {
    PrintPlacementResult send(boolean passiveItemAdjustment) {
        boolean useShift = useShiftForPlacement();
        if (!action.queueAction(executor.actionBroker, blockPos, side, useShift, context.client.player, requiredItems)) {
            executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.ACTION_QUEUE_BUSY);
            return PrintPlacementResult.cancelled(true);
        }
        if ((diodeAdjustment || wireAdjustment) && !executor.actionBroker.setQueueValidity(() ->
                context.client.level == context.level && context.client.player == player
                && executor.litematica.schematicWorld() == context.schematic
                && context.schematic.getBlockState(blockPos) == context.requiredState
                && ConfigUtils.canInteracted(blockPos)
                && !executor.hudStats.isPrintPlacementPending(blockPos)
                && (wireAdjustment
                    ? RedstoneWireGuide.canToggleIsolatedWire(context, context.level.getBlockState(blockPos))
                    : BlockMatchResult.matchesPlacementConfirmation(context.currentState, context.level.getBlockState(blockPos))))) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if (passiveItemAdjustment && !executor.actionBroker.usePassiveItemForAdjustment()) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if (taskAction instanceof WaterPrintTask.IcePlacement ice
                && !executor.actionBroker.setQueueValidity(() -> canSendIce(ice))) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if (action instanceof BucketPlacementAction bucket && !executor.actionBroker.setQueueValidity(() ->
                context.client.level == context.level && context.client.player == player
                && executor.litematica.schematicWorld() == context.schematic
                && context.schematic.getBlockState(blockPos).equals(context.requiredState)
                && ConfigUtils.canInteracted(blockPos)
                && !executor.hudStats.isPrintPlacementPending(blockPos)
                && bucket.isReady(context, executor.fluidContainment, executor.hudStats))) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        executor.actionBroker.setExpectedStackPredicate(requiredStackPredicate);
        if (warehousePlace && !(hitModifier == null
                ? executor.actionBroker.setWarehousePlacement(blockPos, Block.getId(context.currentState))
                : executor.actionBroker.setWarehouseStatePlacement(blockPos, Block.getId(context.currentState), context.requiredState))) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if ((warehousePlace || collisionFree != null) && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            // A queued stair still needs the same source and schematic when rotation finishes.
            if ((rejectedIceNonce > 0 && !executor.actionBroker.setWarehouseRejectedIceNonce(rejectedIceNonce))
                    || !executor.actionBroker.setQueueValidity(() -> executor.litematica.schematicWorld() == context.schematic
                            && placement.canSend(context) && (collisionFree == null || collisionFree.getAsBoolean()))) {
                executor.actionBroker.cancelQueue();
                return PrintPlacementResult.cancelled(false);
            }
        }
        if (action instanceof IronTrapdoorDebugAction debug
                && !executor.actionBroker.setQueueValidity(() ->
                        context.client.player == player
                        && executor.litematica.schematicWorld() == context.schematic
                        && ConfigUtils.canInteracted(blockPos)
                        && !executor.hudStats.isPrintPlacementPending(blockPos)
                        && debug.canSend(context))) {
            executor.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        int[] diodeSequence = !warehousePlace && (diodeAdjustment || taskAction == null && !(action instanceof ClickAction)
                && (context.requiredState.is(Blocks.REPEATER) || context.requiredState.is(Blocks.COMPARATOR)))
                ? new int[1] : null;
        if (!warehousePlace && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            executor.actionBroker.onQueuedUseItemOnSent(sequence -> placement.onLocalPrediction(context, sequence));
        } else if (diodeSequence != null) {
            executor.actionBroker.onQueuedUseItemOnSent(sequence -> diodeSequence[0] = sequence);
        }
        PlayerLook look = action.getPlayerLook();
        if (hitModifier != null && !passiveItemAdjustment && !(action instanceof IronTrapdoorDebugAction)) {
            executor.actionBroker.useProtocolHitModifier(hitModifier);
            if (look != null && action.getClass() == Action.class && taskAction == null && !warehousePlace
                    && context.currentState.isAir() && executor.litematica.canOmitPlacementLook(context.requiredState)) {
                look = null;
            }
        }
        if (action.requiresExactLook()) {
            executor.actionBroker.setWaitForHorizontalLook(false);
            executor.actionBroker.setLook(look);
        } else {
            executor.actionBroker.setLook(adjustHorizontalLook(look, context));
        }
        executor.actionBroker.setNeedWaitModifyLookFromAction(action.isNeedWaitModifyLook());
        boolean consumedEffectiveExecution = action.isConsumeEffectiveExecution();
        int cooldownTicks = action.getCooldownTicksOverride() >= 0
                ? action.getCooldownTicksOverride()
                : ConfigUtils.getPlaceCooldown();
        AtomicBoolean deferred = new AtomicBoolean(false);
        Item inventoryMaterial = warehousePlace ? null : passiveItemAdjustment ? Items.AIR : player.getMainHandItem().getItem();
        boolean signPlacement = context.requiredState.getBlock() instanceof SignBlock;
        if (signPlacement) {
            executor.actionBroker.armPrintSignEdit(blockPos);
        }
        executor.actionBroker.setQueueCompletionListener(sendResult -> {
            if (!deferred.get()) {
                return;
            }
            if (sendResult.isSent()) {
                recordPlacementSent(inventoryMaterial,
                        diodeSequence == null ? 0 : diodeSequence[0]);
                if (cooldownTicks > 0) {
                    executor.cooldownUtils.setCooldown(
                            context.level,
                            PrintHandler.NAME,
                            blockPos,
                            cooldownTicks
                    );
                }
                if (taskAction != null) {
                    taskAction.onSuccess(context, action);
                }
            } else {
                if (signPlacement) {
                    executor.actionBroker.cancelPrintSignEdit(blockPos);
                }
                if (sendResult == ActionPort.SendResult.RESERVE_LIMIT) {
                    executor.showReserveNotice(context, context.client.player.getMainHandItem());
                }
                executor.hudStats.recordDeferred(
                        HudStatsManager.Mode.PRINT,
                        describeSendFailure(sendResult)
                );
                if (taskAction != null) {
                    taskAction.onCancelled(context, action);
                } else if (onDeferredCancel != null) {
                    onDeferredCancel.run();
                }
            }
        });

        ActionPort.SendResult sendResult = executor.actionBroker.sendQueue(context.client.player);
        if (sendResult.isWaiting()) {
            deferred.set(true);
            executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_LOOK);
            return new PrintPlacementResult(
                    consumedEffectiveExecution,
                    true,
                    PrintPlacementResult.TaskEvent.QUEUED,
                    -1
            );
        }
        if (!sendResult.isSent()) {
            if (signPlacement) {
                executor.actionBroker.cancelPrintSignEdit(blockPos);
            }
            if (sendResult == ActionPort.SendResult.RESERVE_LIMIT) {
                executor.showReserveNotice(context, context.client.player.getMainHandItem());
            }
            executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, describeSendFailure(sendResult));
            return PrintPlacementResult.cancelled(true);
        }

        recordPlacementSent(inventoryMaterial,
                diodeSequence == null ? 0 : diodeSequence[0]);

        return new PrintPlacementResult(
                consumedEffectiveExecution,
                shouldStopAfterTaskAction(taskAction),
                PrintPlacementResult.TaskEvent.SUCCESS,
                cooldownTicks
        );
    }

    private void recordPlacementSent(@Nullable Item inventoryMaterial, int sequence) {
        executor.fluidContainment.invalidate(context.blockPos);
        executor.protectMaterial(context, inventoryMaterial);
        me.aleksilassila.litematica.printer.render.OperationHighlights.emit(context.blockPos,
                action instanceof me.aleksilassila.litematica.printer.printer.action.ClickAction
                        ? me.aleksilassila.litematica.printer.enums.HighlightType.ADJUST
                        : me.aleksilassila.litematica.printer.enums.HighlightType.PLACE);
        if (context.requiredState.getBlock() instanceof SignBlock) {
            executor.actionBroker.confirmPrintSignEditSent(context.blockPos);
        }
        if (action instanceof IronTrapdoorDebugAction debug) debug.recordSent(context);
        if (diodeAdjustment) {
            executor.hudStats.trackDiodeStep(context.blockPos, context.requiredState, context.currentState, sequence);
        } else executor.hudStats.trackExpectedBlockState(
                HudStatsManager.Mode.PRINT,
                context.blockPos,
                expectedBlockState(),
                taskAction,
                taskAction == null && !(action instanceof ClickAction) && !context.currentState.is(context.requiredState.getBlock()),
                sequence
        );
        if (inventoryMaterial == null && taskAction instanceof WaterPrintTask.IcePlacement ice) {
            ice.awaitWarehouseResult(VoidWarehousePlacementNetwork.onIceRequestRejected(context.blockPos, nonce -> {
                executor.hudStats.discardPrintPlacement(context.blockPos, ice);
                ice.onRejected(context, nonce);
            }));
        } else if (inventoryMaterial == null && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            VoidWarehousePlacementNetwork.onCurrentRequestRejected(context.blockPos, () -> {
                executor.hudStats.discardPrintPlacement(context.blockPos, placement);
                placement.onRejected(context);
            });
        }
        executor.hudStats.recordRateUnit(HudStatsManager.Mode.PRINT, 1);
        executor.hudStats.recordStatus(HudStatsManager.Mode.PRINT, HudStatus.RUNNING);
        if (context.requiredState.getBlock() instanceof FallingBlock) {
            executor.fallingPlacements.mark(
                    context.blockPos,
                    context.requiredState,
                    context.currentState,
                    context.level.getGameTime()
            );
        }
    }

    private BlockState expectedBlockState() {
        if (action instanceof IronTrapdoorDebugAction debug) return debug.expectedStep();
        if (taskAction != null) return taskAction.expectedBlockState(context, action);
        if (action instanceof BucketPlacementAction) return BucketPlacement.expectedAfterPour(context);
        return context.requiredState;
    }

    private static String describeSendFailure(ActionPort.SendResult result) {
        return switch (result) {
            case STALE_POSITION -> HudStatus.MOVED_STALE;
            case HELD_ITEM_CHANGED -> HudStatus.HELD_ITEM_CHANGED;
            case RESERVE_LIMIT -> HudStatus.RESERVE_LIMIT;
            case NO_PLAYER, NO_GAME_MODE -> HudStatus.CLIENT_NOT_READY;
            case INTERACTION_REJECTED -> HudStatus.INTERACTION_REJECTED;
            case NO_QUEUED_ACTION -> HudStatus.ACTION_NOT_QUEUED;
            default -> HudStatus.ACTION_NOT_SENT;
        };
    }

    private boolean canSendIce(WaterPrintTask.IcePlacement ice) {
        if (context.client.player != player || executor.litematica.schematicWorld() != context.schematic
                || !ice.canSend(context)) return false;
        BlockPos support = blockPos.relative(side);
        return (!Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()
                || WaterPlacementRules.canReachIceFace(player, support, side.getOpposite()))
                && Action.isUsableSupport(context.level, support, context.level.getBlockState(support))
                && collisionFree.getAsBoolean();
    }

    private boolean useShiftForPlacement() {
        Block block = context.requiredState.getBlock();
        if (action.getClass() == Action.class && action.getShift() == null && taskAction == null
                && !warehousePlace && context.currentState.isAir() && requiredItems.length == 1
                && requiredItems[0] == block.asItem()) {
            boolean support = action.clicksSupportBlock();
            if (!player.isShiftKeyDown()) {
                // A direct air click never uses the adjacent device.
                if (!support) return Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue();
            } else if (canKeepShift(block) && (!support
                    || context.level.getBlockState(blockPos.relative(side)).getBlock().getClass() == Block.class)) {
                return true;
            }
        }
        return getUseShift(context, action, side, requiredItems);
    }

    private boolean canKeepShift(Block block) {
        // A look wait could outlive the physical key press.
        if (action.isNeedWaitModifyLook() && hitModifier == null) return false;
        return requiredItems[0].getClass() == BlockItem.class
                && (block.getClass() == Block.class || block == Blocks.OBSERVER || block == Blocks.RAIL
                || block == Blocks.POWERED_RAIL || block == Blocks.DETECTOR_RAIL || block == Blocks.ACTIVATOR_RAIL);
    }

    private static boolean getUseShift(SchematicBlockContext context, Action action, Direction side, Item[] items) {
        if (action.getShift() != null) {
            return action.getShift();
        }
        // 借用备选支撑时避免误触已有设备。造水用的临时冰沿用原逻辑。
        Block block = context.requiredState.getBlock();
        if (action.getClass() == Action.class && action.clicksSupportBlock() && items.length == 1 && items[0] == block.asItem()) {
            if ((block instanceof StairBlock || block instanceof TrapDoorBlock) && side.getAxis().isHorizontal()) return true;
            if (block instanceof AbstractFurnaceBlock && side != context.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING)
                    || (block instanceof BarrelBlock || block instanceof DispenserBlock)
                    && side != context.requiredState.getValue(BlockStateProperties.FACING)) return true;
        }
        return (Implementation.isInteractive(context.level.getBlockState(context.blockPos.relative(side)).getBlock())
                && !(action instanceof ClickAction))
                || Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue();
    }

    @Nullable
    private PlayerLook adjustHorizontalLook(@Nullable PlayerLook playerLook, SchematicBlockContext context) {
        if (playerLook == null) {
            return null;
        }
        Direction primaryLookDirection = DirectionUtils.orderedByNearest(playerLook.getYaw(), playerLook.getPitch())[0];
        if (primaryLookDirection.getAxis().isHorizontal()) {
            float currentPitch = context.client.player.getXRot();
            currentPitch = Math.max(-40.0F, Math.min(40.0F, currentPitch));
            executor.actionBroker.setWaitForHorizontalLook(false);
            return new PlayerLook(playerLook.getYaw(), currentPitch);
        }
        return playerLook;
    }

    static boolean shouldStopAfterTaskAction(@Nullable PrintTaskAction taskAction) {
        return taskAction != null && taskAction.stopIterationAfterAction();
    }
}
