package me.aleksilassila.litematica.printer.utils;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.restrictions.UsageRestriction;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.mixin_extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.TweakerooUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;

@SuppressWarnings({"DataFlowIssue", "BooleanMethodIsAlwaysInverted"})
@Environment(EnvType.CLIENT)
public final class InteractionUtils implements RuntimeComponent {
    public static final Minecraft client = Minecraft.getInstance();
    private static final UsageRestrictionCache BREAK_RESTRICTION_CACHE = new UsageRestrictionCache();

    private final BreakQueueState breakState = new BreakQueueState();
    private final Map<BlockPos, GuardedBreak> guardedBreaks = new HashMap<>();
    private final Consumer<BlockPos> onBreakQueued;

    public InteractionUtils() {
        this(pos -> {});
    }

    public InteractionUtils(Consumer<BlockPos> onBreakQueued) {
        this.onBreakQueued = onBreakQueued;
    }

    public static InteractionUtils getRuntime() {
        return RuntimeAccess.get().interactionUtils();
    }

    public static boolean canBreakBlock(BlockPos pos) {
        ClientLevel world = client.level;
        LocalPlayer player = client.player;
        if (world == null || player == null || client.gameMode == null) return false;
        BlockState currentState = world.getBlockState(pos);
        if (Configs.Break.BREAK_CHECK_HARDNESS.getBooleanValue()
                && currentState.getDestroySpeed(world, pos) < 0.0F) {
            return false;
        }
        return !currentState.isAir() &&
                !currentState.is(Blocks.AIR) &&
                !currentState.is(Blocks.CAVE_AIR) &&
                !currentState.is(Blocks.VOID_AIR) &&
                !(currentState.getBlock() instanceof LiquidBlock) &&
                !player.blockActionRestricted(client.level, pos, client.gameMode.getPlayerMode());
    }

    public static boolean breakRestriction(BlockState blockState) {
        if (Configs.Break.BREAK_LIMITER.getOptionListValue().equals(ExcavateListMode.TWEAKEROO)) {
            if (!ModLoadUtils.isTweakerooLoaded()) return true;
            UsageRestriction.ListType listType = TweakerooUtils.getBreakRestrictionListType();
            return BREAK_RESTRICTION_CACHE.allows("break_tweakeroo", listType,
                    TweakerooUtils.getBreakRestrictionBlacklist(),
                    TweakerooUtils.getBreakRestrictionWhitelist(),
                    blockState);
        } else {
            IConfigOptionListEntry optionListValue = Configs.Break.BREAK_LIMIT.getOptionListValue();
            UsageRestriction.ListType listType = optionListValue instanceof UsageRestriction.ListType type
                    ? type
                    : UsageRestriction.ListType.NONE;
            return BREAK_RESTRICTION_CACHE.allows("break_custom", listType,
                    Configs.Break.BREAK_BLACKLIST.getStrings(),
                    Configs.Break.BREAK_WHITELIST.getStrings(),
                    blockState);
        }
    }

    public void add(BlockPos pos) {
        if (this.breakState.add(pos)) this.onBreakQueued.accept(pos);
    }

    /** Optional request validation and execution observation; ordinary queued breaks are unchanged. */
    public boolean add(BlockPos pos, BooleanSupplier stillNeeded, Runnable onStarted) {
        if (!this.breakState.add(pos)) return false;
        this.guardedBreaks.put(pos.immutable(), new GuardedBreak(stillNeeded, onStarted));
        this.onBreakQueued.accept(pos);
        return true;
    }

    public boolean isBreakPending(BlockPos pos) {
        return this.breakState.isPending(pos) || this.isPendingDelayedDestroy(pos);
    }

    public void add(SchematicBlockContext ctx) {
        if (ctx == null) return;
        // The queue may wait for a hand lease or a tool switch. Never transfer an
        // earlier break decision to a replacement at the same coordinates.
        BlockPos pos = ctx.blockPos.immutable();
        this.add(pos, () -> stillNeedsPrintBreak(ctx, pos), () -> { });
    }

    private static boolean stillNeedsPrintBreak(SchematicBlockContext ctx, BlockPos pos) {
        BlockState goal = ctx.requiredState;
        var enabled = goal.isAir() ? Configs.Print.BREAK_EXTRA_BLOCK
                : goal.is(ctx.currentState.getBlock()) ? Configs.Print.BREAK_WRONG_STATE_BLOCK
                : Configs.Print.BREAK_WRONG_BLOCK;
        if (!enabled.getBooleanValue() || ctx.client.level != ctx.level
                || SchematicWorldHandler.getSchematicWorld() != ctx.schematic
                || !ctx.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                || !ctx.repairAllowed.test(pos)
                || !ctx.schematic.getBlockState(pos).equals(goal)
                || !ctx.level.getBlockState(pos).equals(ctx.currentState)) return false;
        if (Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue()
                && goal.hasProperty(BlockStateProperties.WATERLOGGED)
                && goal.getValue(BlockStateProperties.WATERLOGGED)) return false;
        return !Configs.Print.PRINT_SKIP.getBooleanValue() || !PrintPlanner.skipRequiredState(
                goal, true, Configs.Print.PRINT_SKIP_LIST.getStrings().toArray(String[]::new));
    }

    public void preprocess() {
        this.breakState.tickMarkers();
        if (!ConfigUtils.isEnable()) this.cancelPlannedWork();
    }

    public void cancelPlannedWork() {
        this.breakState.cancelPlannedWork();
        this.guardedBreaks.clear();
    }

    public void resetRuntime() {
        this.breakState.reset();
        this.guardedBreaks.clear();
    }

    @Override public void onEpochChanged(RuntimeEvent.EpochChanged event) { this.resetRuntime(); }

    static boolean canAdvanceBreakQueue(java.util.function.Predicate<ResourceLease> held,
                                        boolean switching, boolean carrying) {
        return !switching && !carrying && !held.test(ResourceLease.MAIN_HAND)
                && !held.test(ResourceLease.INVENTORY) && !held.test(ResourceLease.CONTAINER);
    }

    public void onTick() {
        LocalPlayer player = client.player;
        ClientLevel level = client.level;
        if (player == null || level == null) {
            return;
        }
        if (this.breakState.isLocked()) {
            return;
        }
        if (!canAdvanceBreakQueue(RuntimeAccess.get().actionBroker()::isResourceHeld,
                RuntimeAccess.get().inventorySwitchGuard().isWaiting(),
                !player.containerMenu.getCarried().isEmpty())) {
            return;
        }
        if (this.breakState.activePos() == null && !this.breakState.hasQueued()) {
            return;
        }
        if (this.breakState.activePos() == null) {
            while (this.breakState.hasQueued()) {
                BlockPos pos = this.breakState.pollQueued();
                if (pos == null) {
                    continue;
                }
                GuardedBreak guarded = this.guardedBreaks.get(pos);
                if ((guarded != null && !guarded.stillNeeded.getAsBoolean())
                        || !ConfigUtils.canInteracted(pos) || !canBreakBlock(pos) || !breakRestriction(level.getBlockState(pos))) {
                    this.guardedBreaks.remove(pos);
                    continue;
                }
                BlockBreakResult result = continueDestroyBlock(pos, Direction.DOWN);
                this.observeBreakResult(pos, result);
                if (result == BlockBreakResult.BLOCKED) {
                    break;
                }
                if (result == BlockBreakResult.IN_PROGRESS) {
                    this.breakState.activePos(pos);
                    break;
                }
                if (result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT) {
                    this.markRecentlyBroken(pos);
                    if (result == BlockBreakResult.COMPLETED_WAIT) {
                        this.markPendingBroken(pos, ConfigUtils.getBreakCooldown());
                    }
                }
            }
        } else {
            BlockPos activePos = this.breakState.activePos();
            GuardedBreak guarded = this.guardedBreaks.get(activePos);
            if (guarded != null && !guarded.stillNeeded.getAsBoolean()) {
                this.guardedBreaks.remove(activePos);
                if (client.gameMode instanceof MiningInteractionPort port
                        && port.isDestroying() && activePos.equals(port.destroyPos())) {
                    client.gameMode.stopDestroyBlock();
                }
                this.breakState.clearActive();
                return;
            }
            // 检查当前目标是否仍可破坏（如冰挖掘后生成水/流体，流体不可破坏），以及是否仍在交互范围与限制内
            if (!canBreakBlock(activePos) || !ConfigUtils.canInteracted(activePos)
                    || !breakRestriction(level.getBlockState(activePos))) {
                this.guardedBreaks.remove(activePos);
                if (client.gameMode instanceof MiningInteractionPort port
                        && port.isDestroying() && activePos.equals(port.destroyPos())) {
                    client.gameMode.stopDestroyBlock();
                }
                this.breakState.clearActive();
                onTick();
                return;
            }
            BlockBreakResult result = continueDestroyBlock(activePos, Direction.DOWN);
            this.observeBreakResult(activePos, result);
            if (result != BlockBreakResult.IN_PROGRESS) {
                if (result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT) {
                    this.markRecentlyBroken(activePos);
                    if (result == BlockBreakResult.COMPLETED_WAIT) {
                        this.markPendingBroken(activePos, ConfigUtils.getBreakCooldown());
                    }
                }
                this.breakState.clearActive();
                onTick();
            }
        }
    }

    private void observeBreakResult(BlockPos pos, BlockBreakResult result) {
        GuardedBreak guarded = this.guardedBreaks.get(pos);
        if (guarded == null) return;
        // IN_PROGRESS also covers waiting for a tool switch, before START_DESTROY was sent.
        boolean miningStarted = result == BlockBreakResult.IN_PROGRESS
                && client.gameMode instanceof MiningInteractionPort port
                && port.isDestroying() && pos.equals(port.destroyPos());
        if (!guarded.started && (miningStarted
                || result == BlockBreakResult.COMPLETED || result == BlockBreakResult.COMPLETED_WAIT)) {
            guarded.started = true;
            guarded.onStarted.run();
        }
        if (result != BlockBreakResult.IN_PROGRESS) this.guardedBreaks.remove(pos);
    }

    private static final class GuardedBreak {
        private final BooleanSupplier stillNeeded;
        private final Runnable onStarted;
        private boolean started;

        private GuardedBreak(BooleanSupplier stillNeeded, Runnable onStarted) {
            this.stillNeeded = stillNeeded;
            this.onStarted = onStarted;
        }
    }

    public boolean hasActiveDestroyTarget() {
        return this.breakState.activePos() != null;
    }

    public boolean isActiveDestroyTarget(BlockPos pos) {
        return pos != null && pos.equals(this.breakState.activePos());
    }

    public void suppressQueuedBreaks(int ticks) {
        this.breakState.suppress(ticks);
    }

    public void markRecentlyBroken(BlockPos pos) {
        this.breakState.markRecentlyBroken(pos);
        if (pos != null) this.onBreakQueued.accept(pos);
    }

    public void markPendingBroken(BlockPos pos, int timeoutTicks) {
        this.breakState.markPendingBroken(pos, timeoutTicks);
    }

    public void confirmServerBlockUpdate(BlockPos pos) {
        this.confirmServerBlockUpdate(pos, false);
    }

    public void confirmServerBlockUpdate(BlockPos pos, boolean confirmedAir) {
        this.breakState.confirmServerBlockUpdate(pos);
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        if (gameMode != null) {
            gameMode.litematica_printer$confirmServerBlockUpdate(pos, confirmedAir);
        }
    }

    public void clearPendingBroken(BlockPos pos) {
        this.breakState.clearPendingBroken(pos);
    }

    public boolean isRecentlyBroken(BlockPos pos) {
        return this.breakState.isRecentlyBroken(pos);
    }

    public BlockBreakResult continueDestroyBlock(final BlockPos blockPos, Direction direction, boolean localPrediction, boolean trackBreakPos) {
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        if (gameMode == null || blockPos == null || direction == null) {
            return BlockBreakResult.FAILED;
        }
        BlockBreakResult result = gameMode.litematica_printer$continueDestroyBlock(
                localPrediction, blockPos, direction, this.breakState.forceDelayedDestroy());
        if (trackBreakPos && result == BlockBreakResult.IN_PROGRESS) {
            this.breakState.activePos(blockPos);
        }
        if (result != BlockBreakResult.IN_PROGRESS) {
            this.breakState.forceDelayedDestroy(false);
        }
        return result;
    }

    public BlockBreakResult continueDestroyBlock(final BlockPos blockPos, Direction direction, boolean localPrediction) {
        return this.continueDestroyBlock(blockPos, direction, localPrediction, true);
    }

    public BlockBreakResult continueDestroyBlock(BlockPos blockPos, Direction direction) {
        return this.continueDestroyBlock(blockPos, direction, true);
    }

    public BlockBreakResult continueDestroyBlock(BlockPos blockPos) {
        return this.continueDestroyBlock(blockPos, Direction.DOWN);
    }

    public BlockBreakResult continueDestroyBlockForMine(BlockPos blockPos, Direction direction) {
        return this.continueDestroyBlockForMine(blockPos, direction, true);
    }

    public BlockBreakResult continueDestroyBlockForMine(BlockPos blockPos, Direction direction, boolean allowToolSwitch) {
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        if (gameMode == null) {
            return BlockBreakResult.FAILED;
        }
        return gameMode.litematica_printer$continueDestroyBlockForMine(blockPos, direction, allowToolSwitch);
    }

    public BlockBreakResult continueDestroyBlockForMine(BlockPos blockPos) {
        return this.continueDestroyBlockForMine(blockPos, Direction.DOWN);
    }

    public boolean isPendingDelayedDestroy(BlockPos blockPos) {
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        return gameMode != null && gameMode.litematica_printer$isPendingDelayedDestroy(blockPos);
    }

    public BlockBreakResult continueDestroyBlockWithoutTracking(BlockPos blockPos, Direction direction) {
        return this.continueDestroyBlock(blockPos, direction, true, false);
    }

    public BlockBreakResult continueDestroyBlockWithoutTracking(BlockPos blockPos) {
        return this.continueDestroyBlockWithoutTracking(blockPos, Direction.DOWN);
    }

    public BlockBreakResult continueDestroyBlockWithoutToolSwitch(BlockPos blockPos, Direction direction, boolean trackBreakPos) {
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        if (gameMode == null) {
            return BlockBreakResult.FAILED;
        }
        BlockBreakResult result = gameMode.litematica_printer$continueDestroyBlock(
                true,
                blockPos,
                direction,
                this.breakState.forceDelayedDestroy(),
                false
        );
        if (trackBreakPos && result == BlockBreakResult.IN_PROGRESS) {
            this.breakState.activePos(blockPos);
        }
        if (result != BlockBreakResult.IN_PROGRESS) {
            this.breakState.forceDelayedDestroy(false);
        }
        return result;
    }

    public BlockBreakResult continueDestroyBlockWithoutToolSwitch(BlockPos blockPos, Direction direction) {
        return this.continueDestroyBlockWithoutToolSwitch(blockPos, direction, true);
    }

    public InteractionResult useItemOn(boolean localPrediction, InteractionHand hand, BlockHitResult blockHit) {
        MultiPlayerGameModeExtension gameMode = (@Nullable MultiPlayerGameModeExtension) client.gameMode;
        if (gameMode == null || hand == null || blockHit == null) {
            return InteractionResult.FAIL;
        }
        return gameMode.litematica_printer$useItemOn(localPrediction, hand, blockHit);
    }

    public InteractionResult useItemOn(InteractionHand hand, BlockHitResult blockHit) {
        return this.useItemOn(true, hand, blockHit);
    }
}
