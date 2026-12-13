package me.aleksilassila.litematica.printer.mixin.printer.litematica;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import fi.dy.masa.litematica.event.InputHandler;
import me.aleksilassila.litematica.printer.integration.inventory.ManualEasyPlace;
import me.aleksilassila.litematica.printer.integration.inventory.PickBlockRequestScope;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = InputHandler.class, remap = false)
public class MixinSchematicPickUseKey {
    @Inject(method = "onKeyInput", at = @At("HEAD"))
    private void litematicaPrinter$otherKey(KeyEvent event, boolean pressed, CallbackInfoReturnable<Boolean> cir) {
        if (!ManualEasyPlace.waiting()) return;
        boolean use = Minecraft.getInstance().options.keyUse.matches(event)
                || fi.dy.masa.litematica.config.Hotkeys.EASY_PLACE_ACTIVATION.getKeybind().getKeys().contains(event.key());
        if (pressed && !use) ManualEasyPlace.cancel();
        if (!pressed && use) ManualEasyPlace.releaseUse();
    }

    @Inject(method = "onMouseClick", at = @At("HEAD"))
    private void litematicaPrinter$otherButton(MouseButtonEvent event, boolean pressed, CallbackInfoReturnable<Boolean> cir) {
        if (!ManualEasyPlace.waiting()) return;
        boolean use = Minecraft.getInstance().options.keyUse.matchesMouse(event)
                || fi.dy.masa.litematica.config.Hotkeys.EASY_PLACE_ACTIVATION.getKeybind().getKeys().contains(event.button() - 100);
        if (pressed && !use) ManualEasyPlace.cancel();
        if (!pressed && use) ManualEasyPlace.releaseUse();
    }

    @Inject(method = "onMouseScroll", at = @At("HEAD"))
    private void litematicaPrinter$scroll(CallbackInfoReturnable<Boolean> cir) {
        ManualEasyPlace.cancel();
    }

    // Litematica also allows PICK_BLOCK_LAST to be explicitly bound to the use key.
    @WrapOperation(method = "handleUseKey", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/util/WorldUtils;doSchematicWorldPickBlock(ZLnet/minecraft/client/Minecraft;)Z"))
    private boolean litematicaPrinter$userPick(boolean closest, Minecraft client, Operation<Boolean> original) {
        ManualEasyPlace.cancel();
        return PickBlockRequestScope.withUserPick(() -> original.call(closest, client));
    }
}
