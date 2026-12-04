package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.config.ConfiguredPlacementSettings;
import me.aleksilassila.litematica.printer.feature.SharedPlacementSettings;
import me.aleksilassila.litematica.printer.feature.fluid.FluidPlanner;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.StableCandidateMerge;
import me.aleksilassila.litematica.printer.handler.scan.BoundedTargetSet;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.MaterialSelector;
import me.aleksilassila.litematica.printer.utils.RegistryFilterResolver;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

public class FluidHandler extends FeatureModuleBase {
    private final SharedPlacementSettings placementSettings;
    public final static String NAME = "fluid";
    private List<String> fillBlocks = new ArrayList<>();
    private List<Item> fillItems = new ArrayList<>();
    private Item[] fillItemArray = new Item[0];

    private List<String> fluidBlocks = new ArrayList<>();
    private Set<Fluid> fluids = Set.of();
    private int observedScanConfigHash = Integer.MIN_VALUE;
    private ItemStack rejectedFillStack;
    private final Set<BlockPos> retryTargets = new BoundedTargetSet(BoundedTargetSet.DEFAULT_CAPACITY, null,
            pos -> this.scanEngine.reoffer(this.getId(), pos));
    private final Set<BlockPos> inFlightTargets = new LinkedHashSet<>();
    private final Map<BlockPos, Long> inFlightSince = new HashMap<>();

    public FluidHandler(PrinterRuntime runtime) {
        this(runtime, new ConfiguredPlacementSettings());
    }

    public FluidHandler(PrinterRuntime runtime, SharedPlacementSettings placementSettings) {
        super(runtime, NAME, PrintModeType.FLUID, Configs.Core.FLUID, Configs.Fluid.FLUID_SELECTION_TYPE, true);
        this.placementSettings = placementSettings;
        runtime.events().subscribe(event -> {
            if (event instanceof RuntimeEvent.BlockUpdated update) {
                BlockPos pos = new BlockPos(update.x(), update.y(), update.z());
                boolean pending = this.inFlightTargets.remove(pos);
                if (pending) this.inFlightSince.remove(pos);
                if (pending || this.retryTargets.contains(pos)) {
                    if (!this.isTargetFluid(pos)) this.retryTargets.remove(pos);
                    else if (pending) this.retryTargets.add(pos);
                }
            }
        });
    }

    @Override
    protected int getTickInterval() {
        return Configs.Placement.PLACE_INTERVAL.getIntegerValue();
    }

    @Override
    protected int getMaxEffectiveExecutionsPerTick() {
        return Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
    }

    @Override
    protected void preprocess() {
        this.refreshTargetStates();
        // 填充方块
        List<String> fileBlocks = Configs.Fluid.FLUID_REPLACE_BLOCK_LIST.getStrings();
        if (!fileBlocks.equals(fillBlocks)) {
            fillBlocks = new ArrayList<>(fileBlocks);
            fillItems = new ArrayList<>();
            if (!fileBlocks.isEmpty()) {
                fillItems.addAll(RegistryFilterResolver.resolveItems(fillBlocks));
            }
            fillItemArray = fillItems.toArray(new Item[0]);
        }
        // 流体方块
        List<String> fluidBlocks = Configs.Fluid.FLUID_LIST.getStrings();
        if (!fluidBlocks.equals(this.fluidBlocks)) {
            this.fluidBlocks = new ArrayList<>(fluidBlocks);
            fluids = fluidBlocks.isEmpty() ? Set.of() : RegistryFilterResolver.resolveFluids(this.fluidBlocks);
        }
        if (fillItems.isEmpty()) {
            this.hudStats.recordStatus(HudStatsManager.Mode.FLUID, HudStatus.NO_FLUID_BLOCK);
        } else if (this.fluidBlocks.isEmpty()) {
            this.hudStats.recordStatus(HudStatsManager.Mode.FLUID, HudStatus.NO_FLUID_CONFIG);
        } else {
            this.hudStats.recordStatus(HudStatsManager.Mode.FLUID, HudStatus.RUNNING);
        }
        int scanConfigHash = this.getScanConfigHash();
        if (this.rejectedFillStack != null && !ItemStack.isSameItemSameComponents(this.rejectedFillStack, this.player.getMainHandItem())
                || this.observedScanConfigHash != Integer.MIN_VALUE
                && this.observedScanConfigHash != scanConfigHash) {
            this.rejectedFillStack = null;
            this.scanEngine.resetOwner(NAME);
            this.requestFullScan();
        }
        this.observedScanConfigHash = scanConfigHash;
    }

    @Override
    protected void onRuntimeReset() {
        this.fillBlocks = new ArrayList<>();
        this.fillItems = new ArrayList<>();
        this.fillItemArray = new Item[0];
        this.fluidBlocks = new ArrayList<>();
        this.fluids = Set.of();
        this.observedScanConfigHash = Integer.MIN_VALUE;
        this.rejectedFillStack = null;
        this.retryTargets.clear();
        this.inFlightTargets.clear();
        this.inFlightSince.clear();
    }

    @Override
    protected boolean hasRunnableIterationWork() {
        return !this.retryTargets.isEmpty();
    }

    @Override
    protected boolean hasWaitingIterationWork() {
        return !this.inFlightTargets.isEmpty();
    }

    private void refreshTargetStates() {
        if (this.level == null) return;
        long now = this.level.getGameTime();
        List<BlockPos> stale = new ArrayList<>();
        for (Map.Entry<BlockPos, Long> entry : this.inFlightSince.entrySet()) {
            BlockPos pos = entry.getKey();
            if (!this.inFlightTargets.contains(pos) || !this.isTargetFluid(pos)) {
                stale.add(pos);
            } else if (now > entry.getValue()) {
                this.retryTargets.add(pos);
                stale.add(pos);
            }
        }
        for (BlockPos pos : stale) {
            this.inFlightTargets.remove(pos);
            this.inFlightSince.remove(pos);
        }
    }

    @Override
    protected boolean canIterate() {
        return !fillItems.isEmpty() && !fluids.isEmpty();
    }

    @Override
    protected boolean iterationPositionsPrefilterReachAndSelection() {
        return true;
    }

    @Override
    protected boolean iterationPositionsAreExactCandidates() {
        return true;
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        List<PrinterBox> scanSourceBoxes = this.getScanSourceBoxes(playerInteractionBox);
        Predicate<BlockPos> selectionPredicate = this.createSelectionRangePredicate();
        Predicate<BlockPos> reachPredicate = this.createScanReachPredicate();
        List<BlockPos> retainedTargets = StableCandidateMerge.collectRetries(this.retryTargets,
                pos -> !this.inFlightTargets.contains(pos) && reachPredicate.test(pos) && selectionPredicate.test(pos),
                this::isTargetFluid);
        if (scanSourceBoxes.isEmpty()) {
            return StableCandidateMerge.merge(retainedTargets, List.of(), this.scanEngine.targetComparator(NAME));
        }

        // Keep fresh discovery lazy; ordinary retries join at their stable construction rank.
        Iterable<BlockPos> source = this.scanEngine.iterable(
                NAME,
                scanSourceBoxes,
                this.level,
                null,
                this.player,
                this.getScanGuardLimit(),
                ScanIntent.FLUID,
                pos -> this.isReadyFluidTarget(pos)
                        && !this.retryTargets.contains(pos)
                        && !this.inFlightTargets.contains(pos),
                pos -> reachPredicate.test(pos) && selectionPredicate.test(pos)
        );
        return StableCandidateMerge.merge(retainedTargets, source, this.scanEngine.targetComparator(NAME),
                pos -> this.retryTargets.add(pos.immutable()));
    }

    @Override
    public boolean canIterationBlockPos(BlockPos blockPos) {
        return this.isTargetFluid(blockPos);
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        return this.peekRetainedIterationTarget(this.retryTargets, pos -> !this.inFlightTargets.contains(pos));
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (this.inFlightTargets.contains(blockPos)) {
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        if (!this.isTargetFluid(blockPos)) {
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        boolean placeInAir = this.placementSettings.placeInAir();
        ItemStack held = player.getMainHandItem();
        Item[] options = this.fillItemArray;
        Direction clickSide = null;
        for (Item item : options) {
            if (held.is(item)) {
                clickSide = this.drainFace(blockPos, held, placeInAir);
                break;
            }
        }
        if (clickSide == null) options = this.drainMaterials(blockPos, options, held, placeInAir);
        AtomicBoolean missing = null;
        while (options.length > 0) {
            boolean selectedMaterial;
            if (clickSide == null) {
                var lookup = new AtomicBoolean();
                missing = lookup;
                selectedMaterial = MaterialSelector.switchToItems(player, options, -1, MaterialRequest.Source.FLUID,
                        absent -> lookup.set(true), false);
            } else {
                selectedMaterial = InventoryUtils.switchToItems(player, options, MaterialRequest.Source.FLUID);
            }
            if (!selectedMaterial) {
                if (missing != null && missing.get()) break;
                this.deferForFluidMaterial(blockPos, options, skipIteration);
                return;
            }
            ItemStack selected = player.getMainHandItem();
            if (selected != held || clickSide == null) clickSide = this.drainFace(blockPos, selected, placeInAir);
            if (clickSide != null) break;
            // An inventory stack can carry different block-state components from its item default.
            Item[] remaining = this.drainMaterials(blockPos, options, selected, placeInAir);
            if (remaining.length >= options.length) break;
            options = remaining;
            held = selected;
        }
        if (clickSide == null) {
            if (InventoryUtils.switchToBlockStateVariant(player, this.fillItemArray,
                    stack -> this.drainFace(blockPos, stack, placeInAir) != null)) {
                var selected = player.getMainHandItem();
                clickSide = this.drainFace(blockPos, selected, placeInAir);
                options = new Item[]{selected.getItem()};
            } else if (RuntimeAccess.get().inventorySwitchGuard().isWaiting()) {
                this.retryTargets.add(blockPos.immutable());
                this.setIterationConsumedEffectiveExecution(false);
                skipIteration.set(true);
                return;
            }
        }
        if (clickSide == null) {
            if (missing != null && missing.get()) {
                RuntimeAccess.get().materialRequests().request(options, MaterialRequest.Source.FLUID);
                this.deferForFluidMaterial(blockPos, options, skipIteration);
                return;
            }
            var actual = player.getMainHandItem();
            if (this.rejectedFillStack == null || !ItemStack.isSameItemSameComponents(this.rejectedFillStack, actual)) {
                this.rejectedFillStack = actual.copy();
            }
            this.hudStats.recordDeferred(HudStatsManager.Mode.FLUID, HudStatus.NO_VALID_FACE);
            this.retryTargets.remove(blockPos);
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        this.missingMaterials.resolve(options, null);
        BlockPos clickTarget = placeInAir ? blockPos : blockPos.relative(clickSide.getOpposite());
        if (!this.actionBroker.queueClick(
                clickTarget,
                clickSide,
                Vec3.ZERO,
                Implementation.isInteractive(this.level.getBlockState(clickTarget).getBlock()),
                1,
                options.length == 1 ? options : new Item[]{player.getMainHandItem().getItem()},
                ActionPort.ActionSource.FLUID
        )) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FLUID, HudStatus.ACTION_QUEUE_BUSY);
            setIterationConsumedEffectiveExecution(false);
            this.retryTargets.add(blockPos.immutable());
            skipIteration.set(true);
            return;
        }
        BlockState previousState = level.getBlockState(blockPos);
        ActionPort.SendResult sendResult = this.actionBroker.sendQueue(player);
        if (sendResult.isWaiting()) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FLUID, HudStatus.WAITING_LOOK);
            this.retryTargets.add(blockPos.immutable());
            skipIteration.set(true);
            return;
        }
        if (!sendResult.isSent()) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FLUID, HudStatus.PLACEMENT_NOT_SENT);
            setIterationConsumedEffectiveExecution(false);
            this.retryTargets.add(blockPos.immutable());
            return;
        }
        this.retryTargets.remove(blockPos);
        BlockPos retainedPos = blockPos.immutable();
        this.inFlightTargets.add(retainedPos);
        this.inFlightSince.put(retainedPos, this.level.getGameTime());
        this.hudStats.trackExpectedBlockChange(HudStatsManager.Mode.FLUID, blockPos, previousState);
        this.hudStats.recordRateUnit(HudStatsManager.Mode.FLUID, 1);
        this.hudStats.recordStatus(HudStatsManager.Mode.FLUID, HudStatus.RUNNING);
        this.setBlockPosCooldown(blockPos, ConfigUtils.getPlaceCooldown());
    }

    private void deferForFluidMaterial(BlockPos target, Item[] materials, AtomicReference<Boolean> stop) {
        this.hudStats.recordDeferred(HudStatsManager.Mode.FLUID, HudStatus.MISSING_FLUID_FILL_BLOCK);
        this.missingMaterials.recordMissing(materials, null, null, this.level.getGameTime());
        this.setIterationConsumedEffectiveExecution(false);
        this.retryTargets.add(target.immutable());
        if (this.actionBroker.isResourceHeld(ResourceLease.INVENTORY)) stop.set(true);
    }

    private Item[] drainMaterials(BlockPos target, Item[] options, ItemStack held, boolean placeInAir) {
        List<Item> allowed = null;
        for (int i = 0; i < options.length; i++) {
            Item item = options[i];
            // The caller has already checked the held stack and found no usable face.
            if (held.is(item) || this.drainFace(target, item.getDefaultInstance(), placeInAir) == null) {
                if (allowed == null) allowed = new ArrayList<>(java.util.Arrays.asList(options).subList(0, i));
            } else if (allowed != null) {
                allowed.add(item);
            }
        }
        return allowed == null ? options : allowed.toArray(Item[]::new);
    }

    private Direction drainFace(BlockPos target, ItemStack stack, boolean placeInAir) {
        if (!(stack.getItem() instanceof BlockItem item)) return null;
        if (item.getBlock() instanceof FallingBlock && Configs.Placement.FALLING_CHECK.getBooleanValue()
                && FallingBlock.isFree(this.level.getBlockState(target.below()))) return null;
        if (placeInAir) {
            // Sand and ordinary dry blocks can replace a liquid directly, independent of facing.
            if (this.level.getBlockState(target).getBlock() instanceof LiquidBlock
                    && item.getClass() == BlockItem.class && (stack.is(Items.SAND) || stack.is(Items.RED_SAND)
                    || item.getBlock().getClass() == Block.class && item.getBlock().defaultBlockState().getFluidState().isEmpty())) {
                return Direction.DOWN;
            }
            return this.drainsAt(target, target, Direction.DOWN, stack, item) ? Direction.DOWN : null;
        }
        Direction side = FluidPlanner.placementSide(candidate -> {
            BlockPos support = target.relative(candidate);
            return this.canClickSupport(support) && this.drainsAt(target, support, candidate.getOpposite(), stack, item);
        });
        return side == null ? null : side.getOpposite();
    }

    private boolean drainsAt(BlockPos target, BlockPos clicked, Direction face, ItemStack stack, BlockItem item) {
        boolean shift = Implementation.isInteractive(this.level.getBlockState(clicked).getBlock());
        return PrinterUtils.placesDryInTargetCell(this.level, this.player, target, clicked, face, stack, item, null, shift);
    }

    private boolean canClickSupport(BlockPos support) {
        return PrinterUtils.canBeClicked(this.level, support) && !BlockUtils.isReplaceable(this.level.getBlockState(support));
    }

    private Direction findPlacementSide(BlockPos target) {
        return FluidPlanner.placementSide(side -> this.canClickSupport(target.relative(side)));
    }

    private boolean isTargetFluid(BlockPos blockPos) {
        if (this.level == null) return false;
        BlockState state = this.level.getBlockState(blockPos);
        // A click on a solid waterlogged block could place the fill material in the adjacent cell.
        return BlockUtils.isReplaceable(state) && FluidPlanner.isTarget(state.getFluidState(), this.fluids,
                Configs.Fluid.FILL_FLOWING_FLUID.getBooleanValue());
    }

    private boolean isReadyFluidTarget(BlockPos blockPos) {
        if (!this.isTargetFluid(blockPos)) return false;
        boolean placeInAir = this.placementSettings.placeInAir();
        return FluidPlanner.isReady(true, true, placeInAir,
                placeInAir || this.findPlacementSide(blockPos) != null);
    }

    private int getScanConfigHash() {
        int result = this.fillBlocks.hashCode();
        result = 31 * result + this.fluidBlocks.hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Fluid.FILL_FLOWING_FLUID.getBooleanValue());
        result = 31 * result + Boolean.hashCode(Configs.Placement.FALLING_CHECK.getBooleanValue());
        result = 31 * result + Boolean.hashCode(this.placementSettings.placeInAir());
        return result;
    }
}
