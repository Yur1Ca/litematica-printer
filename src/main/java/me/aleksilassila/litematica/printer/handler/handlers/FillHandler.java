package me.aleksilassila.litematica.printer.handler.handlers;

import lombok.Getter;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.config.ConfiguredPlacementSettings;
import me.aleksilassila.litematica.printer.feature.SharedPlacementSettings;
import me.aleksilassila.litematica.printer.feature.fill.FillPlanner;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.FillBlockModeType;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.TickContext;
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.StableCandidateMerge;
import me.aleksilassila.litematica.printer.handler.scan.BoundedTargetSet;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.RegistryFilterResolver;
import me.aleksilassila.litematica.printer.utils.minecraft.MessageUtils;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

public class FillHandler extends FeatureModuleBase {
    private final SharedPlacementSettings placementSettings;
    public final static String NAME = "fill";
    private List<String> fillCacheBlocklist = new ArrayList<>();
    private boolean blocklistMaterialsActive;
    private List<String> replaceableListCache = List.of();
    private String[] replaceableFilters = new String[0];
    @Getter
    private Item[] fillModeItemList = new Item[0];
    private PrinterBox fillScanBox;
    private List<PrinterBox> fillScanBoxes = List.of();
    private int fillScanConfigHash;
    private Item rejectedPlacementItem;
    private int observedFillScanConfigHash = Integer.MIN_VALUE;
    private boolean sentPlacementThisTick;
    private final Set<BlockPos> retryTargets = new BoundedTargetSet(BoundedTargetSet.DEFAULT_CAPACITY, null,
            pos -> this.scanEngine.reoffer(this.getId(), pos));
    private final Set<BlockPos> inFlightTargets = new LinkedHashSet<>();
    private final Map<BlockPos, Long> inFlightSince = new HashMap<>();

    public FillHandler(PrinterRuntime runtime) {
        this(runtime, new ConfiguredPlacementSettings());
    }

    @Override
    public void tick(TickContext context) {
        this.sentPlacementThisTick = false;
        super.tick(context);
    }

    public boolean sentPlacementThisTick() { return this.sentPlacementThisTick; }

    public FillHandler(PrinterRuntime runtime, SharedPlacementSettings placementSettings) {
        super(runtime, NAME, PrintModeType.FILL, Configs.Core.FILL, Configs.Fill.FILL_SELECTION_TYPE, true);
        this.placementSettings = placementSettings;
        runtime.events().subscribe(event -> {
            if (event instanceof RuntimeEvent.BlockUpdated update) {
                BlockPos pos = new BlockPos(update.x(), update.y(), update.z());
                InFlightTargetSupport.onBlockUpdated(pos, this.inFlightTargets, this.inFlightSince,
                        this.retryTargets, this::isFillTarget);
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
        this.updateReplaceableFilterCache();
        FillBlockModeType fillMode = (FillBlockModeType) Configs.Fill.FILL_BLOCK_MODE.getOptionListValue();
        switch (fillMode) {
            case BLOCKLIST:
                // 手持模式会覆盖当前材料；返回列表模式或修改列表时重新解析。
                List<String> strings = Configs.Fill.FILL_BLOCK_LIST.getStrings();
                if (!this.blocklistMaterialsActive || !strings.equals(fillCacheBlocklist)) {
                    this.blocklistMaterialsActive = true;
                    fillCacheBlocklist = new ArrayList<>(strings);
                    fillModeItemList = new Item[0];
                    if (strings.isEmpty()) {
                        this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.FILL_LIST_EMPTY);
                        return;
                    }
                    fillModeItemList = RegistryFilterResolver.resolveItems(fillCacheBlocklist).stream()
                            .filter(BlockItem.class::isInstance).toArray(Item[]::new);
                }
                break;
            case HANDHELD:  // 手持物品
                this.blocklistMaterialsActive = false;
                ItemStack heldStack = player.getMainHandItem(); // 获取主手物品
                if (!heldStack.isEmpty() && heldStack.getCount() > 0 && heldStack.getItem() instanceof BlockItem) {
                    fillModeItemList = new Item[]{heldStack.getItem()};
                    this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.RUNNING);
                } else {
                    fillModeItemList = new Item[0];
                    this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.MAIN_HAND_NO_BLOCK);
                }
                break;
        }
        if (fillModeItemList.length == 0 && fillMode == FillBlockModeType.BLOCKLIST && !fillCacheBlocklist.isEmpty()) {
            this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.LIST_NO_MATCH);
        }
        int scanConfigHash = this.getFillScanConfigHash();
        boolean rejectedMaterialChanged = this.rejectedPlacementItem != null
                && this.rejectedPlacementItem != this.player.getMainHandItem().getItem();
        if (rejectedMaterialChanged || (this.observedFillScanConfigHash != Integer.MIN_VALUE
                && this.observedFillScanConfigHash != scanConfigHash)) {
            this.rejectedPlacementItem = null;
            this.clearFillTargets();
            this.scanEngine.resetOwner(NAME);
            this.requestFullScan();
        }
        this.observedFillScanConfigHash = scanConfigHash;
    }

    @Override
    protected void onRuntimeReset() {
        this.fillCacheBlocklist = new ArrayList<>();
        this.blocklistMaterialsActive = false;
        this.fillModeItemList = new Item[0];
        this.clearFillTargets();
        this.retryTargets.clear();
        this.inFlightTargets.clear();
        this.inFlightSince.clear();
        this.fillScanConfigHash = 0;
        this.observedFillScanConfigHash = Integer.MIN_VALUE;
        this.rejectedPlacementItem = null;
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
        InFlightTargetSupport.refresh(this.level, this.inFlightTargets, this.inFlightSince,
                this.retryTargets, this::isFillTarget);
    }

    private void updateReplaceableFilterCache() {
        List<String> replaceableList = this.placementSettings.replaceableList();
        if (replaceableList.equals(this.replaceableListCache)) {
            return;
        }
        this.replaceableListCache = new ArrayList<>(replaceableList);
        this.replaceableFilters = this.replaceableListCache.toArray(new String[0]);
    }

    @Override
    protected boolean canIterate() {
        return fillModeItemList.length > 0;
    }

    @Override
    protected boolean iterationPositionsPrefilterReachAndSelection() {
        return true;
    }

    @Override
    protected boolean iterationPositionsPrefilterCooldown() {
        return false;
    }

    @Override
    protected boolean iterationPositionsAreExactCandidates() {
        return Configs.Fill.FILL_BLOCK_MODE.getOptionListValue() != FillBlockModeType.HANDHELD;
    }

    @Override
    protected Iterable<BlockPos> getIterationPositions(PrinterBox playerInteractionBox) {
        List<PrinterBox> scanSourceBoxes = this.getScanSourceBoxes(playerInteractionBox);
        PrinterBox fullInteractionBox = this.playerInteractionBox == null ? null : this.playerInteractionBox.get();
        List<PrinterBox> fullScanSourceBoxes = this.getScanSourceBoxes(fullInteractionBox);
        PrinterBox fullScanSourceBox = this.getScanSourceBox(fullInteractionBox);
        Predicate<BlockPos> selectionPredicate = this.createSelectionRangePredicate();
        Predicate<BlockPos> reachPredicate = this.createScanReachPredicate();
        List<BlockPos> retainedTargets = StableCandidateMerge.collectRetries(this.retryTargets,
                pos -> !this.inFlightTargets.contains(pos) && reachPredicate.test(pos) && selectionPredicate.test(pos),
                this::isFillTarget);
        if (scanSourceBoxes.isEmpty() || fullScanSourceBoxes.isEmpty() || fullScanSourceBox == null) {
            this.clearFillTargets();
            return StableCandidateMerge.merge(retainedTargets, List.of(), this.scanEngine.targetComparator(NAME));
        }

        int configHash = this.getFillScanConfigHash();
        if (this.fillScanBox == null || this.fillScanConfigHash != configHash) {
            this.resetFillScan(fullScanSourceBox, fullScanSourceBoxes, configHash);
        } else if (!this.fillScanBox.equals(fullScanSourceBox)
                || !this.fillScanBoxes.equals(fullScanSourceBoxes)) {
            this.fillScanBox = this.copyScanBox(fullScanSourceBox);
            this.fillScanBoxes = List.copyOf(fullScanSourceBoxes);
        }

        // The merge retains the source pause contract and needs only one fresh lookahead.
        Iterable<BlockPos> source = this.createSourceIterator(scanSourceBoxes, reachPredicate, selectionPredicate);
        return StableCandidateMerge.merge(retainedTargets, source, this.scanEngine.targetComparator(NAME),
                pos -> this.retryTargets.add(pos.immutable()));
    }

    @Override protected BlockPos peekQueuedIterationTarget() {
        return this.peekRetainedIterationTarget(this.retryTargets, pos -> !this.inFlightTargets.contains(pos));
    }

    private Iterable<BlockPos> createSourceIterator(
            List<PrinterBox> scanSourceBoxes,
            Predicate<BlockPos> reachPredicate,
            Predicate<BlockPos> selectionPredicate
    ) {
        ScanIntent scanIntent = this.placementSettings.placeInAir()
                ? ScanIntent.CUSTOM
                : ScanIntent.FILL;
        return this.scanEngine.iterable(
                NAME,
                scanSourceBoxes,
                this.level,
                null,
                this.player,
                this.getScanGuardLimit(),
                scanIntent,
                pos -> !this.retryTargets.contains(pos)
                        && !this.inFlightTargets.contains(pos)
                        && this.isFillTarget(pos),
                pos -> this.isFillCandidatePreFilter(pos, reachPredicate, selectionPredicate)
        );
    }

    private boolean isFillCandidatePreFilter(
            BlockPos blockPos,
            Predicate<BlockPos> reachPredicate,
            Predicate<BlockPos> selectionPredicate
    ) {
        return reachPredicate.test(blockPos)
                && selectionPredicate.test(blockPos);
    }

    private void resetFillScan(
            PrinterBox playerInteractionBox,
            List<PrinterBox> sourceBoxes,
            int configHash
    ) {
        this.fillScanBox = this.copyScanBox(playerInteractionBox);
        this.fillScanBoxes = List.copyOf(sourceBoxes);
        this.fillScanConfigHash = configHash;
    }

    private void clearFillTargets() {
        this.fillScanBox = null;
        this.fillScanBoxes = List.of();
    }

    private PrinterBox copyScanBox(PrinterBox box) {
        return new PrinterBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private int getFillScanConfigHash() {
        int result = Arrays.hashCode(this.fillModeItemList);
        result = 31 * result + Arrays.hashCode(this.replaceableFilters);
        result = 31 * result + Configs.Fill.FILL_BLOCK_MODE.getOptionListValue().hashCode();
        result = 31 * result + Configs.Fill.FILL_SELECTION_TYPE.getOptionListValue().hashCode();
        result = 31 * result + Boolean.hashCode(this.placementSettings.placeInAir());
        result = 31 * result + Configs.Fill.FILL_BLOCK_FACING.getOptionListValue().hashCode();
        result = 31 * result + Boolean.hashCode(Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue());
        return result;
    }

    @Override
    public boolean canIterationBlockPos(BlockPos blockPos) {
        if (Configs.Fill.FILL_BLOCK_MODE.getOptionListValue() == FillBlockModeType.HANDHELD) {
            ItemStack heldStack = player.getMainHandItem(); // 获取主手物品
            return !heldStack.isEmpty() && heldStack.getCount() > 0
                    && heldStack.getItem() instanceof BlockItem && this.isFillTarget(blockPos);
        }
        return this.isFillTarget(blockPos);
    }

    @Override
    protected void executeIteration(BlockPos blockPos, AtomicReference<Boolean> skipIteration) {
        if (this.inFlightTargets.contains(blockPos)) {
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        boolean handheld = Configs.Fill.FILL_BLOCK_MODE.getOptionListValue() == FillBlockModeType.HANDHELD;
        ItemStack heldStack = player.getMainHandItem();
        if (handheld && (heldStack.isEmpty() || heldStack.getCount() <= 0 || !(heldStack.getItem() instanceof BlockItem))) {
            this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.MAIN_HAND_NO_BLOCK);
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        BlockState currentState = level.getBlockState(blockPos);
        if (!this.isFillTarget(currentState)) {
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        var materials = FillMaterials.select(player, level, blockPos, handheld, this.fillModeItemList);
        if (!materials.ready()) {
            boolean retrievalPending =
                    this.actionBroker.isResourceHeld(ResourceLease.INVENTORY);
            if (retrievalPending) {
                this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.WAITING_RETRIEVAL);
                this.missingMaterials.resolve(materials.items(), null);
            } else {
                this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.MISSING_FILL_MATERIAL);
                this.missingMaterials.recordMissing(
                        materials.items(),
                        null,
                        null,
                        level.getGameTime()
                );
            }
            setIterationConsumedEffectiveExecution(false);
            this.retryTargets.add(blockPos.immutable());
            if (retrievalPending) {
                skipIteration.set(true);
            }
            return;
        }
        if (!handheld) {
            this.missingMaterials.resolve(this.fillModeItemList, null);
        }
        // Evaluate the material selected for this placement, after any inventory wait has ended.
        FallingBlock block = FillMaterials.unsupportedFallingMaterial(player, level, blockPos);
        if (block != null) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.FALLING_NO_SUPPORT);
            MessageUtils.setOverlayMessage(I18n.FALLING_BLOCK_NO_SUPPORT.getName(block.getName().getString()));
            this.retryTargets.add(blockPos.immutable());
            setIterationConsumedEffectiveExecution(false);
            return;
        }
        var placement = FillPlacement.resolve(this.level, this.player, this.placementSettings,
                blockPos, currentState, this.getPlayerPlacementDirection());
        if (placement == null || placement.rejectedItem() != null) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.NO_VALID_FACE);
            this.setIterationConsumedEffectiveExecution(false);
            if (placement == null) {
                this.retryTargets.add(blockPos.immutable());
            } else {
                this.rejectedPlacementItem = placement.rejectedItem();
                this.retryTargets.remove(blockPos);
            }
            return;
        }
        Item[] expectedItems = handheld
                ? new Item[]{placement.item()}
                : materials.items();
        if (!this.actionBroker.queueClick(
                placement.target(),
                placement.face(),
                Vec3.ZERO,
                placement.shift(),
                1,
                expectedItems,
                    ActionPort.ActionSource.FILL
        )) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.ACTION_QUEUE_BUSY);
            setIterationConsumedEffectiveExecution(false);
            this.retryTargets.add(blockPos.immutable());
            skipIteration.set(true);
            return;
        }
        this.actionBroker.setLook(placement.look());
        this.actionBroker.setWaitForHorizontalLook(false);
        ActionPort.SendResult sendResult = this.actionBroker.sendQueue(player);
        if (sendResult.isWaiting()) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.WAITING_LOOK);
            this.retryTargets.add(blockPos.immutable());
            skipIteration.set(true);
            return;
        }
        if (!sendResult.isSent()) {
            this.hudStats.recordDeferred(HudStatsManager.Mode.FILL, HudStatus.PLACEMENT_NOT_SENT);
            setIterationConsumedEffectiveExecution(false);
            this.retryTargets.add(blockPos.immutable());
            return;
        }
        BlockPos retainedPos = blockPos.immutable();
        this.sentPlacementThisTick = true;
        this.retryTargets.remove(blockPos);
        this.inFlightTargets.add(retainedPos);
        this.inFlightSince.put(retainedPos, this.level.getGameTime());
        this.hudStats.trackExpectedBlockChange(HudStatsManager.Mode.FILL, blockPos, currentState);
        this.hudStats.recordRateUnit(HudStatsManager.Mode.FILL, 1);
        this.hudStats.recordStatus(HudStatsManager.Mode.FILL, HudStatus.RUNNING);
        this.setBlockPosCooldown(blockPos, ConfigUtils.getPlaceCooldown());
    }

    private boolean isFillTarget(BlockPos blockPos) {
        return this.level != null && this.isFillTarget(this.level.getBlockState(blockPos));
    }

    private boolean isFillTarget(BlockState currentState) {
        return FillPlanner.isTarget(currentState, this.replaceableFilters);
    }
}
