package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskAction;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/** Runs a selected action and reconciles its workflow with inventory recovery and later ticks. */
final class PrintIterationActions {
    private PrintIterationActions() {}

    static void executeIteration(PrintHandler print, BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        PrintTaskAction taskAction = print.printTaskAction;
        PrintPlacementResult result;
        BlockPos deferredOrigin = blockPos.immutable();
        print.executingPlacement = true;
        try {
            result = print.placementExecutor.execute(print.ctx, print.action, taskAction,
                    taskAction == null ? inventoryRecoveryContinuation(print) : null,
                    taskAction == null ? () -> print.targets.onDeferredCancelled(deferredOrigin) : null);
        } finally {
            print.executingPlacement = false;
        }
        if (result.taskEvent() == PrintPlacementResult.TaskEvent.SUCCESS
                || result.taskEvent() == PrintPlacementResult.TaskEvent.HAND_SWITCHED) print.invalidateInventoryHints();
        if (result.taskEvent() == PrintPlacementResult.TaskEvent.FAILURE) {
            me.aleksilassila.litematica.printer.render.OperationHighlights.emit(blockPos,
                    me.aleksilassila.litematica.printer.enums.HighlightType.FAILED);
        }
        print.targets.onResult(blockPos, result, taskAction != null);
        if (taskAction == null) {
            if (result.taskEvent() == PrintPlacementResult.TaskEvent.HAND_SWITCHED) {
                print.targets.waitForHandSwitch(blockPos, print.level().getGameTime(), print.inventorySwitchGuard.receipt());
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.MATERIAL_UNAVAILABLE) {
                Item[] materials = print.action.getRequiredItems(print.ctx.requiredState.getBlock());
                boolean noItems = materials == null || materials.length == 0;
                if (print.action.getRequiredStackPredicate() == null && (noItems || materials.length == 1 && materials[0] == Items.AIR)) {
                    print.targets.waitForEmptyHand(blockPos, print.level().getGameTime());
                } else {
                    BlockPos origin = blockPos.immutable();
                    boolean queuedWithoutLease = !noItems && print.placementExecutor.guardUnopenedPrint(materials, () -> {
                        if (print.canReach(origin) && print.inSelection(origin)) return true;
                        print.targets.releaseUnopenedWithdrawal(origin);
                        return false;
                    });
                    print.targets.waitForMaterial(blockPos, print.level().getGameTime(), result.skipIteration(), materials, queuedWithoutLease);
                }
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.WITHDRAWAL_DEFERRED) {
                print.targets.deferUntil(blockPos, print.level().getGameTime() + 1L);
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.WORLD_BLOCKED) {
                print.targets.deferUntil(blockPos, print.level().getGameTime() + 4L);
            }
        }
        if (!result.consumedEffectiveExecution()) {
            print.consumeExecution(false);
        }
        if (taskAction != null) {
            applyTaskEvent(print, taskAction, result);
        }
        if (result.skipIteration()) {
            skipIteration.set(true);
        }
        if (result.cooldownTicks() >= 0) {
            print.setBlockPosCooldown(blockPos, result.cooldownTicks());
        }
    }

    private static @Nullable Runnable inventoryRecoveryContinuation(PrintHandler print) {
        if (!(print.action instanceof ClickAction)
                || !print.ctx.requiredState.is(Blocks.REPEATER) && !print.ctx.requiredState.is(Blocks.COMPARATOR)
                    && !print.ctx.requiredState.is(Blocks.REDSTONE_WIRE)
                || !print.inventorySwitchGuard.printInventory().isConflicted()
                || print.hudStats().confirmedDeviceTarget(print.ctx.blockPos) != print.ctx.requiredState) return null;
        SchematicBlockContext context = print.ctx;
        Action adjustment = print.action;
        LocalPlayer player = print.player();
        long tick = context.level.getGameTime();
        return () -> resumeRecoveredAdjustment(print, context, adjustment, player, tick);
    }

    private static void resumeRecoveredAdjustment(PrintHandler print, SchematicBlockContext context, Action adjustment, LocalPlayer player, long tick) {
        // The interrupted iteration already admitted this adjustment to its budget for this tick.
        if (print.ctx != context || print.action != adjustment || print.printTaskAction != null
                || print.mc().level != context.level || print.mc().player != player || print.mc().gameMode != print.gameMode()
                || print.mc().getConnection() != print.connection() || context.level.getGameTime() != tick
                //#if MC > 260100
                //$$ || print.mc().gui.screen() != null
                //#else
                || print.mc().screen != null
                //#endif
                || !ConfigUtils.isEnable() || !ConfigUtils.isPrintMode()
                || print.litematica().schematicWorld() != context.schematic
                || player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()
                || print.actionBroker().isResourceHeld(ResourceLease.INVENTORY)
                || print.actionBroker().isResourceHeld(ResourceLease.MAIN_HAND)
                || print.actionBroker().isResourceHeld(ResourceLease.CONTAINER)
                || print.actionBroker().isResourceHeld(ResourceLease.LOOK)
                || print.actionBroker().isResourceHeld(ResourceLease.INTERACTION)) return;
        BlockPos pos = context.blockPos;
        PrinterBox scope = print.playerInteractionBox.get();
        if (scope == null || !print.canReach(pos) || !print.inSelection(pos)
                || !print.inSchematic(pos) || print.scanSources(scope).stream().noneMatch(box -> box.contains(pos))
                || print.hudStats().confirmedDeviceTarget(pos) != context.requiredState
                || !canContinueConfirmedDevice(print, pos, context.requiredState, context.schematic)
                || !BlockMatchResult.matchesPlacementConfirmation(context.currentState, context.level.getBlockState(pos))) return;
        print.executeIteration(pos, new AtomicReference<>(false));
    }

    private static void applyTaskEvent(PrintHandler print, PrintTaskAction taskAction, PrintPlacementResult result) {
        switch (result.taskEvent()) {
            case SUCCESS -> print.printTasks.onActionSuccess(taskAction, print.ctx, print.action);
            case QUEUED -> print.printTasks.onActionQueued(taskAction, print.ctx, print.action);
            case DEFERRED, HAND_SWITCHED, WITHDRAWAL_DEFERRED -> print.printTasks.onActionDeferred(print.ctx);
            case CANCELLED -> print.printTasks.onActionCancelled(taskAction, print.ctx, print.action);
            case MATERIAL_UNAVAILABLE -> print.printTasks.onMaterialUnavailable(print.ctx, result.skipIteration(),
                    print.action.getRequiredItems(print.ctx.requiredState.getBlock()));
            case WORLD_BLOCKED -> {
                // Falling blocks are ordinary targets, not multi-stage workflow actions.
            }
            case FAILURE -> print.printTasks.onActionFailure(taskAction, print.ctx, print.action);
        }
    }

    static boolean canContinueConfirmedDevice(PrintHandler print, BlockPos pos, BlockState expected, @Nullable WorldSchematic schematic) {
        return schematic != null && schematic.getBlockState(pos) == expected
                && print.hudStats().matchesConfirmedDeviceState(pos, print.level().getBlockState(pos));
    }
}
