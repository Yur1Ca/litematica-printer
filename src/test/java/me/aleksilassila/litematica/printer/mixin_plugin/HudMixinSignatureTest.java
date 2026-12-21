package me.aleksilassila.litematica.printer.mixin_plugin;

import me.aleksilassila.litematica.printer.mixin.printer.mc.MixinGui;
//#if MC >= 260200
//$$ import net.minecraft.client.gui.Hud;
//#else
import net.minecraft.client.gui.Gui;
//#endif
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class HudMixinSignatureTest {
    @Test void renderHookCapturesExactlyTheVanillaHudArguments() throws Exception {
        var hook = Arrays.stream(MixinGui.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("hookRenderHud")).findFirst().orElseThrow();
        var parameters = hook.getParameterTypes();
        assertSame(CallbackInfo.class, parameters[parameters.length - 1]);
        var captured = Arrays.copyOf(parameters, parameters.length - 1);
        //#if MC >= 260200
        //$$ var target = Hud.class.getDeclaredMethod("extractRenderState", captured);
        //#elseif MC >= 260100
        var target = Gui.class.getDeclaredMethod("extractRenderState", captured);
        //#else
        //$$ var target = Gui.class.getDeclaredMethod("render", captured);
        //#endif
        assertSame(target.getReturnType(), hook.getReturnType());
    }
}
