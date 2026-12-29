package me.aleksilassila.litematica.printer.printer;

import me.aleksilassila.litematica.printer.PrinterDebug;
import java.util.Objects;
import java.util.function.Function;
import me.aleksilassila.litematica.printer.feature.FeatureActionPolicies;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementPolicy;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehousePlacementNetwork;
import me.aleksilassila.litematica.printer.interaction.ToolSwitchService;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.printer.action.PlacementPolicy;
import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.player.Input;

@SuppressWarnings("SpellCheckingInspection")
public class ActionManager {
    private static final float LOOK_SETTLED_EPSILON_DEGREES = 1.0F;
    private static final double STALE_WAIT_MOVE_DISTANCE_SQR = 0.75D * 0.75D;
    QueuedClick queuedClick;
    PistonLookWait pistonLookWait;
    private final InteractionScreenSessions screenSessions = new InteractionScreenSessions();
    @Nullable
    PlayerLook look;
    boolean needWaitModifyLook = false;
    private boolean waitForHorizontalLook = true;
    private boolean actionRequiresWaitModifyLook = false;
    private long lastQueuedLookTick = Long.MIN_VALUE;
    private float lastQueuedLookYaw;
    private float lastQueuedLookPitch;
    boolean printerInteractionActive;
    boolean easyPlaceProtocolActive;
    boolean activeEasyPlacePolicy;
    private final Function<ActionSource, PlacementPolicy> policies;

    private record PistonLookWait(ToolSwitchService tools, LocalPlayer player, Object connection, Level level,
                                  PlayerLook look, BlockState initialState) {}

    public enum ActionSource {
        GENERIC,
        PRINT,
        FILL,
        COVER,
        FLUID,
        MINE
    }

    public enum SendResult {
        /** The interaction was accepted locally or its use packet was submitted; server confirmation is separate. */
        SENT,
        WAITING_FOR_LOOK,
        NO_QUEUED_ACTION,
        NO_PLAYER,
        STALE_POSITION,
        HELD_ITEM_CHANGED,
        RESERVE_LIMIT,
        NO_GAME_MODE,
        INTERACTION_REJECTED;

        public boolean isSent() {
            return this == SENT;
        }

        public boolean isWaiting() {
            return this == WAITING_FOR_LOOK;
        }
    }

    public ActionManager() {
        this(FeatureActionPolicies::forSource);
    }

    public ActionManager(Function<ActionSource, PlacementPolicy> policies) {
        this.policies = policies;
    }

    public boolean isWaitingForLook() {
        return this.needWaitModifyLook;
    }

    @Nullable
    public PlayerLook getLook() {
        // Keep invalid input private until dispatch rejects the click. Never override vanilla movement with it.
        return this.look != null && this.look.isFinite() ? this.look : null;
    }

    public void setLook(@Nullable PlayerLook look) {
        this.look = look;
    }

    public boolean queueClick(@NotNull BlockPos target, @NotNull Direction side, @NotNull Vec3 hitModifier, boolean useShift) {
        return this.queueClick(target, side, hitModifier, useShift, 1);
    }

    public boolean queueClick(@NotNull BlockPos target, @NotNull Direction side, @NotNull Vec3 hitModifier, boolean useShift, int clickRepeatCount) {
        return this.queueClick(target, side, hitModifier, useShift, clickRepeatCount, null);
    }

    public boolean queueClick(@NotNull BlockPos target, @NotNull Direction side, @NotNull Vec3 hitModifier, boolean useShift, int clickRepeatCount, @Nullable Item[] expectedItems) {
        return this.queueClick(target, side, hitModifier, useShift, clickRepeatCount, expectedItems, ActionSource.GENERIC);
    }

    public boolean queueClick(
            @NotNull BlockPos target,
            @NotNull Direction side,
            @NotNull Vec3 hitModifier,
            boolean useShift,
            int clickRepeatCount,
            @Nullable Item[] expectedItems,
            @NotNull ActionSource source
    ) {
        if (this.queuedClick != null) {
            return false;
        }
        this.queuedClick = new QueuedClick(target, side, hitModifier, useShift, clickRepeatCount, this.policies.apply(source), source);
        this.queuedClick.expectItems(expectedItems);
        return true;
    }

    public void useProtocolHitModifier(@NotNull Vec3 hitModifier) {
        if (this.queuedClick != null) {
            this.queuedClick.useProtocolHit(hitModifier);
        }
    }

    public boolean setQueueCompletionListener(@Nullable Consumer<SendResult> completionListener) {
        if (this.queuedClick == null) {
            return false;
        }
        this.queuedClick.onCompletion(completionListener);
        return true;
    }

    public boolean setBucketPlacement(net.minecraft.world.level.block.state.BlockState goal) {
        if (this.queuedClick == null || this.queuedClick.repeatCount != 1) return false;
        this.queuedClick.bucketGoal = goal;
        return true;
    }

    public boolean setWaterSurfacePlacement() {
        if (this.queuedClick == null) return false;
        this.queuedClick.waterSurfacePlacement = true;
        return true;
    }

    public void onQueuedUseItemOnSent(IntConsumer listener) {
        if (this.queuedClick != null) this.queuedClick.useItemOnSent = listener;
    }

    public boolean setExpectedStackPredicate(@Nullable Predicate<ItemStack> expectedStackPredicate) {
        if (this.queuedClick == null) {
            return false;
        }
        this.queuedClick.expectStack(expectedStackPredicate);
        return true;
    }

    public boolean usePassiveItemForAdjustment() {
        QueuedClick click = this.queuedClick;
        if (click == null || click.source != ActionSource.PRINT || click.useShift || click.repeatCount != 1
                || click.expectedItems == null || click.expectedItems.length != 1
                || click.expectedItems[0] != Items.AIR) return false;
        click.passiveItemAdjustment = true;
        return true;
    }

    public boolean setWarehousePlacement(BlockPos target, int expectedStateId) {
        if (this.queuedClick != null && this.queuedClick.useProtocol) return false;
        return this.markWarehousePlacement(target, expectedStateId, null);
    }

    public boolean setWarehouseStatePlacement(BlockPos target, int expectedStateId, BlockState desiredState) {
        return desiredState != null && this.markWarehousePlacement(target, expectedStateId, desiredState);
    }

    public boolean setWarehouseRejectedIceNonce(int nonce) {
        QueuedClick click = this.queuedClick;
        if (nonce <= 0 || click == null || click.warehouseTarget == null || click.repeatCount != 1
                || click.warehouseRejectedIceNonce != 0) return false;
        click.warehouseRejectedIceNonce = nonce;
        return true;
    }

    private boolean markWarehousePlacement(BlockPos target, int expectedStateId, @Nullable BlockState desiredState) {
        QueuedClick click = this.queuedClick;
        if (click == null || click.repeatCount != 1 || expectedStateId < 0
                || click.expectedStackPredicate != null
                || !VoidWarehousePlacementPolicy.supportsItems(click.expectedItems)) return false;
        click.warehouseTarget = target.immutable();
        click.warehouseExpectedStateId = expectedStateId;
        click.warehouseDesiredState = desiredState;
        click.warehouseRejectedIceNonce = 0;
        return true;
    }

    public SendResult sendQueue(@Nullable LocalPlayer player) {
        return QueuedClickDispatch.sendQueue(this, player);
    }

    protected boolean sendWarehousePlacement(Item[] candidates, BlockPos target, BlockHitResult hit, int expectedStateId) {
        return VoidWarehousePlacementNetwork.requestPlace(candidates, target, hit, expectedStateId,
                this.queuedWarehouseRejectedIceNonce());
    }

    protected boolean sendWarehouseStatePlacement(Item[] candidates, BlockPos target,
            BlockHitResult physicalHit, int expectedStateId, BlockState desiredState) {
        return VoidWarehousePlacementNetwork.requestStatePlace(
                candidates, target, physicalHit, expectedStateId, desiredState, this.queuedWarehouseRejectedIceNonce());
    }

    protected final int queuedWarehouseRejectedIceNonce() {
        return this.queuedClick == null ? 0 : this.queuedClick.warehouseRejectedIceNonce;
    }

    void armTaskAnvilScreenSuppression(QueuedClick click) {
        if (!this.screenSessions.hasManualAnvilScreenAllowance(System.nanoTime())
                && click.policy.suppressAnvilScreen()
                && Reference.MINECRAFT.level != null
                && Reference.MINECRAFT.level.getBlockState(click.target).getBlock() instanceof AnvilBlock) {
            this.screenSessions.armTaskAnvilScreen(System.nanoTime());
        }
    }

    public boolean consumeTaskAnvilScreenSuppression() {
        return this.screenSessions.consumeTaskAnvilScreenSuppression(System.nanoTime());
    }

    public void prioritizeManualAnvilScreen() {
        this.screenSessions.prioritizeManualAnvilScreen(System.nanoTime());
    }

    public boolean consumeManualAnvilScreenAllowance() {
        return this.screenSessions.consumeManualAnvilScreenAllowance(System.nanoTime());
    }

    void restoreShift(LocalPlayer player, QueuedClick click, boolean wasSneak) {
        if (click.useShift && !wasSneak) {
            setShift(player, false);
        } else if (!click.useShift && wasSneak) {
            setShift(player, true);
        }
    }

    SendResult finish(QueuedClick click, SendResult result) {
        if (PrinterDebug.ENABLED && (result == SendResult.SENT ? PrinterDebug.PLACE_SENT : PrinterDebug.PLACE_REJECTED).sample()) {
            PrinterDebug.log("placement result={} target={} face={}", result, click.target, click.side);
        }
        Consumer<SendResult> completionListener = click.completionListener;
        this.clearQueue();
        if (completionListener != null) {
            completionListener.accept(result);
        }
        return result;
    }

    /**
     * Cancel a queued action and complete its task callback. Inventory/container workflows use
     * this instead of silently dropping an action that may already have entered a queued state.
     */
    public void cancelQueue() {
        QueuedClick click = this.queuedClick;
        if (click == null) {
            this.clearQueue();
            return;
        }
        Consumer<SendResult> completionListener = click.completionListener;
        this.clearQueue();
        if (completionListener != null) {
            completionListener.accept(SendResult.NO_QUEUED_ACTION);
        }
    }

    public boolean isPrinterInteractionActive() {
        return this.printerInteractionActive;
    }

    public boolean isEasyPlaceProtocolActive() {
        return this.printerInteractionActive
                && this.activeEasyPlacePolicy
                && this.easyPlaceProtocolActive;
    }

    public void armPrintSignEdit(BlockPos blockPos) {
        long now = System.nanoTime();
        this.screenSessions.armPrintSignEdit(blockPos.asLong(), now);
    }

    public void confirmPrintSignEditSent(BlockPos blockPos) {
        this.screenSessions.confirmPrintSignEditSent(blockPos.asLong(), System.nanoTime());
    }

    public void cancelPrintSignEdit(BlockPos blockPos) {
        this.screenSessions.cancelPrintSignEdit(blockPos.asLong());
    }

    public boolean consumePrintSignEdit(BlockPos blockPos) {
        return this.screenSessions.consumePrintSignEdit(blockPos.asLong(), System.nanoTime());
    }

    public void setShift(LocalPlayer player, boolean shift) {
        Input input = new Input(player.input.keyPresses.forward(), player.input.keyPresses.backward(), player.input.keyPresses.left(), player.input.keyPresses.right(), player.input.keyPresses.jump(), shift, player.input.keyPresses.sprint());
        ServerboundPlayerInputPacket packet = new ServerboundPlayerInputPacket(input);
        player.setShiftKeyDown(shift);
        NetworkUtils.sendPacket(packet);
    }

    public void setWaitForHorizontalLook(boolean waitForHorizontalLook) {
        this.waitForHorizontalLook = waitForHorizontalLook;
    }

    public void setNeedWaitModifyLookFromAction(boolean actionRequiresWaitModifyLook) {
        this.actionRequiresWaitModifyLook = actionRequiresWaitModifyLook;
    }

    boolean requiresPistonLookTick(QueuedClick click) {
        return this.actionRequiresWaitModifyLook && !click.useProtocol && click.warehouseDesiredState == null
                && click.expectedItems != null && click.expectedItems.length == 1
                && (click.expectedItems[0] == Items.PISTON || click.expectedItems[0] == Items.STICKY_PISTON)
                && this.look != null && DirectionUtils.orderedByNearest(this.look.yaw, this.look.pitch)[0].getAxis().isHorizontal();
    }

    SendResult waitForPistonLook(LocalPlayer player, QueuedClick click, @Nullable ToolSwitchService tools) {
        var connection = player.connection == null ? null : player.connection.getConnection();
        var level = player.level();
        if (tools == null || connection == null || !player.isWithinBlockInteractionRange(click.target, 1.0)) {
            return SendResult.STALE_POSITION;
        }
        if (this.pistonLookWait == null) {
            this.pistonLookWait = new PistonLookWait(tools, player, connection, level, this.look, level.getBlockState(click.target));
        } else if (this.pistonLookWait.tools() != tools || this.pistonLookWait.player() != player
                || this.pistonLookWait.connection() != connection || this.pistonLookWait.level() != level
                || !Objects.equals(this.pistonLookWait.look(), this.look)
                || this.pistonLookWait.initialState() != level.getBlockState(click.target)) {
            return SendResult.STALE_POSITION;
        }
        boolean heldPiston = click.warehouseTarget == null;
        if (heldPiston && !isHoldingExpectedItem(player, click)) return SendResult.HELD_ITEM_CHANGED;
        if (tools.lookTickConfirmed(click, this.look, heldPiston)) return SendResult.SENT;
        this.needWaitModifyLook = true;
        return SendResult.WAITING_FOR_LOOK;
    }

    boolean shouldWaitForServerLook(LocalPlayer player, QueuedClick click) {
        if ((!this.waitForHorizontalLook && !this.actionRequiresWaitModifyLook)
                || click.useProtocol
                || this.needWaitModifyLook
                || this.look == null) {
            return false;
        }
        Direction lookDirection = DirectionUtils.orderedByNearest(this.look.yaw, this.look.pitch)[0];
        return lookDirection.getAxis().isHorizontal()
                && !isPlayerLookSettled(player, this.look);
    }

    boolean shouldDropStaleQueuedClick(LocalPlayer player, QueuedClick click) {
        if (!this.needWaitModifyLook || click.queuedPlayerPosition == null) {
            return false;
        }
        long currentTick = Reference.MINECRAFT.level == null ? Long.MIN_VALUE : Reference.MINECRAFT.level.getGameTime();
        if (currentTick == Long.MIN_VALUE || currentTick <= click.queuedTick) {
            return false;
        }
        return player.position().distanceToSqr(click.queuedPlayerPosition) > STALE_WAIT_MOVE_DISTANCE_SQR;
    }

    static boolean isHoldingExpectedItem(LocalPlayer player, QueuedClick click) {
        ItemStack mainHand = player.getMainHandItem();
        if (click.passiveItemAdjustment) {
            return !click.useProtocol && !player.isSecondaryUseActive() && InventoryUtils.isPassiveInteractionItem(mainHand);
        }
        // 🔴 最后一米的硬闸：改名成「虚空仓库」的工作台，右键会被服务端接管成「打开仓库界面」，
        // 方块永远放不下。不管这条点击是谁排的队，一律不许用它右键 —— 否则就是
        // 「右键 → 弹界面 → 方块没放下 → 下一 tick 再右键」的死循环（玩家按 Esc 也退不掉）。
        // 这里返回 false 只会让这一击被丢弃（HELD_ITEM_CHANGED），下一次放置会走材料选择，
        // 那时它已经被判成「不是建材」，于是转去补货要一个干净的工作台。
        if (VoidWarehouseTriggerItem.isTrigger(mainHand)) {
            return false;
        }
        if (click.expectedStackPredicate != null
                && !click.expectedStackPredicate.test(mainHand)) {
            return false;
        }
        if (click.expectedItems == null || click.expectedItems.length == 0) {
            return true;
        }
        Item heldItem = mainHand.getItem();
        for (Item expectedItem : click.expectedItems) {
            if (heldItem.equals(expectedItem)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlayerLookSettled(LocalPlayer player, PlayerLook look) {
        return Math.abs(Mth.wrapDegrees(player.getYRot() - look.yaw)) <= LOOK_SETTLED_EPSILON_DEGREES
                && Math.abs(player.getXRot() - look.pitch) <= LOOK_SETTLED_EPSILON_DEGREES;
    }

    boolean shouldSendQueuedLook(PlayerLook look) {
        long tick = Reference.MINECRAFT.level == null ? Long.MIN_VALUE : Reference.MINECRAFT.level.getGameTime();
        if (tick == Long.MIN_VALUE || this.lastQueuedLookTick != tick) {
            return true;
        }
        return Math.abs(Mth.wrapDegrees(this.lastQueuedLookYaw - look.yaw)) > LOOK_SETTLED_EPSILON_DEGREES
                || Math.abs(this.lastQueuedLookPitch - look.pitch) > LOOK_SETTLED_EPSILON_DEGREES;
    }

    void recordQueuedLook(PlayerLook look) {
        this.lastQueuedLookTick = Reference.MINECRAFT.level == null ? Long.MIN_VALUE : Reference.MINECRAFT.level.getGameTime();
        this.lastQueuedLookYaw = look.yaw;
        this.lastQueuedLookPitch = look.pitch;
    }

    public void clearQueue() {
        if (this.pistonLookWait != null) {
            this.pistonLookWait.tools().cancelLookWait(this.queuedClick);
            this.pistonLookWait = null;
        }
        this.queuedClick = null;
        this.needWaitModifyLook = false;
        this.waitForHorizontalLook = true;
        this.actionRequiresWaitModifyLook = false;
        this.look = null;
        this.printerInteractionActive = false;
        this.easyPlaceProtocolActive = false;
        this.activeEasyPlacePolicy = false;
    }

    public void resetRuntime() {
        this.clearQueue();
        this.screenSessions.reset();
    }
}
