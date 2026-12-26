package me.aleksilassila.litematica.printer.mixin.printer.malilib;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.widgets.WidgetBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(value = GuiBase.class, remap = false)
public interface GuiBaseAccessor {
    @Accessor("widgets")
    List<WidgetBase> litematicaPrinter$getWidgets();

    //#if MC < 260400
    @Accessor("buttons")
    List<ButtonBase> litematicaPrinter$getButtons();
    //#endif
}
