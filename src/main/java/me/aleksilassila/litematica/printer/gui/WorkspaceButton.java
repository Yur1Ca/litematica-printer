package me.aleksilassila.litematica.printer.gui;

import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
//#if MC >= 260400
//$$ import fi.dy.masa.malilib.gui.button.IButtonActionHandler;
//#else
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
//#endif
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.RenderUtils;

/** Text-only MaLiLib buttons. The screen owns the navigation selection background. */
final class WorkspaceButton extends ButtonGeneric {
    enum Style { NAVIGATION, NORMAL, SELECTED, RESET }

    // MaLiLib 0.31 expects the handler to report that the click was consumed.
    @FunctionalInterface
    //#if MC >= 260400
    //$$ interface Action extends IButtonActionHandler {
    //$$     void actionPerformedWithButton(ButtonBase button, int mouseButton);
    //$$
    //$$     @Override
    //$$     default boolean handleAction(ButtonBase button, int mouseButton) {
    //$$         actionPerformedWithButton(button, mouseButton);
    //$$         return true;
    //$$     }
    //$$ }
    //#else
    interface Action extends IButtonActionListener {}
    //#endif

    private final Style style;

    WorkspaceButton(int x, int y, int width, int height, String label, Style style, String... hover) {
        super(x, y, width, height, label, hover);
        this.style = style;
        int padding = style == Style.NAVIGATION ? 12 : 6;
        this.setDisplayString(ConfigUi.fitText(label, width - padding, this::getStringWidth));
        if (!label.equals(this.displayString) && hover.length == 0) this.setHoverStrings(label);
    }

    @Override
    public boolean onMouseScrolledImpl(double mouseX, double mouseY, double horizontal, double vertical) {
        // MaLiLib normally converts wheel motion to clicks, which could start work unintentionally.
        return false;
    }

    @Override
    //#if MC >= 260400
    //$$ public void render(GuiContext ctx, boolean selected) {
    //$$     int mouseX = ctx.mouseX(), mouseY = ctx.mouseY();
    //#else
    public void render(GuiContext ctx, int mouseX, int mouseY, boolean selected) {
    //#endif
        this.hovered = this.isMouseOver(mouseX, mouseY);
        if (!this.visible || (!this.enabled && this.style == Style.RESET)) return;
        int y = this.getY() + (this.getHeight() - 8) / 2;
        if (this.style == Style.NAVIGATION) {
            if (this.hovered) {
                RenderUtils.drawRect(ctx, this.getX() + 2, this.getY(), this.getWidth() - 2, this.getHeight(), 0xFF444449);
            }
            this.drawString(ctx, this.getX() + 6, y, this.hovered ? 0xFFFFFFFF : 0xFFE2E2E6, this.displayString);
            return;
        }
        boolean light = this.style == Style.SELECTED;
        if (this.style != Style.RESET || this.hovered) {
            drawFace(ctx, this, this.hovered, light ? 0xFFE3E3E7 : 0xFF38383E);
        }
        this.drawCenteredString(ctx, this.getX() + this.getWidth() / 2, y,
                light ? 0xFF161618 : 0xFFF1F1F3, this.displayString);
    }

    static void drawFace(GuiContext ctx, ButtonGeneric button, boolean hovered, int fill) {
        int x = button.getX(), y = button.getY(), w = button.getWidth(), h = button.getHeight();
        RenderUtils.drawRect(ctx, x, y, w, h, hovered ? 0xFFFFFFFF : 0xFF606067);
        RenderUtils.drawRect(ctx, x + 1, y + 1, w - 2, h - 2, fill);
    }
}
