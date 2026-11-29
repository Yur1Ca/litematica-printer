package me.aleksilassila.litematica.printer.mixin.printer.mc;

import me.aleksilassila.litematica.printer.interaction.MiningInteractionController;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionPort;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.mixin_extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Thin Minecraft field bridge. Mining policy and state transitions live outside the Mixin. */
// Priority rationale: the port must observe Tweakeroo/Litematica's final interaction decision;
// it delegates policy and only replaces behavior while an explicit printer mining session runs.
@Mixin(value = MultiPlayerGameMode.class, priority = 1020)
public abstract class MixinMultiPlayerGameMode implements MultiPlayerGameModeExtension, MiningInteractionPort {
    @Shadow private BlockPos destroyBlockPos;
    @Shadow private ItemStack destroyingItem;
    @Shadow private float destroyProgress;
    @Shadow private boolean isDestroying;
    @Shadow private int carriedIndex;
    @Shadow @Final private Minecraft minecraft;
    @Unique private MiningInteractionController litematica_printer$mining;

    @Shadow public abstract boolean destroyBlock(BlockPos pos);
    @Shadow protected abstract boolean sameDestroyTarget(BlockPos pos);
    @Shadow protected abstract void ensureHasSentCarriedItem();
    @Shadow public abstract InteractionResult useItemOn(LocalPlayer player, InteractionHand hand, BlockHitResult hit);
    @Shadow public abstract InteractionResult useItem(net.minecraft.world.entity.player.Player player, InteractionHand hand);

    @Unique
    private MiningInteractionController litematica_printer$controller() {
        if (this.litematica_printer$mining == null) {
            this.litematica_printer$mining = new MiningInteractionController(
                    this,
                    RuntimeAccess.get().toolSwitchService()
            );
        }
        return this.litematica_printer$mining;
    }

    //#if MC >= 260100
    @Inject(method = "handleContainerInput", at = @At("HEAD"), cancellable = true)
    //#else
    //$$ @Inject(method = "handleInventoryMouseClick", at = @At("HEAD"), cancellable = true)
    //#endif
    private void printer$guardContainerSyncInput(CallbackInfo ci) {
        if (RuntimeAccess.get().containerSync().guardManualInput()
                || RuntimeAccess.get().chestTrackerAdapter().guardManualInput()) ci.cancel();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void litematica_printer$tickMiningController(CallbackInfo ci) {
        this.litematica_printer$controller().tick();
    }

    @Override public void litematica_printer$resetRuntime() { this.litematica_printer$controller().reset(); }
    @Override public boolean litematica_printer$isPendingDelayedDestroy(BlockPos pos) {
        return this.litematica_printer$controller().isPendingDelayedDestroy(pos);
    }
    @Override public void litematica_printer$confirmServerBlockUpdate(BlockPos pos) {
        this.litematica_printer$controller().confirmServerBlockUpdate(pos);
    }
    @Override public void litematica_printer$confirmServerBlockUpdate(BlockPos pos, boolean confirmedAir) {
        this.litematica_printer$controller().confirmServerBlockUpdate(pos, confirmedAir);
    }
    @Override public BlockBreakResult litematica_printer$continueDestroyBlockForMine(
            BlockPos pos, Direction direction, boolean allowToolSwitch) {
        return this.litematica_printer$controller().continueForMine(pos, direction, allowToolSwitch);
    }
    @Override public BlockBreakResult litematica_printer$continueDestroyBlock(
            boolean localPrediction, BlockPos pos, Direction direction,
            boolean forceDelayedDestroy, boolean allowToolSwitch) {
        return this.litematica_printer$controller().continueDestroy(
                localPrediction, pos, direction, forceDelayedDestroy, allowToolSwitch);
    }

    @Override
    public InteractionResult litematica_printer$useItemOn(
            boolean localPrediction, InteractionHand hand, BlockHitResult hit) {
        if (localPrediction) {
            return this.useItemOn(this.minecraft.player, hand, hit);
        }
        this.ensureHasSentCarriedItem();
        if (!this.minecraft.level.getWorldBorder().isWithinBounds(hit.getBlockPos())) return InteractionResult.FAIL;
        NetworkUtils.sendPacket(sequence -> new ServerboundUseItemOnPacket(hand, hit, sequence));
        return InteractionResult.PASS;
    }

    @Override public InteractionResult litematica_printer$useItem(InteractionHand hand,
            me.aleksilassila.litematica.printer.printer.PlayerLook look) {
        LocalPlayer player = this.minecraft.player;
        if (player == null || look == null) return InteractionResult.FAIL;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        try {
            player.setYRot(look.yaw);
            player.setXRot(look.pitch);
            return this.useItem(player, hand);
        } finally {
            player.setYRot(yaw);
            player.setXRot(pitch);
        }
    }

    @Override public Minecraft client() { return this.minecraft; }
    @Override public BlockPos destroyPos() { return this.destroyBlockPos; }
    @Override public void destroyPos(BlockPos pos) { this.destroyBlockPos = pos; }
    @Override public ItemStack destroyingItem() { return this.destroyingItem; }
    @Override public void destroyingItem(ItemStack stack) { this.destroyingItem = stack; }
    @Override public float destroyProgress() { return this.destroyProgress; }
    @Override public void destroyProgress(float progress) { this.destroyProgress = progress; }
    @Override public boolean isDestroying() { return this.isDestroying; }
    @Override public void isDestroying(boolean destroying) { this.isDestroying = destroying; }
    @Override public boolean matchesDestroyTarget(BlockPos pos) { return this.sameDestroyTarget(pos); }
    @Override public boolean isInventorySwitchPending() {
        return RuntimeAccess.get().inventorySwitchGuard().isWaiting();
    }
    @Override public void ensureCarriedItemSent() { this.ensureHasSentCarriedItem(); }
    @Override public void litematica_printer$recordSentHotbarSlot(int slot) { this.carriedIndex = slot; }
    @Override public void onPendingDestroyExpired(BlockPos pos) {
        RuntimeAccess.get().scanEngine().reoffer("mine", pos);
    }

    @Override
    public ServerboundPlayerActionPacket actionPacket(
            ServerboundPlayerActionPacket.Action action, BlockPos pos, Direction direction, int sequence) {
        return new ServerboundPlayerActionPacket(action, pos, direction, sequence);
    }
}
