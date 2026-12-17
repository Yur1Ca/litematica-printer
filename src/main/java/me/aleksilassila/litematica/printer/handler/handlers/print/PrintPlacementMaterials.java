package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.MaterialSelector;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LeavesBlock;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** Resolves a placement hand, requesting missing materials only when the current dispatch permits it. */
final class PrintPlacementMaterials {
    private PrintPlacementMaterials() {}

    private static final Consumer<Item[]> SKIP_MATERIAL_REQUEST = items -> {};

    /** Filter local stock only. A plain leaf action can still use warehouse direct placement. */
    static @Nullable Predicate<ItemStack> inventoryPredicate(SchematicBlockContext context, Action action, Item[] items) {
        var required = action.getRequiredStackPredicate();
        if (required != null || !(context.requiredState.getBlock() instanceof LeavesBlock leaf)
                || items.length != 1 || items[0] != leaf.asItem()) return required;
        return stack -> stack.is(leaf.asItem()) && !MaterialRequest.isNaturalLeafStack(stack);
    }

    static PrintPlacementResult prepare(PrintPlacementPlan plan, @Nullable Item boxedFallback,
                                        boolean emptyHandAdjustment, boolean useSwappedHand) {
        var executor = plan.executor();
        var context = plan.context();
        var action = plan.action();
        var taskAction = plan.taskAction();
        var requiredItems = plan.requiredItems();
        var requiredStackPredicate = plan.requiredStackPredicate();
        var player = plan.player();
        boolean warehousePlace = plan.warehousePlace();

        // Finish this dispatch tick without putting a new box transaction in front of the next device step.
        boolean ordinaryMaterial = action.getRequiredStackPredicate() == null;
        boolean deferWithdrawal = !warehousePlace && taskAction == null && ordinaryMaterial
                && executor.hudStats.sentIntermediatePrintStepThisTick() && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && !executor.materialRequests.isBusy();
        if (boxedFallback != null) {
            if (deferWithdrawal) return PrintPlacementResult.withdrawalDeferred();
            if (executor.inventorySwitchGuard.isWaiting()) {
                executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
                return PrintPlacementResult.deferred(executor.materialRequests.blocksPrinterWhilePending());
            }
            var reservation = executor.materialRequests.requestFromCarriedBox(boxedFallback,
                    Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? context.client.player : null);
            boolean pending = reservation.state() == MaterialReservation.State.PENDING;
            executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT,
                    pending ? HudStatus.WAITING_RETRIEVAL : HudStatus.MISSING_MATERIAL);
            executor.missingMaterials.recordMissing(requiredItems, requiredStackPredicate,
                    action.getRequiredCreativeStack(), context.level.getGameTime());
            return PrintPlacementResult.materialUnavailable(pending && executor.materialRequests.blocksPrinterWhilePending());
        }
        boolean reserveItems = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        int reserveCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        long previousSwitch = warehousePlace ? -1L : executor.inventorySwitchGuard.receipt();
        boolean itemReady;
        if (warehousePlace) {
            itemReady = true;
        } else if (ordinaryMaterial) {
            itemReady = MaterialSelector.switchToItems(context.client.player, requiredItems, reserveItems ? reserveCount : -1,
                    MaterialRequest.Source.PRINT, deferWithdrawal ? SKIP_MATERIAL_REQUEST : executor.onMissingItems,
                    useSwappedHand, requiredStackPredicate);
        } else {
            itemReady = reserveItems
                    ? InventoryUtils.switchToMatchingStackWithReserve(
                            context.client.player,
                            requiredStackPredicate,
                            action.getRequiredCreativeStack(),
                            reserveCount
                    )
                    : InventoryUtils.switchToMatchingStack(
                            context.client.player,
                            requiredStackPredicate,
                            action.getRequiredCreativeStack()
                    );
        }
        boolean passiveItemAdjustment = !itemReady && emptyHandAdjustment && requiredStackPredicate == null
                && !player.isSecondaryUseActive() && !executor.inventorySwitchGuard.isWaiting()
                && selectPassiveItem(player);
        if (!itemReady && !passiveItemAdjustment) {
            if (executor.inventorySwitchGuard.isWaiting()) {
                executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
                // A local switch fences other swaps. An active inventory provider can also own the whole printer.
                boolean stop = PrintPlacementPlan.shouldStopAfterTaskAction(taskAction) || executor.materialRequests.blocksPrinterWhilePending();
                if (executor.inventorySwitchGuard.receipt() != previousSwitch) {
                    return new PrintPlacementResult(false, stop, PrintPlacementResult.TaskEvent.HAND_SWITCHED, -1);
                }
                return PrintPlacementResult.deferred(stop);
            }
            if (deferWithdrawal) return PrintPlacementResult.withdrawalDeferred();
            boolean retrievalPending = executor.actionBroker.isResourceHeld(ResourceLease.INVENTORY);
            ItemStack reserveBlockedStack = reserveItems && !retrievalPending
                    ? InventoryUtils.findReserveBlockedStack(
                            context.client.player,
                            requiredItems,
                            requiredStackPredicate,
                            reserveCount
                    )
                    : ItemStack.EMPTY;
            if (retrievalPending) {
                if (!executor.materialRequests.isBusy()) {
                    executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.MISSING_MATERIAL);
                    executor.missingMaterials.recordMissing(
                            requiredItems,
                            requiredStackPredicate,
                            action.getRequiredCreativeStack(),
                            context.level.getGameTime()
                    );
                    return PrintPlacementResult.failure(false, PrintPlacementPlan.shouldStopAfterTaskAction(taskAction));
                }
                executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_RETRIEVAL);
                // The HUD describes what is currently absent from the player inventory. Keep the
                // requirement visible while an external material provider is working; tick() removes it
                // as soon as the requested stack actually arrives.
                executor.missingMaterials.recordMissing(
                        requiredItems,
                        requiredStackPredicate,
                        action.getRequiredCreativeStack(),
                        context.level.getGameTime()
                );
            } else if (reserveBlockedStack.isEmpty()) {
                executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.MISSING_MATERIAL);
                executor.missingMaterials.recordMissing(
                        requiredItems,
                        requiredStackPredicate,
                        action.getRequiredCreativeStack(),
                        context.level.getGameTime()
                );
            } else {
                executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.RESERVE_LIMIT);
                executor.showReserveNotice(context, reserveBlockedStack);
            }
            if (retrievalPending) {
                // 换槽或外部取货只是暂时未就绪。多阶段任务必须保留当前阶段，
                // 否则破冰放水会在材料到达前被当成永久失败并丢失目标。
                return PrintPlacementResult.materialUnavailable(executor.materialRequests.blocksPrinterWhilePending());
            }
            // 真正缺少材料属于无效放置，不应消耗每 tick 的有效放置预算。
            // 对多阶段任务也不能停止整轮；调度器会仅暂停当前任务，等待背包增加材料。
            return PrintPlacementResult.materialUnavailable(false);
        }
        executor.missingMaterials.resolve(requiredItems, requiredStackPredicate);
        if (!warehousePlace && !passiveItemAdjustment && (!InventoryUtils.isHoldingAnyItem(context.client.player, requiredItems)
                || requiredStackPredicate != null
                && !requiredStackPredicate.test(context.client.player.getMainHandItem()))) {
            executor.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
            return PrintPlacementResult.deferred(true);
        }
        return plan.send(passiveItemAdjustment);
    }

    /** Pure availability check: a failed warehouse request must not start a legacy withdrawal. */
    static boolean hasLocalMaterial(SchematicBlockContext context, Item[] requiredItems,
                                            @Nullable Predicate<ItemStack> requiredStackPredicate) {
        var player = context.client.player;
        if (player == null) return false;
        int reserveCount = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue()
                ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (!InventoryUtils.isMaterialSlot(slot)) continue;
            ItemStack stack = inventory.getItem(slot);
            if (!VoidWarehouseTriggerItem.isUsableAsMaterial(stack)) continue;
            boolean accepted = requiredStackPredicate != null && requiredStackPredicate.test(stack);
            if (requiredStackPredicate == null) {
                for (Item item : requiredItems) {
                    if (stack.is(item)) { accepted = true; break; }
                }
            }
            if (accepted && InventoryUtils.getConsumableSurplus(player, stack, requiredStackPredicate, reserveCount) > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean selectPassiveItem(LocalPlayer player) {
        if (InventoryUtils.isPassiveInteractionItem(player.getMainHandItem())) return true;
        var inventory = player.getInventory();
        for (int slot = 0; Inventory.isHotbarSlot(slot); slot++) {
            if (InventoryUtils.isPassiveInteractionItem(inventory.getItem(slot))) {
                InventoryUtils.setHotbarSlot(slot, inventory);
                return true;
            }
        }
        return false;
    }
}
