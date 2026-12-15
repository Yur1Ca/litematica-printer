package me.aleksilassila.litematica.printer.printer;

import fi.dy.masa.litematica.util.EasyPlaceUtils;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementPolicy;
import me.aleksilassila.litematica.printer.mixin_extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.printer.ActionManager.ActionSource;
import me.aleksilassila.litematica.printer.printer.ActionManager.SendResult;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.mods.QuickShulkerBridge;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Executes the queued click once its look, held item and placement policy are ready. */
final class QueuedClickDispatch {
    private QueuedClickDispatch() {}

    static SendResult sendQueue(ActionManager manager, @Nullable LocalPlayer player) {
        QueuedClick click = manager.queuedClick;
        if (click == null) {
            return SendResult.NO_QUEUED_ACTION;
        }
        if (player == null) {
            return manager.finish(click, SendResult.NO_PLAYER);
        }
        var runtime = click.source == ActionSource.PRINT ? RuntimeAccess.currentOrNull() : null;
        var guard = runtime == null || click.warehouseTarget != null ? null : runtime.inventorySwitchGuard();
        var printInventory = guard == null ? null : guard.printInventory();
        if (printInventory != null && printInventory.isConflicted()) {
            return manager.finish(click, SendResult.HELD_ITEM_CHANGED);
        }
        if (manager.pistonLookWait == null && manager.shouldDropStaleQueuedClick(player, click)) {
            return manager.finish(click, SendResult.STALE_POSITION);
        }
        var tools = runtime == null || !manager.requiresPistonLookTick(click) ? null : runtime.toolSwitchService();
        if (tools != null || manager.pistonLookWait != null) {
            var lookResult = manager.waitForPistonLook(player, click, tools);
            if (lookResult.isWaiting()) return lookResult;
            if (!lookResult.isSent()) return manager.finish(click, lookResult);
        } else {
            if (!manager.needWaitModifyLook && manager.look != null && manager.shouldSendQueuedLook(manager.look)) {
                NetworkUtils.sendLookPacket(player, manager.look);
                manager.recordQueuedLook(manager.look);
            }
            if (manager.shouldWaitForServerLook(player, click)) {
                manager.needWaitModifyLook = true;
                return SendResult.WAITING_FOR_LOOK;
            }
        }
        if (manager.needWaitModifyLook) {
            manager.needWaitModifyLook = false;
        }
        if (manager.pistonLookWait == null && click.warehouseTarget == null && !ActionManager.isHoldingExpectedItem(player, click)) {
            return manager.finish(click, SendResult.HELD_ITEM_CHANGED);
        }
        if (click.warehouseTarget != null && (click.useProtocol && click.warehouseDesiredState == null
                || click.expectedStackPredicate != null
                || !VoidWarehousePlacementPolicy.supportsItems(click.expectedItems))) {
            return manager.finish(click, SendResult.INTERACTION_REJECTED);
        }
        int reserveAllowance = click.warehouseTarget == null && !click.passiveItemAdjustment
                ? getReserveAllowance(player, click) : Integer.MAX_VALUE;
        if (reserveAllowance <= 0) {
            return manager.finish(click, SendResult.RESERVE_LIMIT);
        }
        Direction direction;
        if (manager.look == null) {
            direction = click.side;
        } else {
            direction = DirectionUtils.getHorizontalDirection(manager.look.yaw);
        }
        Vec3 targetCenter = Vec3.atCenterOf(click.target);
        Vec3 sideOffset = Vec3.atLowerCornerOf(DirectionUtils.getVector(click.side)).scale(0.5);
        Vec3 rotatedHitModifier = click.physicalHitModifier.yRot((direction.toYRot() + 90) % 360).scale(0.5);
        Vec3 physicalHitVec = targetCenter.add(sideOffset).add(rotatedHitModifier);
        Vec3 hitVec = click.useProtocol ? click.hitModifier : physicalHitVec;
        if (click.warehouseTarget == null) QuickShulkerBridge.onMainHandUse(player, !click.passiveItemAdjustment);
        boolean wasSneak = player.isShiftKeyDown();
        if (click.useShift && !wasSneak) {
            manager.setShift(player, true);
        } else if (!click.useShift && wasSneak) {
            manager.setShift(player, false);
        }
        if (click.warehouseTarget != null) {
            boolean sent;
            try {
                // Preserve queue look/sneak ordering, but never predict an inventory-backed use.
                BlockHitResult physicalHit = new BlockHitResult(physicalHitVec, click.side, click.target, false);
                sent = click.warehouseDesiredState == null
                        ? manager.sendWarehousePlacement(click.expectedItems, click.warehouseTarget,
                                physicalHit, click.warehouseExpectedStateId)
                        : manager.sendWarehouseStatePlacement(click.expectedItems, click.warehouseTarget,
                                physicalHit, click.warehouseExpectedStateId, click.warehouseDesiredState);
            } finally {
                manager.restoreShift(player, click, wasSneak);
            }
            return manager.finish(click, sent ? SendResult.SENT : SendResult.INTERACTION_REJECTED);
        }
        if (!(Reference.MINECRAFT.gameMode instanceof MultiPlayerGameModeExtension gameModeExtension)) {
            manager.restoreShift(player, click, wasSneak);
            return manager.finish(click, SendResult.NO_GAME_MODE);
        }

        boolean dispatched = false;
        manager.printerInteractionActive = true;
        manager.easyPlaceProtocolActive = click.useProtocol;
        manager.activeEasyPlacePolicy = click.policy.easyPlaceProtocol();
        boolean litematicaEasyPlaceWasHandling = false;
        litematicaEasyPlaceWasHandling = EasyPlaceUtils.isHandling();
        if (!litematicaEasyPlaceWasHandling) {
            EasyPlaceUtils.setHandling(true);
        }
        try {
            BlockHitResult blockHitResult = new BlockHitResult(hitVec, click.side, click.target, false);
            for (int i = 0; i < click.repeatCount; i++) {
                // Prediction may empty the hand while the backpack still has a surplus.
                if (reserveAllowance <= 0 || (i > 0 && !ActionManager.isHoldingExpectedItem(player, click))) {
                    break;
                }
                boolean interactionAccepted;
                boolean interactionDispatched;
                if (click.waterSurfacePlacement || click.bucketGoal != null) {
                    if (click.bucketGoal != null) {
                        if (!me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement.enabledFor(click.bucketGoal)
                                || !me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement.canPour(
                                player, Reference.MINECRAFT.level, click.target, click.bucketGoal, manager.look)) break;
                    } else if (!me.aleksilassila.litematica.printer.utils.minecraft.WaterSurfacePlacement.canPlace(
                            player, Reference.MINECRAFT.level, click.target, manager.look)) break;
                    try (var send = NetworkUtils.trackUseItem(player.connection.getConnection(), InteractionHand.MAIN_HAND)) {
                        interactionAccepted = gameModeExtension.litematica_printer$useItem(InteractionHand.MAIN_HAND, manager.look)
                                != net.minecraft.world.InteractionResult.FAIL;
                        interactionDispatched = interactionAccepted || send.wasSent();
                        if (printInventory != null) printInventory.placed(send.sequence());
                    }
                } else try (var send = NetworkUtils.trackUseItemOn(
                        player.connection.getConnection(), InteractionHand.MAIN_HAND, blockHitResult)) {
                    interactionAccepted = gameModeExtension.litematica_printer$useItemOn(
                            true, InteractionHand.MAIN_HAND, blockHitResult) != net.minecraft.world.InteractionResult.FAIL;
                    // Vanilla may send USE even when its local prediction returns FAIL.
                    interactionDispatched = interactionAccepted || send.wasSent();
                    if (printInventory != null) printInventory.placed(send.sequence());
                    if (click.useItemOnSent != null && click.repeatCount == 1 && send.sequence() > 0) {
                        click.useItemOnSent.accept(send.sequence());
                    }
                }
                dispatched |= interactionDispatched;
                if (interactionAccepted) {
                    manager.armTaskAnvilScreenSuppression(click);
                }
                if (interactionDispatched && reserveAllowance != Integer.MAX_VALUE) {
                    reserveAllowance--;
                }
            }
        } finally {
            if (!litematicaEasyPlaceWasHandling) {
                EasyPlaceUtils.setHandling(false);
            }
            manager.printerInteractionActive = false;
            manager.easyPlaceProtocolActive = false;
            manager.activeEasyPlacePolicy = false;
            manager.restoreShift(player, click, wasSneak);
        }
        return manager.finish(click, dispatched ? SendResult.SENT : SendResult.INTERACTION_REJECTED);
    }

    private static int getReserveAllowance(LocalPlayer player, QueuedClick click) {
        int reserveCount = click.policy.reserveCount().getAsInt();
        if (reserveCount < 0) return Integer.MAX_VALUE;
        // The selected stack has already passed the item/component gate in sendQueue.
        var held = player.getMainHandItem();
        int heldSurplus = held.getCount() - reserveCount;
        if (heldSurplus > 0 && heldSurplus >= click.repeatCount) return heldSurplus;
        return InventoryUtils.getConsumableSurplus(
                player, held, click.expectedStackPredicate, reserveCount);
    }
}
