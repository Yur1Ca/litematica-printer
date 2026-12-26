package me.aleksilassila.litematica.printer.mixin.printer.litematica.gui;

import fi.dy.masa.litematica.gui.GuiMainMenu;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.widgets.WidgetBase;
import fi.dy.masa.malilib.render.GuiContext;
import me.aleksilassila.litematica.printer.gui.ButtonListenerChangeMenu;
import me.aleksilassila.litematica.printer.gui.ButtonType;
import me.aleksilassila.litematica.printer.gui.MainMenuButtonPosition;
import me.aleksilassila.litematica.printer.mixin.printer.malilib.GuiBaseAccessor;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Rectangle;
import java.util.List;
import java.util.stream.Stream;

@Mixin(value = GuiMainMenu.class, remap = false)
public abstract class MixinLitematicaGuiMainMenu extends GuiBase {
    @Unique private ButtonGeneric litematicaPrinter$button;
    @Unique private int litematicaPrinter$widgetCount;

    @Invoker(remap = false)
    public abstract int callGetButtonWidth();

    @Inject(method = "initGui", at = @At("RETURN"), remap = false)
    private void litematicaPrinter$initButton(CallbackInfo ci) {
        ButtonType type = ButtonType.PRINTER_SETTINGS;
        this.litematicaPrinter$button = addButton(
                new ButtonGeneric(0, 0, callGetButtonWidth(), MainMenuButtonPosition.HEIGHT, type.getDisplayName()),
                new ButtonListenerChangeMenu(type, this));
        this.litematicaPrinter$widgetCount = 0;
        litematicaPrinter$positionButton();
    }

    @Override
    //#if MC >= 260400
    //$$ protected void drawWidgets(GuiContext ctx) {
    //$$     litematicaPrinter$positionButton();
    //$$     super.drawWidgets(ctx);
    //#else
    protected void drawWidgets(GuiContext ctx, int mouseX, int mouseY) {
        litematicaPrinter$positionButton();
        super.drawWidgets(ctx, mouseX, mouseY);
    //#endif
    }

    @Override
    public boolean onMouseClicked(MouseButtonEvent event, boolean doubleClick) {
        litematicaPrinter$positionButton();
        return super.onMouseClicked(event, doubleClick);
    }

    @Unique
    private void litematicaPrinter$positionButton() {
        ButtonGeneric button = this.litematicaPrinter$button;
        if (button == null) return;
        // Other addons can register their buttons after our initGui injection.
        GuiBaseAccessor gui = (GuiBaseAccessor) this;
        List<WidgetBase> widgets = gui.litematicaPrinter$getWidgets();
        //#if MC >= 260400
        //$$ List<WidgetBase> buttons = List.of();
        //#else
        var buttons = gui.litematicaPrinter$getButtons();
        //#endif
        int count = widgets.size() + buttons.size();
        if (count == this.litematicaPrinter$widgetCount) return;
        this.litematicaPrinter$widgetCount = count;

        List<Rectangle> occupied = Stream.concat(widgets.stream(), buttons.stream())
                .filter(widget -> widget != button)
                .map(widget -> new Rectangle(widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight()))
                .toList();
        var slot = MainMenuButtonPosition.find(button.getWidth(), getScreenWidth(), getScreenHeight(), occupied);
        button.setPosition(slot.x(), slot.y());
    }
}
