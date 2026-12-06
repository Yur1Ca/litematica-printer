package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.litematica.world.WorldSchematic;
import net.minecraft.client.multiplayer.ClientLevel;
import fi.dy.masa.litematica.world.ChunkSchematicState;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.guide.guides.RailGuide;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskAction;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintWorkflowScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.FallingPlacementTracker;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.handler.handlers.print.MovingPrintWindow;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.core.BlockPos;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

public class PrintHandler extends FeatureModuleBase {
    public final static String NAME = "print";

    private final Guides guides = new Guides();
    private Action action;
    private boolean executingPlacement;
    @Nullable
    private PrintTaskAction printTaskAction;

    private SchematicBlockContext ctx;
    @Nullable private PrinterBox iterationBox;
    private final PrintWorkflowScheduler printTasks;
    private final PrintTargetScheduler targets;
    private final PrintPlacementExecutor placementExecutor;
    private final InventorySwitchGuard inventorySwitchGuard;
    private final Supplier<Set<Item>> takePrintSpaceWaits;
    private final FallingPlacementTracker fallingPlacements = new FallingPlacementTracker();
    private long reserveCheckTick = Long.MIN_VALUE;
    private Item checkedHand, reservedHand;
    private int checkedCount, checkedLimit;
    private final Reference2IntOpenHashMap<Item> looseCounts = new Reference2IntOpenHashMap<>();
    private long looseTick = Long.MIN_VALUE;
    private int looseReserve;
    private LocalDemandCache localDemand;
    private PreviewChecks previewChecks;

    // A marker may look past stale entries, but must not re-scan a large print queue.
    private record PreviewChecks(WorldSchematic schematic, long tick, long dirtyVersion, long sourceRevision,
                                 Map<BlockPos, Boolean> unfinished) {}
    private static final int MAX_PREVIEW_CHECKS = 16;

    private record LocalDemandCache(long tick, WorldSchematic schematic, MovingPrintWindow window, Item requested,
                                    BlockPos origin, List<PrinterBox> boxes, MovingPrintWindow.Demand value) {}

    private List<String> printSkipListCache = List.of();
    private String[] printSkipFilters = new String[0];
    private int observedActionConfigHash = Integer.MIN_VALUE;
    private long emptyMaterialSlots;

    public PrintHandler(PrinterRuntime runtime) {
        super(runtime, NAME, PrintModeType.PRINTER, Configs.Core.PRINT, Configs.Print.PRINT_SELECTION_TYPE, true);
        this.inventorySwitchGuard = runtime.inventorySwitchGuard();
        this.takePrintSpaceWaits = runtime::takePrintSpaceWaits;
        this.printTasks = new PrintWorkflowScheduler(runtime::currentTick, runtime.strippableBlocks(),
                pos -> this.scanEngine.reoffer(this.getPreviewScanOwner(), pos));
        this.targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(this.scanEngine,
                this::heldBatchMaterial, this::batchMaterial,
                () -> Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue() == 0, () -> this.reservedHand,
                this::carriedBatchMaterials), () -> {
            this.scanEngine.resetOwner(NAME);
            this.scanEngine.resetOwner("print_sorted");
        });
        runtime.events().subscribe(event -> {
            if (event instanceof RuntimeEvent.BlockUpdated update) {
                this.localDemand = null;
                BlockPos pos = new BlockPos(update.x(), update.y(), update.z());
                this.printTasks.wake(pos);
                this.targets.wake(pos);
            } else if (event instanceof RuntimeEvent.MaterialAvailabilityChanged) {
                this.onInventoryAvailabilityChanged();
            }
        });
        this.placementExecutor = new PrintPlacementExecutor(
                this.actionBroker,
                this.cooldownUtils,
                this.inventorySwitchGuard,
                this.hudStats,
                this.missingMaterials,
                this.litematica,
                this.fallingPlacements,
                runtime.materialRequests());
    }

    public SchematicBlockContext getContext() {
        return ctx;
    }

    private @Nullable Item heldBatchMaterial() {
        if (this.player == null) return null;
        var hand = this.player.getMainHandItem();
        int reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
        if (hand.isEmpty() || hand.getCount() > reserve || this.level == null) {
            this.reservedHand = null;
            this.reserveCheckTick = Long.MIN_VALUE;
            return hand.getItem();
        }
        long tick = this.level.getGameTime();
        if (tick != this.reserveCheckTick || this.checkedHand != hand.getItem() || this.checkedCount != hand.getCount() || this.checkedLimit != reserve) {
            this.checkedHand = hand.getItem();
            this.checkedCount = hand.getCount();
            this.checkedLimit = reserve;
            this.reserveCheckTick = tick;
            this.reservedHand = MaterialSelector.getConsumableSurplus(this.player, hand, null, reserve) > 0 ? null : hand.getItem();
        }
        return this.reservedHand == null ? hand.getItem() : null;
    }

    /** Queried at a group change when no reachable position matches the current hand. */
    private Set<Item> carriedBatchMaterials() {
        if (this.player == null || this.level == null || this.player.getAbilities().instabuild) return Set.of();
        int reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
        long tick = this.level.getGameTime();
        if (this.looseTick != tick || this.looseReserve != reserve) {
            this.looseCounts.clear();
            int usableWithoutReserve = Math.max(1, reserve + 1);
            for (var stack : InventoryUtils.getMainStacks(this.player.getInventory())) {
                if (stack.isEmpty() || !VoidWarehouseTriggerItem.isUsableAsMaterial(stack)) continue;
                this.looseCounts.addTo(stack.getItem(), stack.isDamageableItem() ? usableWithoutReserve : stack.getCount());
            }
            var offhand = this.player.getOffhandItem();
            if (!offhand.isEmpty() && (reserve < 0 || offhand.isDamageableItem()) && VoidWarehouseTriggerItem.isUsableAsMaterial(offhand)) {
                this.looseCounts.addTo(offhand.getItem(), usableWithoutReserve);
            }
            this.looseCounts.values().removeIf((int count) -> count <= reserve);
            this.looseReserve = reserve;
            this.looseTick = tick;
        }
        return this.looseCounts.keySet();
    }

    private void invalidateInventoryHints() {
        this.reserveCheckTick = Long.MIN_VALUE;
        this.looseTick = Long.MIN_VALUE;
        this.localDemand = null;
    }

    /** Only independent, ordinary placements may change order within a prefetched layer. */
    private @Nullable Item batchMaterial(BlockPos pos) {
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic == null || this.level == null) return null;
        return this.batchMaterial(pos, this.level.getBlockState(pos), schematic.getBlockState(pos));
    }

    public void reconcilePlacementPrediction(ClientLevel level, BlockPos pos, int sequence, BlockState actual) {
        if (!this.printTasks.hasActiveWorkflow()) return;
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic != null) this.printTasks.reconcilePlacementPrediction(level, schematic, pos, sequence, actual);
    }

    private @Nullable Item batchMaterial(BlockPos pos, BlockState current, BlockState state) {
        boolean stableFloor = false;
        if (current.isAir() && state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            BlockPos below = pos.below();
            stableFloor = this.level.getBlockState(below).isFaceSturdy(this.level, below, Direction.UP);
        }
        return PrintPlanner.batchMaterial(current, state, stableFloor);
    }

    public boolean shouldKeepMiningOnIdleInput() {
        return ConfigUtils.isEnable() && ConfigUtils.isPrintMode()
                && this.mc != null && this.level != null && this.player != null && this.connection != null
                && this.mc.level == this.level && this.mc.player == this.player
                && this.mc.getConnection() == this.connection && this.mc.gameMode == this.gameMode
                && this.gameMode instanceof MiningInteractionPort port
                && port.isDestroying()
                && (InteractionUtils.getRuntime().isActiveDestroyTarget(port.destroyPos())
                    && (port.matchesDestroyTarget(port.destroyPos())
                        || RuntimeAccess.get().toolSwitchService().canContinueReservedBreak(
                                port.destroyPos(), this.level.getBlockState(port.destroyPos()), port.destroyingItem()))
                    || this.activeWaterMiningPos() != null);
    }

    @Nullable
    private BlockPos activeWaterMiningPos() {
        if (!(this.gameMode instanceof MiningInteractionPort port) || !port.isDestroying()) return null;
        BlockPos pos = port.destroyPos();
        return this.printTasks.isBreakingTaskPos(pos)
                && (port.matchesDestroyTarget(pos) || RuntimeAccess.get().toolSwitchService()
                    .canContinueReservedBreak(pos, this.level.getBlockState(pos), port.destroyingItem()))
                && this.canReachIterationPosition(pos) && this.isInSelectionRange(pos)
                && this.isSchematicBlock(pos) && InteractionUtils.canBreakBlock(pos)
                && InteractionUtils.breakRestriction(this.level.getBlockState(pos)) ? pos : null;
    }

    private boolean hasInFlightWorkflowOwnership(BlockPos pos) {
        return this.hudStats.isPrintPlacementPending(pos)
                || this.gameMode instanceof MiningInteractionPort port
                    && port.isDestroying() && pos.equals(port.destroyPos())
                || InteractionUtils.getRuntime().isPendingDelayedDestroy(pos);
    }

    @Override
    protected int getTickInterval() {
        if (this.printTasks.hasActiveWorkflow()) {
            return 0;
        }
        return Math.max(0, Configs.Placement.PLACE_INTERVAL.getIntegerValue());
    }

    @Override
    protected int getMaxEffectiveExecutionsPerTick() {
        return Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
    }

    @Override
    protected boolean hasPendingIterationWork() {
        return this.printTasks.hasReadyWorkflow() || this.targets.hasPendingWork();
    }

    @Override
    protected boolean hasRunnableIterationWork() {
        return this.printTasks.hasReadyWorkflow() || this.targets.hasRunnableWork();
    }

    @Override
    protected boolean hasWaitingIterationWork() {
        return this.printTasks.hasActiveWorkflow() && !this.printTasks.hasReadyWorkflow();
    }

    @Override public int getPendingIterationWorkCount() {
        return this.targets.pendingTargetCount() + this.printTasks.pendingTaskCount();
    }

    @Override
    protected void onInventoryAvailabilityChanged() {
        this.invalidateInventoryHints();
        // Warehouse stock notifications carry no item identity.
        this.targets.wakeMaterialWaits(items -> true);
        this.printTasks.onInventoryAvailabilityChanged();
    }

    public boolean needsMaterial(Item item) {
        return this.targets.needsMaterial(item)
                || this.level != null && this.placementExecutor.recentlyUsed(item, this.level.getGameTime());
    }

    /** Optional extra supplies for an ordinary withdrawal, while its own box is already open. */
    public List<Item> upcomingOrdinaryMaterials() {
        if (this.player == null || this.mc.player != this.player || this.level == null || this.mc.level != this.level
                || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return List.of();
        var window = this.updateMovement();
        Item requested = this.targets.ordinarySupplyRequest();
        if (requested != null) {
            var local = this.localMovingDemand(requested, window, false);
            if (local != null && local.completeSupplyForecast()) {
                var carried = this.carriedBatchMaterials();
                // The opened box limits the batch after matching its own slots.
                return local.supplies().stream().filter(item -> !isOrderedRedstoneSupply(item) && !carried.contains(item)).toList();
            }
        }
        return this.targets.upcomingOrdinaryMaterials((pos, item) -> this.isInSelectionRange(pos)
                && !this.hudStats.isPrintPlacementPending(pos) && this.batchMaterial(pos) == item
                && !this.shouldSkipRequiredState(this.litematica.schematicWorld().getBlockState(pos)));
    }

    /** Additional stock for an owned print menu. It does not change target order or start a request. */
    public List<Item> additionalMaterialsInOpenBox() {
        return this.additionalMaterialsInOpenBox(false);
    }

    public List<Item> additionalMaterialsInOpenBox(boolean reclaimingSpace) {
        Item requested = this.targets.activeOrdinarySupplyRequest();
        if (requested == null) return List.of();
        var demand = this.localMovingDemand(requested, MovingPrintWindow.of(this.player), true);
        if (demand == null || reclaimingSpace && demand.hasGuidedPlacement()) return List.of();
        var carried = this.carriedBatchMaterials();
        return demand.supplies().stream().filter(item -> !carried.contains(item)
                && (demand.completeSupplyForecast() || !isOrderedRedstoneSupply(item))).toList();
    }

    /** The current placement can use its own box even when it must keep construction order. */
    public boolean isExecutingPlacementMaterial(Item item) {
        if (item == null || !this.executingDirectPlacement()) return false;
        Item[] required = this.action.getRequiredItems(this.ctx.requiredState.getBlock());
        return required != null && required.length == 1 && required[0] == item;
    }

    public boolean isExecutingPlacement() { return this.executingPlacement; }

    private boolean executingDirectPlacement() {
        return this.executingPlacement && this.printTaskAction == null && this.action != null
                && this.action.getClass() == Action.class && this.ctx != null && this.ctx.currentState.isAir();
    }

    /** Null retains normal recent-use protection when the entire nearby demand cannot be established. */
    public @Nullable Set<Item> movingReturnDemand(Item requested) {
        var demand = this.localMovingDemand(requested, MovingPrintWindow.of(this.player), false);
        return demand == null ? null : demand.protectedItems();
    }

    private @Nullable MovingPrintWindow.Demand localMovingDemand(Item requested, MovingPrintWindow window, boolean includePartialSupplies) {
        if (window == null || requested == null || this.player == null || this.mc.player != this.player || this.level == null
                || this.mc.level != this.level || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()
                || !Configs.Core.WORK_SWITCH.getBooleanValue() || !ConfigUtils.isPrintMode()) return null;
        var origin = this.isExecutingPlacementMaterial(requested) ? this.ctx.blockPos : this.targets.withdrawalFor(requested);
        if (origin == null || !this.canReachIterationPosition(origin) || !this.isInSelectionRange(origin)) return null;
        var schematic = this.litematica.schematicWorld();
        PrinterBox bounds = window.protectionBounds();
        if (bounds == null || !bounds.contains(origin) || schematic == null) return null;
        var live = this.level.getBlockState(origin);
        var goal = schematic.getBlockState(origin);
        // An initial redstone placement can need room even though its order prevents material batching.
        if (this.batchMaterial(origin, live, goal) != requested && !(live.isAir() && isOrderedRedstoneSupply(requested)
                && goal.getBlock().asItem() == requested && !this.shouldSkipRequiredState(goal))) return null;
        var boxes = this.getScanSourceBoxes(bounds);
        if (boxes.stream().noneMatch(box -> box.contains(origin))) return null;
        long tick = this.level.getGameTime();
        var cache = this.localDemand;
        if (cache != null && cache.tick == tick && cache.schematic == schematic && cache.requested == requested
                && cache.origin.equals(origin) && cache.window.equals(window) && cache.boxes.equals(boxes)
                && (!includePartialSupplies || cache.value != MovingPrintWindow.Demand.STOPPED_AT_UNKNOWN)) return cache.value;
        var demand = window.localDemand(boxes, requested, origin.getY(), includePartialSupplies, box -> {
            for (int x = box.minX >> 4; x <= box.maxX >> 4; x++) {
                for (int z = box.minZ >> 4; z <= box.maxZ >> 4; z++) {
                    var chunk = schematic.getChunk(x, z);
                    if (!this.level.hasChunk(x, z) || chunk == null || !chunk.getState().atLeast(ChunkSchematicState.FILLED)) return false;
                }
            }
            return true;
        }, pos -> {
            var required = schematic.getBlockState(pos);
            if (required.isAir() || this.shouldSkipRequiredState(required)) return net.minecraft.world.item.Items.AIR;
            var current = this.level.getBlockState(pos);
            if (BlockMatchResult.matchesPlacement(required, current)) return Items.AIR;
            Item material = this.batchMaterial(pos, current, required);
            if (material != null) return material;
            // These guides consume their block's item, even when their placement order matters.
            Item orderedMaterial = required.getBlock().asItem();
            if (isOrderedRedstoneSupply(orderedMaterial)) return orderedMaterial;
            return current.isAir() ? PrintPlanner.guideStock(required) : null;
        }, pos -> this.hudStats.isPrintPlacementPending(pos) || !this.level.getBlockState(pos).isAir());
        this.localDemand = new LocalDemandCache(tick, schematic, window, requested, origin, boxes, demand);
        return demand;
    }

    public static boolean isOrderedRedstoneSupply(Item item) {
        return item == Items.REDSTONE || item == Items.REDSTONE_TORCH || item == Items.REPEATER
                || item == Items.COMPARATOR || item == Items.OBSERVER || item == Items.PISTON
                || item == Items.STICKY_PISTON || item == Items.LEVER || item == Items.REDSTONE_LAMP;
    }

    private MovingPrintWindow updateMovement() {
        var window = MovingPrintWindow.of(this.player);
        this.targets.updateMovement(window);
        return window;
    }

    @Override
    protected void onInventoryAvailabilityChanged(Predicate<Item[]> gained) {
        this.invalidateInventoryHints();
        this.targets.wakeMaterials(gained);
        this.printTasks.wakeMaterials(gained);
    }

    @Override
    protected boolean isSchematicBlockHandler() {
        return true;
    }

    @Override
    protected void preprocess() {
        long emptySlots = this.inventoryAvailability.emptyMaterialSlots();
        long freedSlots = emptySlots & ~this.emptyMaterialSlots;
        this.emptyMaterialSlots = emptySlots;
        if (freedSlots != 0) {
            // A free main inventory or hotbar slot can unblock a carried-box withdrawal.
            boolean boxSpace = (freedSlots & ((1L << Inventory.INVENTORY_SIZE) - 1L)) != 0;
            Set<Item> waiting = boxSpace ? this.takePrintSpaceWaits.get() : Set.of();
            Predicate<Item[]> boxed = waiting.isEmpty() ? null : items -> {
                if (items != null) {
                    for (Item item : items) if (waiting.contains(item)) return true;
                }
                return false;
            };
            this.targets.wakeForInventorySpace(boxed);
            if (boxed != null) this.printTasks.wakeMaterials(boxed);
        }
        if (this.targets.hasPendingHandSwitch()) {
            this.targets.resumeHandSwitch(this.level.getGameTime(), this.inventorySwitchGuard::matchesCurrentHand);
        }
        this.printTasks.tick(this.level, this.litematica.schematicWorld());
        this.updatePrintSkipCache();
        if (this.targets.setSortedMode(Configs.Print.PRINT_SORT_TARGETS.getBooleanValue())) {
            this.requestFullScan();
        }
        int actionConfigHash = this.getActionConfigHash();
        if (this.observedActionConfigHash != Integer.MIN_VALUE
                && this.observedActionConfigHash != actionConfigHash) {
            this.targets.invalidateCandidates();
            this.requestFullScan();
        }
        this.observedActionConfigHash = actionConfigHash;
        if (Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) this.updateMovement();
    }

    @Override
    protected void onRuntimeReset() {
        this.invalidateInventoryHints();
        this.previewChecks = null;
        this.scanEngine.resetOwner("print_sorted");
        RailGuide.clearRepairState();
        this.action = null;
        this.printTaskAction = null;
        this.ctx = null;
        this.iterationBox = null;
        this.printTasks.resetWorkflows();
        this.fallingPlacements.clear();
        this.placementExecutor.clearMaterialHistory();
        this.targets.clear();
        this.observedActionConfigHash = Integer.MIN_VALUE;
        this.emptyMaterialSlots = 0L;
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        this.placementExecutor.beginIteration();
        this.iterationBox = playerInteractionBox;
        WorldSchematic schematic = this.litematica.schematicWorld();
        List<PrinterBox> sourceBoxes = this.getScanSourceBoxes(playerInteractionBox);
        List<BlockPos> released = this.printTasks.retainWithin(sourceBoxes, this::hasInFlightWorkflowOwnership);
        String owner = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() ? "print_sorted" : NAME;
        for (BlockPos pos : released) this.scanEngine.reoffer(owner, pos);
        this.targets.retainWithin(sourceBoxes, this.createScanReachPredicate().and(this.createSelectionRangePredicate()));
        List<BlockPos> runnableTasks = this.printTasks.readyTargetPositions();
        BlockPos miningPos = this.activeWaterMiningPos();
        BlockPos continuation = schematic == null || this.player == null
                || miningPos != null || this.player.containerMenu != this.player.inventoryMenu
                ? null : this.hudStats.findUnscheduledContinuation((pos, goal) ->
                    this.canReachIterationPosition(pos) && this.isInSelectionRange(pos) && this.isSchematicBlock(pos)
                            && sourceBoxes.stream().anyMatch(box -> box.contains(pos))
                            && !this.printTasks.isActiveTaskPos(pos)
                            && schematic.getBlockState(pos) == goal
                            && this.hudStats.matchesUnscheduledContinuation(pos, this.level.getBlockState(pos)));
        ScanCandidateIterable ready = this.targets.readyOrdinaryTargets(this.level.getGameTime(), continuation,
                continuation != null && this.inventorySwitchGuard.printInventory().isConflicted(),
                pos -> {
                    // The iterator offers this position only once. Keep its priority for
                    // the next iteration if an existing resource fence prevents dispatch.
                    if (!this.inventorySwitchGuard.printInventory().isConflicted()
                            && !this.actionBroker.isResourceHeldByOther(ResourceLease.MAIN_HAND, this.getId())) {
                        this.hudStats.consumeContinuationPriority(pos);
                    }
                });
        boolean hasReady = ready.availability() == ScanAvailability.READY;
        Iterable<BlockPos> normalPositions;
        if (hasReady && Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) {
            // A newly arrived device can interrupt a still-ready round. Only a drained round opens the cold tail.
            normalPositions = ScanCandidateIterable.thenBuffered(ready, () -> ready.availability() == ScanAvailability.READY
                    ? List.of() : this.getNormalIterationPositions(playerInteractionBox, schematic));
        } else {
            Iterable<BlockPos> source = this.getNormalIterationPositions(playerInteractionBox, schematic);
            normalPositions = hasReady ? ScanCandidateIterable.prepend(ready, source)
                    : this.targets.mergeOrdinaryTargets(source, this.level.getGameTime());
        }
        if (runnableTasks.isEmpty() && miningPos == null) return normalPositions;
        List<BlockPos> priority = new ArrayList<>();
        if (miningPos != null) priority.add(miningPos);
        priority.addAll(runnableTasks);
        return ScanCandidateIterable.prepend(priority, normalPositions);
    }

    @Override protected String getPreviewScanOwner() {
        return Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() ? "print_sorted" : NAME;
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic == null) return null;
        long now = this.level.getGameTime();
        long dirty = this.scanEngine.dirtyVersion();
        long source = this.scanEngine.printSourceRevision();
        if (this.previewChecks == null || this.previewChecks.tick != now || this.previewChecks.dirtyVersion != dirty
                || this.previewChecks.sourceRevision != source || this.previewChecks.schematic != schematic) {
            this.previewChecks = new PreviewChecks(schematic, now, dirty, source, new HashMap<>());
        }
        BlockPos active = this.activeWaterMiningPos();
        if (active != null) return this.isUnfinishedPreview(active) ? active : null;
        Set<BlockPos> skipped = new HashSet<>();
        for (BlockPos pos : this.printTasks.readyTargetPositions()) {
            if (this.isUnfinishedPreview(pos)) return pos;
            skipped.add(pos);
            if (skipped.size() == MAX_PREVIEW_CHECKS) return null;
        }
        // Rank from queue metadata first. A moving material group may contain thousands
        // of positions; only the shortlisted heads should cause a live world lookup.
        Predicate<BlockPos> unseen = pos -> !skipped.contains(pos);
        while (skipped.size() < MAX_PREVIEW_CHECKS) {
            BlockPos next = this.targets.peekReadyTarget(now, unseen);
            if (next == null) break;
            if (!this.printTasks.isActiveTaskPos(next) && !this.targets.isWaitingForRecheck(next)
                    && this.isUnfinishedPreview(next)) return next;
            skipped.add(next);
        }
        return null;
    }

    private boolean isUnfinishedPreview(BlockPos pos) {
        if (!PrintPlanner.canInspect(this.hudStats.isPrintPlacementPending(pos),
                InteractionUtils.getRuntime().isRecentlyBroken(pos), this.printTasks.isActiveTaskPos(pos))
                || !this.isPreviewPositionAllowed(pos)) return false;
        var checked = this.previewChecks.unfinished;
        Boolean known = checked.get(pos);
        if (known != null) return known;
        if (checked.size() >= MAX_PREVIEW_CHECKS) return false;
        BlockState required = this.previewChecks.schematic.getBlockState(pos);
        BlockState current = this.level.getBlockState(pos);
        boolean unfinished = (!required.isAir() || Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue())
                && !this.shouldSkipRequiredState(required)
                && !BlockMatchResult.matchesPlacement(required, current)
                && !(required.getBlock() instanceof PistonBaseBlock && current.is(required.getBlock())
                    && required.getValue(PistonBaseBlock.FACING) == current.getValue(PistonBaseBlock.FACING));
        checked.put(pos.immutable(), unfinished);
        return unfinished;
    }

    @Override
    protected void stopIteration(boolean interrupt) {
        PrinterBox box = this.iterationBox;
        this.iterationBox = null;
        if (box == null || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()
                || this.level == null || this.player == null) return;
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic == null) return;
        List<PrinterBox> sourceBoxes = this.getScanSourceBoxes(box);
        if (!sourceBoxes.isEmpty()) {
            this.targets.replenishSortedPositions(sourceBoxes, this.level, schematic,
                    this.player, this.getScanGuardLimit());
        }
    }

    private Iterable<BlockPos> getNormalIterationPositions(
            PrinterBox playerInteractionBox,
            @Nullable WorldSchematic schematic
    ) {
        if (!Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) {
            this.targets.clearSorted();
            return this.getCachedFilteredIterationPositions(
                    playerInteractionBox, ScanIntent.PRINT, this.targets::acceptScanCandidate);
        }
        if (schematic == null || player == null) {
            this.targets.clearSorted();
            return playerInteractionBox;
        }
        List<PrinterBox> scanSourceBoxes = this.getScanSourceBoxes(playerInteractionBox);
        if (scanSourceBoxes.isEmpty()) {
            this.targets.clearSorted();
            return List.of();
        }
        return this.targets.sortedPositions(scanSourceBoxes, level, schematic, player, getScanGuardLimit());
    }

    @Override
    public boolean canIterationBlockPos(BlockPos blockPos) {
        this.targets.removeRetry(blockPos);
        this.action = null;
        this.printTaskAction = null;
        this.ctx = null;
        BlockPos miningPos = this.activeWaterMiningPos();
        if (miningPos != null && !miningPos.equals(blockPos)) {
            // A slow ice break owns vanilla's single mining slot and its held item until
            // it finishes. Another workflow or placement would reset that progress.
            this.onIterationDeferred(blockPos);
            return false;
        }
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic == null) return false;
        if (!PrintPlanner.canInspect(this.hudStats.isPrintPlacementPending(blockPos),
                InteractionUtils.getRuntime().isRecentlyBroken(blockPos), this.printTasks.isActiveTaskPos(blockPos))) {
            this.onIterationDeferred(blockPos);
            return false;
        }
        this.ctx = new SchematicBlockContext(client, level, schematic, blockPos);
        if (this.ctx.requiredState.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                && this.fallingPlacements.blocks(
                        blockPos,
                        this.level.getGameTime(),
                        Configs.Placement.FALLING_CHECK.getBooleanValue(),
                        (pendingPos, expectedState) -> this.level.getBlockState(pendingPos).equals(expectedState)
                )) {
            this.targets.deferUntil(blockPos, this.level.getGameTime() + 4L);
            return false;
        }
        if (this.shouldSkipRequiredState(ctx.requiredState)) {
            return false;
        }
        PrintTaskBuildResult taskResult = this.printTasks.buildAction(ctx);
        if (taskResult.handled()) {
            if (!taskResult.hasAction()) {
                return false;
            }
            this.action = taskResult.action();
            this.printTaskAction = taskResult.actionHandle();
            return true;
        }
//        Action action = guide.getAction(ctx);
        Optional<Action> action = this.guides.buildAction(ctx,
                pos -> ConfigUtils.isEnable() && ConfigUtils.isPrintMode()
                        && this.canReachIterationPosition(pos) && this.isInSelectionRange(pos) && this.isSchematicBlock(pos));
        if (action.isEmpty()) {
            if (!BlockMatchResult.matchesPlacement(this.ctx.requiredState, this.ctx.currentState)) {
                this.targets.deferUntil(blockPos, this.level.getGameTime() + 4L);
                this.hudStats.recordDeferred(HudStatsManager.Mode.PRINT, HudStatus.NO_VALID_FACE);
            }
            return false;
        }
        this.action = action.get();
        this.printTaskAction = this.printTasks.createActionHandle(ctx, this.action);
        return true;
    }

    @Override
    protected void onIterationDeferred(BlockPos pos) {
        boolean workflow = this.printTasks.isActiveTaskPos(pos);
        this.targets.onResult(pos, PrintPlacementResult.deferred(false), workflow);
        if (workflow && this.ctx != null && this.ctx.blockPos.equals(pos)) {
            this.printTasks.onActionDeferred(this.ctx);
        }
    }

    @Override
    protected void onIterationOutsideReach(BlockPos pos) {
        this.targets.retainOutsideReach(pos);
    }

    private void updatePrintSkipCache() {
        List<String> skipList = Configs.Print.PRINT_SKIP_LIST.getStrings();
        if (skipList.equals(this.printSkipListCache)) {
            return;
        }
        this.printSkipListCache = new ArrayList<>(skipList);
        this.printSkipFilters = this.printSkipListCache.toArray(new String[0]);
    }

    private int getActionConfigHash() {
        int result = Boolean.hashCode(Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_SKIP.getBooleanValue());
        result = 31 * result + this.printSkipListCache.hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_REPLACE.getBooleanValue());
        result = 31 * result + Configs.Print.REPLACEABLE_LIST.getStrings().hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.REPLACE_CORAL.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.STRIP_LOGS.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.NOTE_BLOCK_TUNING.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.SAFELY_OBSERVER.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.FILL_COMPOSTER.getBooleanValue());
        result = 31 * result + Configs.Print.FILL_COMPOSTER_WHITELIST.getStrings().hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Print.BONEMEAL_CROPS.getBooleanValue());
        result = 31 * result + Configs.Print.BONEMEAL_CROPS_CLICKS.getIntegerValue();
        result = 31 * result + Boolean.hashCode(Configs.Print.REPAIR_RAIL_SHAPE.getBooleanValue());
        return result;
    }

    private boolean shouldSkipRequiredState(BlockState requiredState) {
        return PrintPlanner.skipRequiredState(requiredState,
                Configs.Print.PRINT_SKIP.getBooleanValue(), this.printSkipFilters);
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        PrintTaskAction taskAction = this.printTaskAction;
        PrintPlacementResult result;
        BlockPos deferredOrigin = blockPos.immutable();
        this.executingPlacement = true;
        try {
            result = this.placementExecutor.execute(this.ctx, this.action, taskAction,
                    taskAction == null ? this.inventoryRecoveryContinuation() : null,
                    taskAction == null ? () -> this.targets.onDeferredCancelled(deferredOrigin) : null);
        } finally {
            this.executingPlacement = false;
        }
        if (result.taskEvent() == PrintPlacementResult.TaskEvent.SUCCESS
                || result.taskEvent() == PrintPlacementResult.TaskEvent.HAND_SWITCHED) this.invalidateInventoryHints();
        if (result.taskEvent() == PrintPlacementResult.TaskEvent.FAILURE) {
            me.aleksilassila.litematica.printer.render.OperationHighlights.emit(blockPos,
                    me.aleksilassila.litematica.printer.enums.HighlightType.FAILED);
        }
        this.targets.onResult(blockPos, result, taskAction != null);
        if (taskAction == null) {
            if (result.taskEvent() == PrintPlacementResult.TaskEvent.HAND_SWITCHED) {
                this.targets.waitForHandSwitch(blockPos, this.level.getGameTime(), this.inventorySwitchGuard.receipt());
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.MATERIAL_UNAVAILABLE) {
                Item[] materials = this.action.getRequiredItems(this.ctx.requiredState.getBlock());
                boolean noItems = materials == null || materials.length == 0;
                if (this.action.getRequiredStackPredicate() == null && (noItems || materials.length == 1 && materials[0] == Items.AIR)) {
                    this.targets.waitForEmptyHand(blockPos, this.level.getGameTime());
                } else {
                    BlockPos origin = blockPos.immutable();
                    boolean queuedWithoutLease = !noItems && this.placementExecutor.guardUnopenedPrint(materials, () -> {
                        if (this.canReachIterationPosition(origin) && this.isInSelectionRange(origin)) return true;
                        this.targets.releaseUnopenedWithdrawal(origin);
                        return false;
                    });
                    this.targets.waitForMaterial(blockPos, this.level.getGameTime(), result.skipIteration(), materials, queuedWithoutLease);
                }
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.WITHDRAWAL_DEFERRED) {
                this.targets.deferUntil(blockPos, this.level.getGameTime() + 1L);
            } else if (result.taskEvent() == PrintPlacementResult.TaskEvent.WORLD_BLOCKED) {
                this.targets.deferUntil(blockPos, this.level.getGameTime() + 4L);
            }
        }
        if (!result.consumedEffectiveExecution()) {
            setIterationConsumedEffectiveExecution(false);
        }
        if (taskAction != null) {
            this.applyTaskEvent(taskAction, result);
        }
        if (result.skipIteration()) {
            skipIteration.set(true);
        }
        if (result.cooldownTicks() >= 0) {
            setBlockPosCooldown(blockPos, result.cooldownTicks());
        }
    }

    private @Nullable Runnable inventoryRecoveryContinuation() {
        if (!(this.action instanceof ClickAction)
                || !this.ctx.requiredState.is(Blocks.REPEATER) && !this.ctx.requiredState.is(Blocks.COMPARATOR)
                    && !this.ctx.requiredState.is(Blocks.REDSTONE_WIRE)
                || !this.inventorySwitchGuard.printInventory().isConflicted()
                || this.hudStats.confirmedDeviceTarget(this.ctx.blockPos) != this.ctx.requiredState) return null;
        SchematicBlockContext context = this.ctx;
        Action adjustment = this.action;
        LocalPlayer player = this.player;
        long tick = context.level.getGameTime();
        return () -> this.resumeRecoveredAdjustment(context, adjustment, player, tick);
    }

    private void resumeRecoveredAdjustment(SchematicBlockContext context, Action adjustment, LocalPlayer player, long tick) {
        // The interrupted iteration already admitted this adjustment to its budget for this tick.
        if (this.ctx != context || this.action != adjustment || this.printTaskAction != null
                || this.mc.level != context.level || this.mc.player != player || this.mc.gameMode != this.gameMode
                || this.mc.getConnection() != this.connection || context.level.getGameTime() != tick
                //#if MC > 260100
                //$$ || this.mc.gui.screen() != null
                //#else
                || this.mc.screen != null
                //#endif
                || !ConfigUtils.isEnable() || !ConfigUtils.isPrintMode()
                || this.litematica.schematicWorld() != context.schematic
                || player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()
                || this.actionBroker.isResourceHeld(ResourceLease.INVENTORY)
                || this.actionBroker.isResourceHeld(ResourceLease.MAIN_HAND)
                || this.actionBroker.isResourceHeld(ResourceLease.CONTAINER)
                || this.actionBroker.isResourceHeld(ResourceLease.LOOK)
                || this.actionBroker.isResourceHeld(ResourceLease.INTERACTION)) return;
        BlockPos pos = context.blockPos;
        PrinterBox scope = this.playerInteractionBox.get();
        if (scope == null || !this.canReachIterationPosition(pos) || !this.isInSelectionRange(pos)
                || !this.isSchematicBlock(pos) || this.getScanSourceBoxes(scope).stream().noneMatch(box -> box.contains(pos))
                || this.hudStats.confirmedDeviceTarget(pos) != context.requiredState
                || !this.canContinueConfirmedDevice(pos, context.requiredState, context.schematic)
                || !BlockMatchResult.matchesPlacementConfirmation(context.currentState, context.level.getBlockState(pos))) return;
        this.executeIteration(pos, new AtomicReference<>(false));
    }

    private void applyTaskEvent(PrintTaskAction taskAction, PrintPlacementResult result) {
        switch (result.taskEvent()) {
            case SUCCESS -> this.printTasks.onActionSuccess(taskAction, this.ctx, this.action);
            case QUEUED -> this.printTasks.onActionQueued(taskAction, this.ctx, this.action);
            case DEFERRED, HAND_SWITCHED, WITHDRAWAL_DEFERRED -> this.printTasks.onActionDeferred(this.ctx);
            case CANCELLED -> this.printTasks.onActionCancelled(taskAction, this.ctx, this.action);
            case MATERIAL_UNAVAILABLE -> this.printTasks.onMaterialUnavailable(this.ctx, result.skipIteration(),
                    this.action.getRequiredItems(this.ctx.requiredState.getBlock()));
            case WORLD_BLOCKED -> {
                // Falling blocks are ordinary targets, not multi-stage workflow actions.
            }
            case FAILURE -> this.printTasks.onActionFailure(taskAction, this.ctx, this.action);
        }
    }

    @Override
    public boolean isBlockPosOnCooldown(@Nullable BlockPos pos) {
        if (this.printTasks.isActiveTaskPos(pos)) {
            return false;
        }
        if (!super.isBlockPosOnCooldown(pos)) return false;
        if (pos == null || this.level == null) return true;
        var expected = this.hudStats.confirmedDeviceTarget(pos);
        return expected == null || !this.canContinueConfirmedDevice(pos, expected, this.litematica.schematicWorld());
    }

    private boolean canContinueConfirmedDevice(BlockPos pos, BlockState expected, @Nullable WorldSchematic schematic) {
        return schematic != null && schematic.getBlockState(pos) == expected
                && this.hudStats.matchesConfirmedDeviceState(pos, this.level.getBlockState(pos));
    }

}
