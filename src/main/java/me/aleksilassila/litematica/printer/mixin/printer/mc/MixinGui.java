package me.aleksilassila.litematica.printer.mixin.printer.mc;

import me.aleksilassila.litematica.printer.render.Render2D;
import me.aleksilassila.litematica.printer.render.HudVisibilityPolicy;
import me.aleksilassila.litematica.printer.render.ModeSwitchOverlay;
import me.aleksilassila.litematica.printer.render.SchematicProgressHud;
import me.aleksilassila.litematica.printer.utils.render.Render2DUtils;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.config.ProgressHudConfig;
import net.minecraft.client.Minecraft;
//#if MC >= 260200
//$$ import net.minecraft.client.gui.Hud;
//#else
import net.minecraft.client.gui.Gui;
//#endif

import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//#if MC < 260400
import net.minecraft.client.DeltaTracker;
//#endif


//#if MC >= 260200
//$$ @Mixin(Hud.class)
//#else
@Mixin(Gui.class)
//#endif
public abstract class MixinGui {
    // @formatter:off
    //#if MC >= 260100
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    //#else
    //$$ @Inject(method = "render", at = @At("TAIL"))
    //#endif

    //#if MC >= 260400
    //$$ private void hookRenderHud(GuiGraphicsExtractor guiGraphics, CallbackInfo ci) {
    //#else
    private void hookRenderHud(GuiGraphicsExtractor guiGraphics, DeltaTracker deltaTracker, CallbackInfo ci) {
    //#endif
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        //#if MC >= 260200
        //$$ boolean guiHidden = ((Hud) (Object) this).isHidden();
        //#else
        boolean guiHidden = mc.options.hideGui;
        //#endif
        boolean printerHud = !mc.player.isSpectator() && HudVisibilityPolicy.shouldRender(
                Configs.Core.WORK_SWITCH.getBooleanValue(),
                Configs.Core.RENDER_HUD.getBooleanValue(),
                Configs.Core.MISSING_MATERIAL_HUD.getBooleanValue(),
                guiHidden);
        boolean progressHud = !guiHidden && ProgressHudConfig.ENABLED.getBooleanValue();
        if (printerHud || progressHud) {
            Render2DUtils.initGuiGraphics(guiGraphics);
            int width = mc.getWindow().getGuiScaledWidth();
            int height = mc.getWindow().getGuiScaledHeight();
            if (printerHud) Render2D.INSTANCE.render(width, height);
            if (progressHud) SchematicProgressHud.INSTANCE.render(mc, width, height);
        }
        ModeSwitchOverlay.INSTANCE.render(guiGraphics, mc);
    }
    // @formatter:on
}
