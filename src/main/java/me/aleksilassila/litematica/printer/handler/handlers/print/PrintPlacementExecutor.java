package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.inventory.WorkMaterialDemand;
import me.aleksilassila.litematica.printer.integration.quickshulker.CarriedShulkerStock;
import it.unimi.dsi.fastutil.objects.Reference2LongLinkedOpenHashMap;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.printer.action.BucketPlacementAction;
import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.utils.minecraft.MessageUtils;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementNetwork;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementPolicy;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.item.ItemStack;

public final class PrintPlacementExecutor {
    final ActionPort actionBroker;
    final CooldownUtils cooldownUtils;
    final InventorySwitchGuard inventorySwitchGuard;
    final HudStatsManager hudStats;
    final MissingMaterialTracker missingMaterials;
    final LitematicaAdapter litematica;
    final FallingPlacementTracker fallingPlacements;
    final MaterialRequestCoordinator materialRequests;
    final FluidContainment fluidContainment;
    private final CarriedShulkerStock carriedBoxes = new CarriedShulkerStock();
    private final Set<List<Item>> unavailableThisPass = new HashSet<>();
    final Consumer<Item[]> onMissingItems = this::requestMissingItems;
    private final Reference2LongLinkedOpenHashMap<Item> protectedUntil = new Reference2LongLinkedOpenHashMap<>();
    private static final int PLAYER_STORAGE_SLOTS = 36;
    private static final Item[] EMPTY_HAND_ITEMS = {Items.AIR};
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
        this(actionBroker, cooldownUtils, inventorySwitchGuard, hudStats, missingMaterials, litematica,
                fallingPlacements, materialRequests, new FluidContainment());
    }

    public PrintPlacementExecutor(ActionPort actionBroker, CooldownUtils cooldownUtils,
            InventorySwitchGuard inventorySwitchGuard, HudStatsManager hudStats,
            MissingMaterialTracker missingMaterials, LitematicaAdapter litematica,
            FallingPlacementTracker fallingPlacements, MaterialRequestCoordinator materialRequests,
            FluidContainment fluidContainment) {
        this.fluidContainment = fluidContainment;
        this.actionBroker = actionBroker;
        this.cooldownUtils = cooldownUtils;
        this.inventorySwitchGuard = inventorySwitchGuard;
        this.hudStats = hudStats;
        this.missingMaterials = missingMaterials;
        this.litematica = litematica;
        this.fallingPlacements = fallingPlacements;
        this.materialRequests = materialRequests;
    }

    boolean bucketReady(SchematicBlockContext context) {
        return BucketPlacement.enabledFor(context.requiredState,
                Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue(),
                Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue())
                && this.fluidContainment.isReady(context, this.hudStats::isPrintPlacementPending);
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
        if (action instanceof BucketPlacementAction && !this.bucketReady(context)) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            return PrintPlacementResult.worldBlocked();
        }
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

        boolean placingIce = taskAction instanceof WaterPrintTask.IcePlacement;
        boolean checkIceReach = placingIce && Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue();
        Direction preferredSide = checkIceReach
                ? action.findValidSide(context.level, blockPos,
                        (support, face) -> WaterPlacementRules.canReachIceFace(context.client.player, support, face))
                : action.getValidSide(context.level, blockPos);
        if (preferredSide == null) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            if (checkIceReach) {
                if (PrinterDebug.ICE_FACE_WAIT.sample()) {
                    PrinterDebug.log("ice support wait pos={} eye={} reach={}", blockPos,
                            context.client.player.getEyePosition(), context.client.player.blockInteractionRange());
                }
                return PrintPlacementResult.deferred(false);
            }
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
        // The temporary ice has no placement properties. Encoding the final slab/stair here
        // would replace the actual support-face hit with coordinates for a different block.
        Vec3 hitModifier = placingIce || action instanceof BucketPlacementAction
                ? null : this.litematica.usePrecisionPlacement(blockPos, context.requiredState);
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
            } else if (PrintPlacementMaterials.hasLocalMaterial(context, requiredItems, requiredStackPredicate)) {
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
        BooleanSupplier collisionFree = WaterPlacementRules.collisionCheck(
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

        var plan = new PrintPlacementPlan(
                this, context, action, taskAction, onDeferredCancel, blockPos, player,
                requiredItems, requiredStackPredicate, warehousePlace, diodeAdjustment, wireAdjustment,
                side, collisionFree, hitModifier, rejectedIceNonce);
        return PrintPlacementMaterials.prepare(plan, boxedFallback, emptyHandAdjustment);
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

    public boolean recentlyUsed(Item item, long now) {
        return this.protectedUntil.getOrDefault(item, Long.MIN_VALUE) > now;
    }

    public void clearMaterialHistory() {
        this.protectedUntil.clear();
    }

    void protectMaterial(SchematicBlockContext context, @Nullable Item inventoryMaterial) {
        boolean warehousePlace = inventoryMaterial == null;
        if (!warehousePlace && inventoryMaterial != Items.AIR && Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            // A loose stack just used by the printer is also working stock, even if it was never borrowed.
            this.protectedUntil.putAndMoveToLast(inventoryMaterial,
                    context.level.getGameTime() + WorkMaterialDemand.RECENT_USE_PROTECTION_TICKS);
            if (this.protectedUntil.size() > PLAYER_STORAGE_SLOTS) this.protectedUntil.removeFirstLong();
        }
    }

    private static Item[] normalizeRequiredItems(@Nullable Item[] requiredItems) {
        return requiredItems == null || requiredItems.length == 0 ? EMPTY_HAND_ITEMS : requiredItems;
    }

    void showReserveNotice(SchematicBlockContext context, ItemStack stack) {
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
