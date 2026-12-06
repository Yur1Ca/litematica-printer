package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.RedstoneWireGuide;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.integration.quickshulker.CarriedShulkerStock;
import it.unimi.dsi.fastutil.objects.Reference2LongLinkedOpenHashMap;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.MaterialSelector;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.MessageUtils;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementNetwork;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementPolicy;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.item.ItemStack;

public final class PrintPlacementExecutor {
    private final ActionPort actionBroker;
    private final CooldownUtils cooldownUtils;
    private final InventorySwitchGuard inventorySwitchGuard;
    private final HudStatsManager hudStats;
    private final MissingMaterialTracker missingMaterials;
    private final LitematicaAdapter litematica;
    private final FallingPlacementTracker fallingPlacements;
    private final MaterialRequestCoordinator materialRequests;
    private final CarriedShulkerStock carriedBoxes = new CarriedShulkerStock();
    private final Set<List<Item>> unavailableThisPass = new HashSet<>();
    private final Consumer<Item[]> onMissingItems = this::requestMissingItems;
    private final Reference2LongLinkedOpenHashMap<Item> protectedUntil = new Reference2LongLinkedOpenHashMap<>();
    private static final int PLAYER_STORAGE_SLOTS = 36;
    private static final Item[] EMPTY_HAND_ITEMS = {Items.AIR};
    private static final Consumer<Item[]> SKIP_MATERIAL_REQUEST = items -> {};
    private static final long RESERVE_NOTICE_COOLDOWN_TICKS = 100L;
    private long lastReserveNoticeTick = Long.MIN_VALUE;

    public PrintPlacementExecutor(
            ActionPort actionBroker,
            CooldownUtils cooldownUtils,
            InventorySwitchGuard inventorySwitchGuard,
            HudStatsManager hudStats,
            MissingMaterialTracker missingMaterials,
            LitematicaAdapter litematica,
            FallingPlacementTracker fallingPlacements,
            MaterialRequestCoordinator materialRequests
    ) {
        this.actionBroker = actionBroker;
        this.cooldownUtils = cooldownUtils;
        this.inventorySwitchGuard = inventorySwitchGuard;
        this.hudStats = hudStats;
        this.missingMaterials = missingMaterials;
        this.litematica = litematica;
        this.fallingPlacements = fallingPlacements;
        this.materialRequests = materialRequests;
    }

    public boolean guardUnopenedPrint(Item[] materials, BooleanSupplier stillReachable) {
        return this.materialRequests.guardUnopenedPrint(materials, stillReachable);
    }

    public PrintPlacementResult execute(SchematicBlockContext context, Action action, @Nullable PrintTaskAction taskAction) {
        return this.execute(context, action, taskAction, null, null);
    }

    public PrintPlacementResult execute(SchematicBlockContext context, Action action, @Nullable PrintTaskAction taskAction,
                                        @Nullable Runnable afterInventoryRecovery) {
        return this.execute(context, action, taskAction, afterInventoryRecovery, null);
    }

    public PrintPlacementResult execute(SchematicBlockContext context, Action action, @Nullable PrintTaskAction taskAction,
                                        @Nullable Runnable afterInventoryRecovery,
                                        @Nullable Runnable onDeferredCancel) {
        BlockPos blockPos = context.blockPos;
        if (Configs.Placement.FALLING_CHECK.getBooleanValue() && context.requiredState.getBlock() instanceof FallingBlock) {
            BlockPos downPos = blockPos.below();
            if (FallingBlock.isFree(context.level.getBlockState(downPos))) {
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.FALLING_NO_SUPPORT);
                MessageUtils.setOverlayMessage(I18n.FALLING_BLOCK_NO_SUPPORT.getName(context.requiredBlockName().getString()));
                // Do not hot-retry an unchanged unsupported column. PRINT invalidation expands a
                // support block update to its neighbours, so this target is discovered again as
                // soon as the block below changes while unrelated columns keep printing.
                return PrintPlacementResult.worldBlocked();
            }
        }

        boolean checkIceSupportReach = taskAction instanceof WaterPrintTask.IcePlacement
                && Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue();
        Direction preferredSide = checkIceSupportReach
                ? action.getValidSide(context.level, blockPos, context.client.player)
                : action.getValidSide(context.level, blockPos);
        if (preferredSide == null) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            // A missing neighbour blocks only this position. Other targets can still place this tick.
            return PrintPlacementResult.failure(false, false);
        }

        Item[] requiredItems = normalizeRequiredItems(action.getRequiredItems(context.requiredState.getBlock()));
        Predicate<ItemStack> requiredStackPredicate = action.getRequiredStackPredicate();
        boolean deviceClick = taskAction == null && action.getClass() == ClickAction.class;
        boolean diodeAdjustment = deviceClick && requiredItems == EMPTY_HAND_ITEMS
                && (context.requiredState.is(Blocks.REPEATER) || context.requiredState.is(Blocks.COMPARATOR))
                && context.currentState.is(context.requiredState.getBlock())
                && context.requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING)
                    == context.currentState.getValue(BlockStateProperties.HORIZONTAL_FACING)
                && !BlockMatchResult.matchesPlacement(context.requiredState, context.currentState);
        boolean wireAdjustment = deviceClick && context.requiredState.is(Blocks.REDSTONE_WIRE)
                && context.currentState.is(Blocks.REDSTONE_WIRE);
        boolean emptyHandAdjustment = diodeAdjustment || wireAdjustment && requiredItems.length == 1 && requiredItems[0] == Items.AIR;
        Vec3 hitModifier = this.litematica.usePrecisionPlacement(blockPos, context.requiredState);
        boolean warehouseConfigured = Configs.Special.VOID_WAREHOUSE_DIRECT_PLACE.getBooleanValue();
        boolean warehouseEligible = warehouseConfigured && VoidWarehousePlacementPolicy.supports(action, requiredItems, hitModifier);
        if (warehouseEligible && VoidWarehousePlacementNetwork.isNegotiating()) {
            // Do not withdraw a legacy stack while the first capability reply is still on its way.
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_RETRIEVAL);
            return PrintPlacementResult.deferred(false);
        }
        boolean warehouseSupported = warehouseEligible && (hitModifier == null
                ? VoidWarehousePlacementNetwork.isAvailable() : VoidWarehousePlacementNetwork.isStatePlacementSupported());
        int rejectedIceNonce = warehouseSupported && taskAction instanceof WaterPrintTask.FinalPlacement placement
                && requiredItems.length == 1 && requiredItems[0] == context.requiredState.getBlock().asItem()
                ? placement.rejectedIceNonce(context) : 0;
        VoidWarehousePlacementPolicy.Route warehouseRoute = warehouseSupported
                ? VoidWarehousePlacementNetwork.route(requiredItems, blockPos, rejectedIceNonce)
                : VoidWarehousePlacementPolicy.Route.INVENTORY;
        if (warehouseRoute != VoidWarehousePlacementPolicy.Route.DIRECT && this.inventorySwitchGuard != null
                && this.inventorySwitchGuard.printInventory().isConflicted()) {
            this.inventorySwitchGuard.printInventory().requestRecovery(this.actionBroker,
                    emptyHandAdjustment ? afterInventoryRecovery : null);
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
            return PrintPlacementResult.deferred(true);
        }
        Item boxedFallback = null;
        if (warehouseRoute == VoidWarehousePlacementPolicy.Route.MATERIAL_UNAVAILABLE) {
            if (!VoidWarehousePlacementNetwork.canUseInventoryFallback(blockPos)) {
                warehouseRoute = VoidWarehousePlacementPolicy.Route.WAIT;
            } else if (hasLocalMaterial(context, requiredItems, requiredStackPredicate)) {
                // An EMPTY reply only rules out warehouse stock. Existing player materials
                // still use the ordinary inventory path, with its switch and reserve guards.
                warehouseRoute = VoidWarehousePlacementPolicy.Route.INVENTORY;
            } else {
                int reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue()
                        ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : 0;
                boxedFallback = this.carriedBoxes.find(context.client.player, requiredItems, reserve);
                if (boxedFallback != null) warehouseRoute = VoidWarehousePlacementPolicy.Route.INVENTORY;
            }
        }
        if (warehouseRoute == VoidWarehousePlacementPolicy.Route.MATERIAL_UNAVAILABLE) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.MISSING_MATERIAL);
            this.missingMaterials.recordMissing(requiredItems, requiredStackPredicate,
                    action.getRequiredCreativeStack(), context.level.getGameTime());
            // The candidate cooldown expiry publishes MaterialAvailabilityChanged and wakes this work.
            return PrintPlacementResult.materialUnavailable(false);
        }
        if (warehouseRoute == VoidWarehousePlacementPolicy.Route.WAIT) {
            // Stock, stale snapshots and rejected clicks must not turn into a legacy stack withdrawal.
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_RETRIEVAL);
            return PrintPlacementResult.deferred(false);
        }
        boolean warehousePlace = warehouseRoute == VoidWarehousePlacementPolicy.Route.DIRECT;
        var player = context.client.player;
        boolean checkSupportReach = !warehousePlace && taskAction == null && action.getClass() == Action.class
                && Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue() && action.clicksSupportBlock();
        Direction side = checkSupportReach && !player.isWithinBlockInteractionRange(blockPos.relative(preferredSide), 1.0)
                ? action.getValidSide(context.level, blockPos, player) : preferredSide;
        if (side == null) {
            // The placement position is in range, but the server checks the block that is clicked.
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            return PrintPlacementResult.deferred(false);
        }
        if (!warehousePlace && taskAction == null && action.getClass() == Action.class && context.currentState.isAir()
                && requiredItems.length == 1 && requiredItems[0] == PrintPlanner.batchMaterial(context.requiredState, true)
                && !context.level.isUnobstructed(context.requiredState, blockPos,
                        CollisionContext.placementContext(context.client.player))) {
            // Entity movement need not send a block update. Keep the ordinary target's bounded local retry.
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.PLACEMENT_NOT_SENT);
            return PrintPlacementResult.worldBlocked();
        }
        BooleanSupplier collisionFree = WaterPrintTask.collisionCheck(
                taskAction, context, action, side, requiredItems, hitModifier, warehousePlace);
        if (collisionFree != null && !collisionFree.getAsBoolean()) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.PLACEMENT_NOT_SENT);
            return PrintPlacementResult.deferred(false);
        }
        if (PrinterDebug.ENABLED && warehouseConfigured && warehouseRoute == VoidWarehousePlacementPolicy.Route.INVENTORY) {
            VoidWarehousePlacementNetwork.recordInventoryFallback(requiredItems, blockPos,
                    action.getClass().getSimpleName(), warehouseEligible, hitModifier != null);
        }
        if (!warehousePlace && context.client.player.containerMenu != context.client.player.inventoryMenu) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
            // Menu closure does not add material. Keep this target retryable instead of
            // parking it until an unrelated inventory gain or manual item change.
            return PrintPlacementResult.deferred(false);
        }
        // Finish this dispatch tick without putting a new box transaction in front of the next device step.
        boolean deferWithdrawal = !warehousePlace && taskAction == null && requiredStackPredicate == null
                && this.hudStats.sentIntermediatePrintStepThisTick() && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && !this.materialRequests.isBusy();
        if (boxedFallback != null) {
            if (deferWithdrawal) return PrintPlacementResult.withdrawalDeferred();
            if (this.inventorySwitchGuard.isWaiting()) {
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
                return PrintPlacementResult.deferred(this.materialRequests.blocksPrinterWhilePending());
            }
            var reservation = this.materialRequests.requestFromCarriedBox(boxedFallback,
                    Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? context.client.player : null);
            boolean pending = reservation.state() == MaterialReservation.State.PENDING;
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT,
                    pending ? HudStatus.WAITING_RETRIEVAL : HudStatus.MISSING_MATERIAL);
            this.missingMaterials.recordMissing(requiredItems, requiredStackPredicate,
                    action.getRequiredCreativeStack(), context.level.getGameTime());
            return PrintPlacementResult.materialUnavailable(pending && this.materialRequests.blocksPrinterWhilePending());
        }
        boolean reserveItems = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        int reserveCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        long previousSwitch = warehousePlace ? -1L : this.inventorySwitchGuard.receipt();
        boolean itemReady;
        if (warehousePlace) {
            itemReady = true;
        } else if (requiredStackPredicate == null) {
            // Diodes keep their construction order but can use the same ordered SWAP and USE as a basic block.
            boolean useSwappedHand = taskAction == null && action.getClass() == Action.class && context.currentState.isAir()
                    && requiredItems.length == 1 && (requiredItems[0] == PrintPlanner.batchMaterial(context.requiredState, true)
                    || (context.requiredState.is(Blocks.REPEATER) || context.requiredState.is(Blocks.COMPARATOR))
                            && requiredItems[0] == context.requiredState.getBlock().asItem());
            itemReady = MaterialSelector.switchToItems(context.client.player, requiredItems, reserveItems ? reserveCount : -1,
                    MaterialRequest.Source.PRINT, deferWithdrawal ? SKIP_MATERIAL_REQUEST : this.onMissingItems, useSwappedHand);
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
                && !player.isSecondaryUseActive() && !this.inventorySwitchGuard.isWaiting()
                && selectPassiveItem(player);
        if (!itemReady && !passiveItemAdjustment) {
            if (this.inventorySwitchGuard.isWaiting()) {
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
                // A local switch fences other swaps. An active inventory provider can also own the whole printer.
                boolean stop = shouldStopAfterTaskAction(taskAction) || this.materialRequests.blocksPrinterWhilePending();
                if (this.inventorySwitchGuard.receipt() != previousSwitch) {
                    return new PrintPlacementResult(false, stop, PrintPlacementResult.TaskEvent.HAND_SWITCHED, -1);
                }
                return PrintPlacementResult.deferred(stop);
            }
            if (deferWithdrawal) return PrintPlacementResult.withdrawalDeferred();
            boolean retrievalPending = this.actionBroker.isResourceHeld(ResourceLease.INVENTORY);
            ItemStack reserveBlockedStack = reserveItems
                    ? InventoryUtils.findReserveBlockedStack(
                            context.client.player,
                            requiredItems,
                            requiredStackPredicate,
                            reserveCount
                    )
                    : ItemStack.EMPTY;
            if (retrievalPending) {
                if (!this.materialRequests.isBusy()) {
                    this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.MISSING_MATERIAL);
                    this.missingMaterials.recordMissing(
                            requiredItems,
                            requiredStackPredicate,
                            action.getRequiredCreativeStack(),
                            context.level.getGameTime()
                    );
                    return PrintPlacementResult.failure(false, shouldStopAfterTaskAction(taskAction));
                }
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_RETRIEVAL);
                // The HUD describes what is currently absent from the player inventory. Keep the
                // requirement visible while an external material provider is working; tick() removes it
                // as soon as the requested stack actually arrives.
                this.missingMaterials.recordMissing(
                        requiredItems,
                        requiredStackPredicate,
                        action.getRequiredCreativeStack(),
                        context.level.getGameTime()
                );
            } else if (reserveBlockedStack.isEmpty()) {
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.MISSING_MATERIAL);
                this.missingMaterials.recordMissing(
                        requiredItems,
                        requiredStackPredicate,
                        action.getRequiredCreativeStack(),
                        context.level.getGameTime()
                );
            } else {
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.RESERVE_LIMIT);
                showReserveNotice(context, reserveBlockedStack);
            }
            if (retrievalPending) {
                // 换槽或外部取货只是暂时未就绪。多阶段任务必须保留当前阶段，
                // 否则破冰放水会在材料到达前被当成永久失败并丢失目标。
                return PrintPlacementResult.materialUnavailable(this.materialRequests.blocksPrinterWhilePending());
            }
            // 真正缺少材料属于无效放置，不应消耗每 tick 的有效放置预算。
            // 对多阶段任务也不能停止整轮；调度器会仅暂停当前任务，等待背包增加材料。
            return PrintPlacementResult.materialUnavailable(false);
        }
        this.missingMaterials.resolve(requiredItems, requiredStackPredicate);
        if (!warehousePlace && !passiveItemAdjustment && (!InventoryUtils.isHoldingAnyItem(context.client.player, requiredItems)
                || requiredStackPredicate != null
                && !requiredStackPredicate.test(context.client.player.getMainHandItem()))) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_ITEM_SYNC);
            return PrintPlacementResult.deferred(true);
        }

        boolean useShift = getUseShift(context, action, side);
        if (!action.queueAction(this.actionBroker, blockPos, side, useShift, context.client.player, requiredItems)) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.ACTION_QUEUE_BUSY);
            return PrintPlacementResult.cancelled(true);
        }
        if ((diodeAdjustment || wireAdjustment) && !this.actionBroker.setQueueValidity(() ->
                context.client.level == context.level && context.client.player == player
                && this.litematica.schematicWorld() == context.schematic
                && context.schematic.getBlockState(blockPos) == context.requiredState
                && ConfigUtils.canInteracted(blockPos)
                && !this.hudStats.isPrintPlacementPending(blockPos)
                && (wireAdjustment
                    ? RedstoneWireGuide.canToggleIsolatedWire(context, context.level.getBlockState(blockPos))
                    : BlockMatchResult.matchesPlacementConfirmation(context.currentState, context.level.getBlockState(blockPos))))) {
            this.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if (passiveItemAdjustment && !this.actionBroker.usePassiveItemForAdjustment()) {
            this.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if (taskAction instanceof WaterPrintTask.IcePlacement ice
                && !this.actionBroker.setQueueValidity(() ->
                        this.litematica.schematicWorld() == context.schematic && ice.canSend(context)
                        && collisionFree.getAsBoolean()
                        && (!checkIceSupportReach || context.client.player.isWithinBlockInteractionRange(
                                blockPos.relative(side), 1.0)))) {
            this.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        this.actionBroker.setExpectedStackPredicate(requiredStackPredicate);
        if (warehousePlace && !(hitModifier == null
                ? this.actionBroker.setWarehousePlacement(blockPos, Block.getId(context.currentState))
                : this.actionBroker.setWarehouseStatePlacement(blockPos, Block.getId(context.currentState), context.requiredState))) {
            this.actionBroker.cancelQueue();
            return PrintPlacementResult.cancelled(false);
        }
        if ((warehousePlace || collisionFree != null) && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            // A queued stair still needs the same source and schematic when rotation finishes.
            if ((rejectedIceNonce > 0 && !this.actionBroker.setWarehouseRejectedIceNonce(rejectedIceNonce))
                    || !this.actionBroker.setQueueValidity(() -> this.litematica.schematicWorld() == context.schematic
                            && placement.canSend(context) && (collisionFree == null || collisionFree.getAsBoolean()))) {
                this.actionBroker.cancelQueue();
                return PrintPlacementResult.cancelled(false);
            }
        }
        int[] diodeSequence = !warehousePlace && (diodeAdjustment || taskAction == null && !(action instanceof ClickAction)
                && (context.requiredState.is(Blocks.REPEATER) || context.requiredState.is(Blocks.COMPARATOR)))
                ? new int[1] : null;
        if (!warehousePlace && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            this.actionBroker.onQueuedUseItemOnSent(sequence -> placement.onLocalPrediction(context, sequence));
        } else if (diodeSequence != null) {
            this.actionBroker.onQueuedUseItemOnSent(sequence -> diodeSequence[0] = sequence);
        }
        if (hitModifier != null && !passiveItemAdjustment) {
            this.actionBroker.useProtocolHitModifier(hitModifier);
        }
        if (action.requiresExactLook()) {
            this.actionBroker.setWaitForHorizontalLook(false);
            this.actionBroker.setLook(action.getPlayerLook());
        } else {
            this.actionBroker.setLook(adjustHorizontalLook(action.getPlayerLook(), context));
        }
        this.actionBroker.setNeedWaitModifyLookFromAction(action.isNeedWaitModifyLook());
        boolean consumedEffectiveExecution = action.isConsumeEffectiveExecution();
        int cooldownTicks = action.getCooldownTicksOverride() >= 0
                ? action.getCooldownTicksOverride()
                : ConfigUtils.getPlaceCooldown();
        AtomicBoolean deferred = new AtomicBoolean(false);
        Item inventoryMaterial = warehousePlace ? null : passiveItemAdjustment ? Items.AIR : player.getMainHandItem().getItem();
        boolean signPlacement = context.requiredState.getBlock() instanceof SignBlock;
        if (signPlacement) {
            this.actionBroker.armPrintSignEdit(blockPos);
        }
        this.actionBroker.setQueueCompletionListener(sendResult -> {
            if (!deferred.get()) {
                return;
            }
            if (sendResult.isSent()) {
                this.recordPlacementSent(context, action, taskAction, inventoryMaterial, diodeAdjustment,
                        diodeSequence == null ? 0 : diodeSequence[0]);
                if (cooldownTicks > 0) {
                    this.cooldownUtils.setCooldown(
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
                    this.actionBroker.cancelPrintSignEdit(blockPos);
                }
                if (sendResult == ActionPort.SendResult.RESERVE_LIMIT) {
                    showReserveNotice(context, context.client.player.getMainHandItem());
                }
                this.hudStats.recordDeferred(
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

        ActionPort.SendResult sendResult = this.actionBroker.sendQueue(context.client.player);
        if (sendResult.isWaiting()) {
            deferred.set(true);
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.WAITING_LOOK);
            return new PrintPlacementResult(
                    consumedEffectiveExecution,
                    true,
                    PrintPlacementResult.TaskEvent.QUEUED,
                    -1
            );
        }
        if (!sendResult.isSent()) {
            if (signPlacement) {
                this.actionBroker.cancelPrintSignEdit(blockPos);
            }
            if (sendResult == ActionPort.SendResult.RESERVE_LIMIT) {
                showReserveNotice(context, context.client.player.getMainHandItem());
            }
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, describeSendFailure(sendResult));
            return PrintPlacementResult.cancelled(true);
        }

        this.recordPlacementSent(context, action, taskAction, inventoryMaterial, diodeAdjustment,
                diodeSequence == null ? 0 : diodeSequence[0]);

        return new PrintPlacementResult(
                consumedEffectiveExecution,
                shouldStopAfterTaskAction(taskAction),
                PrintPlacementResult.TaskEvent.SUCCESS,
                cooldownTicks
        );
    }

    /** Pure availability check: a failed warehouse request must not start a legacy withdrawal. */
    private static boolean hasLocalMaterial(SchematicBlockContext context, Item[] requiredItems,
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

    public void beginIteration() {
        this.unavailableThisPass.clear();
    }

    private void requestMissingItems(Item[] items) {
        if (items.length == 1 && items[0] == Items.AIR) return;
        // This callback runs only after checking the current hand, loose stock and reserve.
        // Another position in this synchronous scan sees the same external stock until the next pass.
        var requirement = Arrays.asList(items);
        if (this.unavailableThisPass.contains(requirement)) return;
        var reservePlayer = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? net.minecraft.client.Minecraft.getInstance().player : null;
        if (this.materialRequests.requestMissingPrint(requirement, false, reservePlayer).state() == MaterialReservation.State.UNAVAILABLE) {
            this.unavailableThisPass.add(List.copyOf(requirement));
        }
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

    public boolean recentlyUsed(Item item, long now) {
        return this.protectedUntil.getOrDefault(item, Long.MIN_VALUE) > now;
    }

    public void clearMaterialHistory() {
        this.protectedUntil.clear();
    }

    private void recordPlacementSent(
            SchematicBlockContext context,
            Action action,
            @Nullable PrintTaskAction taskAction,
            @Nullable Item inventoryMaterial,
            boolean diodeAdjustment,
            int sequence
    ) {
        boolean warehousePlace = inventoryMaterial == null;
        if (!warehousePlace && inventoryMaterial != Items.AIR && Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            // A loose stack just used by the printer is also working stock, even if it was never borrowed.
            this.protectedUntil.putAndMoveToLast(inventoryMaterial,
                    context.level.getGameTime() + WorkMaterialDemand.RECENT_USE_PROTECTION_TICKS);
            if (this.protectedUntil.size() > PLAYER_STORAGE_SLOTS) this.protectedUntil.removeFirstLong();
        }
        me.aleksilassila.litematica.printer.render.OperationHighlights.emit(context.blockPos,
                action instanceof me.aleksilassila.litematica.printer.printer.action.ClickAction
                        ? me.aleksilassila.litematica.printer.enums.HighlightType.ADJUST
                        : me.aleksilassila.litematica.printer.enums.HighlightType.PLACE);
        if (context.requiredState.getBlock() instanceof SignBlock) {
            this.actionBroker.confirmPrintSignEditSent(context.blockPos);
        }
        if (diodeAdjustment) {
            this.hudStats.trackDiodeStep(context.blockPos, context.requiredState, context.currentState, sequence);
        } else this.hudStats.trackExpectedBlockState(
                HudStatsManager.Mode.PRINT,
                context.blockPos,
                taskAction == null
                        ? context.requiredState
                        : taskAction.expectedBlockState(context, action),
                taskAction,
                taskAction == null && !(action instanceof ClickAction) && !context.currentState.is(context.requiredState.getBlock()),
                sequence
        );
        if (warehousePlace && taskAction instanceof WaterPrintTask.IcePlacement ice) {
            ice.awaitWarehouseResult(VoidWarehousePlacementNetwork.onIceRequestRejected(context.blockPos, nonce -> {
                this.hudStats.discardPrintPlacement(context.blockPos, ice);
                ice.onRejected(context, nonce);
            }));
        } else if (warehousePlace && taskAction instanceof WaterPrintTask.FinalPlacement placement) {
            VoidWarehousePlacementNetwork.onCurrentRequestRejected(context.blockPos, () -> {
                this.hudStats.discardPrintPlacement(context.blockPos, placement);
                placement.onRejected(context);
            });
        }
        this.hudStats.recordRateUnit(HudStatsManager.Mode.PRINT, 1);
        this.hudStats.recordStatus(HudStatsManager.Mode.PRINT, HudStatus.RUNNING);
        if (context.requiredState.getBlock() instanceof FallingBlock) {
            this.fallingPlacements.mark(
                    context.blockPos,
                    context.requiredState,
                    context.currentState,
                    context.level.getGameTime()
            );
        }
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

    private static boolean getUseShift(SchematicBlockContext context, Action action, Direction side) {
        if (action.getShift() != null) {
            return action.getShift();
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
            this.actionBroker.setWaitForHorizontalLook(false);
            return new PlayerLook(playerLook.getYaw(), currentPitch);
        }
        return playerLook;
    }

    private static Item[] normalizeRequiredItems(@Nullable Item[] requiredItems) {
        return requiredItems == null || requiredItems.length == 0 ? EMPTY_HAND_ITEMS : requiredItems;
    }

    private static boolean shouldStopAfterTaskAction(@Nullable PrintTaskAction taskAction) {
        return taskAction != null && taskAction.stopIterationAfterAction();
    }

    private void showReserveNotice(SchematicBlockContext context, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        long currentTick = context.level.getGameTime();
        if (this.lastReserveNoticeTick != Long.MIN_VALUE
                && currentTick >= this.lastReserveNoticeTick
                && currentTick - this.lastReserveNoticeTick < RESERVE_NOTICE_COOLDOWN_TICKS) {
            return;
        }
        this.lastReserveNoticeTick = currentTick;
        MessageUtils.setOverlayMessage(I18n.RESERVE_ITEM_SKIP.getName(
                stack.getHoverName(),
                Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue()
        ));
    }
}
