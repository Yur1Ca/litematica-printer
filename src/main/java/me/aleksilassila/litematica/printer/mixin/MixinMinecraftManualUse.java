package me.aleksilassila.litematica.printer.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.ManualEasyPlace;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MixinMinecraftManualUse {

    // Only the queued physical click may arm a deferred placement. Vanilla's second call repeats while held.
    @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 0))
    private void litematicaPrinter$manualUse(Minecraft client, Operation<Void> original) {
        ManualEasyPlace.withInput(() -> original.call(client));
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void preserveManualAnvilScreens(CallbackInfo ci) {
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null && runtime.containerSync() != null && runtime.containerSync().guardManualUse()) {
            ci.cancel();
            return;
        }
        if (!Configs.Core.WORK_SWITCH.getBooleanValue()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.level != null
                && client.hitResult instanceof BlockHitResult blockHit
                && client.level.getBlockState(blockHit.getBlockPos()).getBlock() instanceof AnvilBlock) {
            RuntimeAccess.get().actionBroker().prioritizeManualAnvilScreen();
        }
    }
}
