package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.litematica.world.WorldSchematic;
import net.minecraft.client.multiplayer.ClientLevel;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.guide.guides.LeavesGuide;
import me.aleksilassila.litematica.printer.guide.guides.RailGuide;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskAction;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintWorkflowScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.FallingPlacementTracker;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.handler.handlers.print.MovingPrintWindow;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

public class PrintHandler extends IterationHandler {
    public final static String NAME = "print";

    final Guides guides = new Guides();
    Action action;
    boolean executingPlacement;
    @Nullable
    PrintTaskAction printTaskAction;

    SchematicBlockContext ctx;
    @Nullable PrinterBox iterationBox;
    final PrintWorkflowScheduler printTasks;
    final PrintTargetScheduler targets;
    final PrintPlacementExecutor placementExecutor;
    final InventorySwitchGuard inventorySwitchGuard;
    private final Supplier<Set<Item>> takePrintSpaceWaits;
    final FallingPlacementTracker fallingPlacements = new FallingPlacementTracker();
    long reserveCheckTick = Long.MIN_VALUE;
    Item checkedHand, reservedHand;
    int checkedCount, checkedLimit;
    final Reference2IntOpenHashMap<Item> looseCounts = new Reference2IntOpenHashMap<>();
    long looseTick = Long.MIN_VALUE;
    int looseReserve;
    boolean loosePerStack;
    LocalDemandCache localDemand;
    PreviewChecks previewChecks;

    // A marker may look past stale entries, but must not re-scan a large print queue.
    record PreviewChecks(WorldSchematic schematic, long tick, long dirtyVersion, long sourceRevision,
                                 Map<BlockPos, Boolean> unfinished) {}

    record LocalDemandCache(long tick, WorldSchematic schematic, MovingPrintWindow window, Item requested,
                                    BlockPos origin, List<PrinterBox> boxes, MovingPrintWindow.Demand value) {}

    private List<String> printSkipListCache = List.of();
    private String[] printSkipFilters = new String[0];
    private int observedActionConfigHash = Integer.MIN_VALUE;
    private long emptyMaterialSlots;

    public PrintHandler(PrinterRuntime runtime) {
        super(runtime, NAME, PrintModeType.PRINTER, Configs.Core.PRINT, Configs.Print.PRINT_SELECTION_TYPE);
        this.inventorySwitchGuard = runtime.inventorySwitchGuard();
        this.takePrintSpaceWaits = runtime::takePrintSpaceWaits;
        this.printTasks = new PrintWorkflowScheduler(runtime::currentTick, runtime.strippableBlocks(),
                pos -> this.scanEngine.reoffer(this.getPreviewScanOwner(), pos));
        this.targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(this.scanEngine,
                () -> PrintMaterialDemand.heldBatchMaterial(this),
                pos -> PrintMaterialDemand.batchMaterial(this, pos),
                () -> Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue() == 0, () -> this.reservedHand,
                () -> PrintMaterialDemand.carriedBatchMaterials(this)), () -> {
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
                runtime.materialRequests(), this.scanEngine.fluidContainment());
    }

    public SchematicBlockContext getContext() {
        return ctx;
    }

    void invalidateInventoryHints() {
        this.reserveCheckTick = Long.MIN_VALUE;
        this.looseTick = Long.MIN_VALUE;
        this.localDemand = null;
    }

    public void reconcilePlacementPrediction(ClientLevel level, BlockPos pos, int sequence, BlockState actual) {
        if (!this.printTasks.hasActiveWorkflow()) return;
        WorldSchematic schematic = this.litematica.schematicWorld();
        if (schematic != null) this.printTasks.reconcilePlacementPrediction(level, schematic, pos, sequence, actual);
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
    BlockPos activeWaterMiningPos() {
        if (!(this.gameMode instanceof MiningInteractionPort port) || !port.isDestroying()) return null;
        BlockPos pos = port.destroyPos();
        return this.printTasks.isBreakingTaskPos(pos)
                && (port.matchesDestroyTarget(pos) || RuntimeAccess.get().toolSwitchService()
                    .canContinueReservedBreak(pos, this.level.getBlockState(pos), port.destroyingItem()))
                && this.canReachIterationPosition(pos) && this.isInSelectionRange(pos)
                && this.isSchematicBlock(pos) && InteractionUtils.canBreakBlock(pos)
                && InteractionUtils.breakRestriction(this.level.getBlockState(pos)) ? pos : null;
    }

    boolean hasInFlightWorkflowOwnership(BlockPos pos) {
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
        return PrintMaterialDemand.upcomingOrdinaryMaterials(this);
    }

    /** Additional stock for an owned print menu. It does not change target order or start a request. */
    public List<Item> additionalMaterialsInOpenBox() {
        return PrintMaterialDemand.additionalMaterialsInOpenBox(this);
    }

    public List<Item> additionalMaterialsInOpenBox(boolean reclaimingSpace) {
        return PrintMaterialDemand.additionalMaterialsInOpenBox(this, reclaimingSpace);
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
        return PrintMaterialDemand.movingReturnDemand(this, requested);
    }

    public static boolean isOrderedRedstoneSupply(Item item) {
        return item == Items.REDSTONE || item == Items.REDSTONE_TORCH || item == Items.REPEATER
                || item == Items.COMPARATOR || item == Items.OBSERVER || item == Items.PISTON
                || item == Items.STICKY_PISTON || item == Items.LEVER || item == Items.REDSTONE_LAMP;
    }

    MovingPrintWindow updateMovement() {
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
        LeavesGuide.clearRepairState();
        this.action = null;
        this.printTaskAction = null;
        this.ctx = null;
        this.iterationBox = null;
        this.printTasks.resetWorkflows();
        this.fallingPlacements.clear();
        this.placementExecutor.clearMaterialHistory();
        this.scanEngine.fluidContainment().clear();
        this.targets.clear();
        this.observedActionConfigHash = Integer.MIN_VALUE;
        this.emptyMaterialSlots = 0L;
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        return PrintIterationTargets.getIterationPositions(this, playerInteractionBox);
    }

    @Override protected String getPreviewScanOwner() {
        return Configs.Print.PRINT_SORT_TARGETS.getBooleanValue() ? "print_sorted" : NAME;
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        return PrintIterationTargets.peekQueuedIterationTarget(this);
    }

    @Override
    protected void stopIteration(boolean interrupt) {
        PrintIterationTargets.stopIteration(this, interrupt);
    }

    @Override
    public boolean canIterationBlockPos(BlockPos blockPos) {
        return PrintIterationTargets.canIterationBlockPos(this, blockPos);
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
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(me.aleksilassila.litematica.printer.printer.action.IronTrapdoorDebugAction.allowed(this.player));
        result = 31 * result + Boolean.hashCode(Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_SKIP.getBooleanValue());
        result = 31 * result + this.printSkipListCache.hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_REPLACE.getBooleanValue());
        result = 31 * result + Configs.Print.REPLACEABLE_LIST.getStrings().hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.REPLACE_CORAL.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue());
        result = 31 * result + Boolean.hashCode(me.aleksilassila.litematica.printer.config.BucketPrintOptions.WATER.getBooleanValue());
        result = 31 * result + Boolean.hashCode(me.aleksilassila.litematica.printer.config.BucketPrintOptions.LAVA.getBooleanValue());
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

    boolean shouldSkipRequiredState(BlockState requiredState) {
        return PrintPlanner.skipRequiredState(requiredState,
                Configs.Print.PRINT_SKIP.getBooleanValue(), this.printSkipFilters);
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        PrintIterationActions.executeIteration(this, blockPos, skipIteration);
    }

    @Override
    public boolean isBlockPosOnCooldown(@Nullable BlockPos pos) {
        if (this.printTasks.isActiveTaskPos(pos)) {
            return false;
        }
        if (!super.isBlockPosOnCooldown(pos)) return false;
        if (pos == null || this.level == null) return true;
        var expected = this.hudStats.confirmedDeviceTarget(pos);
        return expected == null || !PrintIterationActions.canContinueConfirmedDevice(this, pos, expected, this.litematica.schematicWorld());
    }
}
