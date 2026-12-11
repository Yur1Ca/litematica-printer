package me.aleksilassila.litematica.printer.interaction;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Stateful mining protocol. The Mixin only exposes Minecraft fields through {@link MiningInteractionPort}. */
public final class MiningInteractionController {
    private static final int MIN_PENDING_DESTROY_TICKS = 8;
    private static final int MAX_PENDING_DESTROY_TICKS = 200;
    private static final int SAFETY_MARGIN = 5;

    final MiningInteractionPort port;
    final MiningFeedback feedback;
    final ToolSwitchService toolSwitchService;
    private final HeldToolMiningProgress heldToolProgress = new HeldToolMiningProgress();
    final Map<BlockPos, DelayedDestroyEntry> pendingDelayedDestroys = new LinkedHashMap<>();
    BlockPos activeDestroyPos;
    long activeDestroyStartTick = Long.MIN_VALUE;
    int activeReservedSlot = -1;
    ItemStack activeReservedTool = ItemStack.EMPTY;
    private int projectedDurabilityCost;
    boolean suppressFastBreak;
    private long selectedHotbarTick = Long.MIN_VALUE;

    public MiningInteractionController(MiningInteractionPort port, ToolSwitchService toolSwitchService) {
        this.port = port;
        this.toolSwitchService = toolSwitchService;
        this.feedback = new MiningFeedback(port.client());
    }

    public void reset() {
        this.heldToolProgress.reset();
        LocalPlayer player = this.port.client().player;
        if (this.port.isDestroying()) this.clearDestroyProgress(player, this.port.destroyPos());
        for (DelayedDestroyEntry entry : this.pendingDelayedDestroys.values()) {
            if (entry.pos != null) this.clearDestroyProgress(player, entry.pos);
        }
        this.port.isDestroying(false);
        this.port.destroyProgress(0.0F);
        this.port.destroyPos(BlockPos.ZERO);
        this.port.destroyingItem(ItemStack.EMPTY);
        this.pendingDelayedDestroys.clear();
        this.activeDestroyPos = null;
        this.activeDestroyStartTick = Long.MIN_VALUE;
        this.activeReservedSlot = -1;
        this.activeReservedTool = ItemStack.EMPTY;
        this.projectedDurabilityCost = 0;
        this.suppressFastBreak = false;
        this.selectedHotbarTick = Long.MIN_VALUE;
        this.feedback.reset();
    }

    public boolean isPendingDelayedDestroy(BlockPos pos) {
        return this.feedback.hasPending(pos);
    }

    public void confirmServerBlockUpdate(BlockPos pos) {
        this.confirmServerBlockUpdate(pos, false);
    }

    public void confirmServerBlockUpdate(BlockPos pos, boolean confirmedAir) {
        if (pos == null) return;
        boolean finishedHold = confirmedAir && pos.equals(this.activeDestroyPos)
                && this.port.isDestroying() && pos.equals(this.port.destroyPos());
        if (!finishedHold && !this.feedback.hasPending(pos)) return;
        ClientLevel level = this.port.client().level;
        if (level != null && level.getBlockState(pos).isAir()) {
            // A server-side instant break can finish our slow hold before the next local tick.
            if (finishedHold) {
                this.resetDestroyState(this.port.client().player, pos);
                this.feedback.resetHitSound();
            }
            this.feedback.removePending(pos);
            DelayedDestroyEntry removed = this.pendingDelayedDestroys.remove(pos);
            if (removed != null) {
                this.clearDestroyProgress(this.port.client().player, pos);
            }
        }
    }

    public void tick() {
        LocalPlayer player = this.port.client().player;
        ClientLevel level = this.port.client().level;
        if (player == null || level == null) return;
        this.feedback.cleanupPending(level, this.clientTick());
        this.projectedDurabilityCost = 0;
        this.suppressFastBreak = false;
        Iterator<Map.Entry<BlockPos, DelayedDestroyEntry>> iterator = this.pendingDelayedDestroys.entrySet().iterator();
        while (iterator.hasNext()) {
            DelayedDestroyEntry entry = iterator.next().getValue();
            BlockPos pos = entry.pos;
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
                this.feedback.removePending(pos);
                iterator.remove();
                this.clearDestroyProgress(player, pos);
                continue;
            }
            if (!entry.localPrediction) {
                if (this.clientTick() >= entry.deadline) {
                    this.feedback.removePending(pos);
                    iterator.remove();
                    if (entry.mineTarget) this.port.onPendingDestroyExpired(pos);
                }
                continue;
            }
            if (!this.feedback.hasPending(pos)) {
                iterator.remove();
                this.clearDestroyProgress(player, pos);
                if (entry.mineTarget && this.clientTick() >= entry.deadline) this.port.onPendingDestroyExpired(pos);
            }
        }
    }

    public BlockBreakResult continueForMine(BlockPos pos, Direction direction, boolean allowToolSwitch) {
        LocalPlayer player = this.port.client().player;
        ClientLevel level = this.port.client().level;
        if (player == null || level == null || this.port.client().gameMode == null) return BlockBreakResult.FAILED;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
            this.feedback.removePending(pos);
            this.pendingDelayedDestroys.remove(pos);
            if (this.port.isDestroying() && this.port.matchesDestroyTarget(pos)) this.resetDestroyState(player, pos);
            this.feedback.resetHitSound();
            return BlockBreakResult.COMPLETED;
        }
        if (!level.getWorldBorder().isWithinBounds(pos)) return BlockBreakResult.FAILED;
        // A tool/config change must not let the fast path bypass an outstanding confirmation.
        if (this.pendingDelayedDestroys.containsKey(pos) || this.feedback.hasPending(pos)) {
            return BlockBreakResult.IN_PROGRESS;
        }
        if (this.port.isInventorySwitchPending()) {
            return BlockBreakResult.IN_PROGRESS;
        }
        this.heldToolProgress.observeHand(player);
        BlockBreakResult preparation = this.prepareTool(pos, state, allowToolSwitch, true);
        if (preparation == BlockBreakResult.IN_PROGRESS) this.heldToolProgress.observeHand(player);
        if ((preparation == null || preparation == BlockBreakResult.IN_PROGRESS)
                && this.heldToolProgress.waitForEquipmentTick(state, player, level, pos, this.toolSwitchService)) {
            this.logProgress(pos, "waiting_equipment");
            return BlockBreakResult.IN_PROGRESS;
        }
        if (preparation != null) return preparation;
        if (this.port.isDestroying() && pos.equals(this.activeDestroyPos) && pos.equals(this.port.destroyPos())) {
            return this.continueDestroy(true, pos, direction, false, allowToolSwitch, true);
        }
        this.port.ensureCarriedItemSent();
        float progress = this.heldToolProgress.progress(state, player, level, pos);
        progress = this.stopProgress(progress, state, player, level, pos, true);
        // The server breaks on STOP when delta * (elapsed + 1) >= 0.7 regardless of any config.
        // Gating the fast path on the configurable threshold made blocks whose delta sits just below
        // the threshold (e.g. 0.777 < 0.78) fall into the slow path and get capped at 10/s.
        // Use the server's own 0.7 rule so mining speed no longer depends on the threshold value.
        boolean fast = player.getAbilities().instabuild
                || progress >= 0.7F;
        if (fast && !player.getAbilities().instabuild && !this.nativeProtectionEnabled()
                && this.toolSwitchService.isDurabilityGuardActive()) {
            ItemStack held = player.getMainHandItem();
            if (held.isDamageableItem()) {
                int remaining = held.getMaxDamage() - held.getDamageValue();
                if (remaining - this.projectedDurabilityCost <= SAFETY_MARGIN) {
                    fast = false;
                    // Hold the downgrade through continueDestroy so its fast gate doesn't re-enable it.
                    this.suppressFastBreak = true;
                }
            }
        }
        if (fast) {
            if (!this.toolSwitchService.reserveForBreak(pos, state)) return BlockBreakResult.BLOCKED;
            boolean delayed = delayedConfirmation(false);
            boolean localRemoval = !player.getAbilities().instabuild && progress >= 1.0F && !delayed;
            if (this.port.isDestroying()) this.resetDestroyState(player, this.port.destroyPos());
            this.feedback.resetHitSound();
            this.feedback.playHitSound(player, level, state, pos, true);
            // Native destroyBlock already plays the break sound through the level event.
            if (progress >= 0.7F && !localRemoval) {
                this.feedback.playBreakSound(pos, state);
            }
            if (delayed) this.queuePendingDestroy(pos, true, true);
            else if (!player.getAbilities().instabuild && progress < 1.0F) this.queuePendingDestroy(pos, false, true);
            this.sendStart(pos, direction, true);
            if (!player.getAbilities().instabuild) {
                if (localRemoval) {
                    NetworkUtils.sendPacket(sequence -> {
                        this.port.destroyBlock(pos);
                        return this.port.actionPacket(Action.STOP_DESTROY_BLOCK, pos, direction, sequence);
                    });
                } else {
                    NetworkUtils.sendPacket(sequence -> this.port.actionPacket(Action.STOP_DESTROY_BLOCK, pos, direction, sequence));
                }
                ItemStack held = player.getMainHandItem();
                if (held.isDamageableItem()) {
                    this.projectedDurabilityCost++;
                }
            }
            this.feedback.resetHitSound();
            if (delayed) return BlockBreakResult.COMPLETED_WAIT;
            return player.getAbilities().instabuild || progress >= 1.0F
                    ? BlockBreakResult.COMPLETED
                    : BlockBreakResult.COMPLETED_WAIT;
        }
        BlockBreakResult result = this.continueDestroy(true, pos, direction, false, allowToolSwitch, true);
        if (result == BlockBreakResult.FAILED) return result;
        return this.pendingDelayedDestroys.containsKey(pos) || this.feedback.hasPending(pos)
                ? BlockBreakResult.IN_PROGRESS : result;
    }

    public BlockBreakResult continueDestroy(
            boolean localPrediction,
            BlockPos pos,
            Direction direction,
            boolean forceDelayedDestroy,
            boolean allowToolSwitch
    ) {
        return this.continueDestroy(
                localPrediction, pos, direction, forceDelayedDestroy, allowToolSwitch, false);
    }

    private BlockBreakResult continueDestroy(
            boolean localPrediction,
            BlockPos pos,
            Direction direction,
            boolean forceDelayedDestroy,
            boolean allowToolSwitch,
            boolean miningFeedback
    ) {
        return MiningDestroyStep.continueDestroy(this, localPrediction, pos, direction, forceDelayedDestroy, allowToolSwitch, miningFeedback);
    }

    static boolean delayedConfirmation(boolean forceDelayedDestroy) {
        return forceDelayedDestroy || Configs.Break.BREAK_USE_DELAYED_DESTROY.getBooleanValue();
    }

    static float completionThreshold(boolean forceDelayedDestroy) {
        return delayedConfirmation(forceDelayedDestroy) ? ConfigUtils.getBreakProgressThreshold() : 0.7F;
    }

    void queuePendingDestroy(BlockPos pos, boolean localPrediction, boolean mineTarget) {
        long startTick = this.clientTick();
        var client = this.port.client();
        float progress = this.destroyProgress(client.level.getBlockState(pos), client.player, client.level, pos, mineTarget);
        long deadline = startTick + pendingDestroyTimeout(progress);
        this.pendingDelayedDestroys.put(pos.immutable(),
                new DelayedDestroyEntry(pos.immutable(), localPrediction, deadline, mineTarget));
        this.feedback.addPending(pos, deadline);
    }

    float destroyProgress(BlockState state, LocalPlayer player, ClientLevel level, BlockPos pos, boolean mineTarget) {
        return mineTarget ? this.heldToolProgress.progress(state, player, level, pos)
                : state.getDestroyProgress(player, level, pos);
    }

    float stopProgress(float delta, BlockState state, LocalPlayer player, ClientLevel level, BlockPos pos, boolean mineTarget) {
        // A selection and START share the ordered connection. STOP still crosses an equipment tick.
        if (mineTarget && this.selectedHotbarTick == this.clientTick()) return 0.0F;
        return mineTarget ? this.heldToolProgress.stopProgress(delta, state, player, level, pos,
                this.toolSwitchService.lastAcknowledgedMiningAction()) : delta;
    }

    private static int pendingDestroyTimeout(float progress) {
        if (progress <= 0.0F) {
            return MAX_PENDING_DESTROY_TICKS;
        }
        int estimatedTicks = (int) Math.ceil(1.0F / progress);
        return Math.max(MIN_PENDING_DESTROY_TICKS, Math.min(estimatedTicks + 10, MAX_PENDING_DESTROY_TICKS));
    }

    void abortPrevious(LocalPlayer player, BlockPos next, Direction direction) {
        BlockPos previous = this.port.destroyPos();
        NetworkUtils.sendPacket(this.port.actionPacket(Action.ABORT_DESTROY_BLOCK, previous, direction, 0));
        if (PrinterDebug.MINE_PROGRESS.sample()) PrinterDebug.log("mine interrupted previous={} next={}", previous, next);
        this.resetDestroyState(player, previous);
        this.feedback.resetHitSound();
    }

    void resetDestroyState(LocalPlayer player, BlockPos pos) {
        this.activeDestroyPos = null;
        this.activeDestroyStartTick = Long.MIN_VALUE;
        this.activeReservedSlot = -1;
        this.activeReservedTool = ItemStack.EMPTY;
        this.port.isDestroying(false);
        this.port.destroyProgress(0.0F);
        this.clearDestroyProgress(player, pos);
    }

    private boolean nativeProtectionEnabled() {
        return Configs.Break.BREAK_TOOL_RESERVE.getIntegerValue() > 0;
    }

    /** null means ready; an existing paid hold keeps its credit until the target/tool changes. */
    BlockBreakResult prepareTool(BlockPos pos, BlockState state, boolean allowToolSwitch, boolean mineTarget) {
        var player = this.port.client().player;
        if (this.nativeProtectionEnabled() && this.port.isDestroying()) {
            boolean same = pos.equals(this.activeDestroyPos)
                    && this.activeReservedSlot == InventoryUtils.getSelectedSlot(player.getInventory());
            ItemStack held = player.getMainHandItem();
            if (same) {
                ItemStack compared = this.activeReservedTool.copy();
                if (compared.isDamageableItem()) compared.setDamageValue(held.getDamageValue());
                same = ItemStack.matches(compared, held);
            }
            if (same && this.toolSwitchService.canContinueReservedBreak(pos, state)) return null;
            this.abortPrevious(player, pos, Direction.DOWN);
        }
        boolean trace = PrinterDebug.ENABLED && mineTarget;
        int beforeSlot = trace ? InventoryUtils.getSelectedSlot(player.getInventory()) : -1;
        var prepared = this.toolSwitchService.prepareForBreak(pos, state, allowToolSwitch, mineTarget);
        if (trace && prepared != ToolPreparationResult.READY && PrinterDebug.TOOL_SWITCH.sample()) {
            var held = player.getMainHandItem();
            PrinterDebug.log("mine tool result={} pos={} tick={} fromSlot={} toSlot={} held={} damage={}",
                    prepared, pos, this.clientTick(), beforeSlot, InventoryUtils.getSelectedSlot(player.getInventory()),
                    held.getItem(), held.getDamageValue());
        }
        return switch (prepared) {
            case READY -> null;
            case HOTBAR_SELECTED -> {
                if (!this.heldToolProgress.canStartAfterSelection(state, player, this.port.client().level, pos)) {
                    yield BlockBreakResult.IN_PROGRESS;
                }
                this.selectedHotbarTick = this.clientTick();
                yield null;
            }
            case BLOCKED_BY_DURABILITY -> BlockBreakResult.BLOCKED;
            default -> BlockBreakResult.IN_PROGRESS;
        };
    }

    private void clearDestroyProgress(LocalPlayer player, BlockPos pos) {
        if (player == null || pos == null || this.port.client().level == null) return;
        try {
            this.port.client().level.destroyBlockProgress(player.getId(), pos, -1);
        } catch (IllegalStateException ignored) {
        }
    }

    int destroyStage() {
        float progress = this.port.destroyProgress() >= 0.7F
                ? 1.0F : this.port.destroyProgress();
        return progress > 0.0F ? (int) (progress * 10.0F) : -1;
    }

    void sendStart(BlockPos pos, Direction direction, boolean mineTarget) {
        if (this.port.client().getConnection() == null) return;
        NetworkUtils.sendPacket(sequence -> {
            if (mineTarget) this.heldToolProgress.started(sequence);
            if (mineTarget && PrinterDebug.MINE_START.sample()) {
                var player = this.port.client().player;
                PrinterDebug.log("mine start pos={} tick={} sequence={} slot={} held={}", pos, this.clientTick(),
                        sequence, InventoryUtils.getSelectedSlot(player.getInventory()), player.getMainHandItem().getItem());
            }
            return this.port.actionPacket(Action.START_DESTROY_BLOCK, pos, direction, sequence);
        });
    }

    void logProgress(BlockPos pos, String stage) {
        if (PrinterDebug.MINE_PROGRESS.sample()) PrinterDebug.log("mine stage={} pos={} tick={} progress={}",
                stage, pos, this.clientTick(), this.port.destroyProgress());
    }

    long clientTick() {
        ClientLevel level = this.port.client().level;
        return level == null ? 0L : level.getGameTime();
    }

    private static final class DelayedDestroyEntry {
        final BlockPos pos;
        final boolean localPrediction;
        final long deadline;
        final boolean mineTarget;

        DelayedDestroyEntry(BlockPos pos, boolean localPrediction, long deadline, boolean mineTarget) {
            this.pos = pos;
            this.localPrediction = localPrediction;
            this.deadline = deadline;
            this.mineTarget = mineTarget;
        }
    }
}
