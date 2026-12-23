package me.aleksilassila.litematica.printer.gui;

import com.mojang.blaze3d.platform.InputConstants;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.RenderUtils;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;

import java.util.List;

import static me.aleksilassila.litematica.printer.gui.WorkspaceButton.Style.*;

final class WorkspaceControls {
    private WorkspaceControls() {}

    static void build(ConfigUi screen, WorkspaceLayout layout, WorkspacePage page, boolean printingDetails) {
        if (layout.sidebarWidth() > 0) {
            for (WorkspacePage entry : WorkspacePage.values()) {
                screen.addButton(new WorkspaceButton(12, layout.navigationY(entry), layout.sidebarWidth() - 8,
                        layout.navigationButtonHeight(), entry.title(), NAVIGATION, entry.description()), (WorkspaceButton.Action) (b, mouse) -> {
                    if (entry != page) screen.selectPage(entry);
                });
            }
        }
        boolean running = Configs.Core.WORK_SWITCH.getBooleanValue();
        String status = ConfigUi.text(running ? "running" : "stopped");
        String keys = Configs.Core.WORK_SWITCH.getKeybind().getKeysDisplayString();
        String hint = keys.isBlank() ? status : status + "   " + keys;
        String label = screen.getStringWidth(hint) <= layout.switchWidth() - 8 ? hint : status;
        screen.addButton(new WorkspaceButton(layout.right() - layout.switchWidth(), 4, layout.switchWidth(), 18,
                label, running ? SELECTED : NORMAL, hint), (WorkspaceButton.Action) (b, mouse) -> {
            if (mouse == InputConstants.MOUSE_BUTTON_LEFT) screen.changeWorkspaceSetting(Configs.Core.WORK_SWITCH::toggleBooleanValue, false);
        });
        if (page != WorkspacePage.WORKBENCH) return;
        int x = layout.typeX();
        for (WorkingModeType type : List.of(WorkingModeType.SINGLE, WorkingModeType.MULTI)) {
            boolean active = Configs.Core.WORK_MODE.getOptionListValue() == type;
            screen.addButton(new WorkspaceButton(x, layout.headingY(), layout.typeWidth(), 18,
                    type.getDisplayName(), active ? SELECTED : NORMAL), (WorkspaceButton.Action) (b, mouse) -> {
                if (mouse == InputConstants.MOUSE_BUTTON_LEFT && Configs.Core.WORK_MODE.getOptionListValue() != type) {
                    screen.changeWorkspaceSetting(() -> Configs.Core.WORK_MODE.setOptionListValue(type), true);
                }
            });
            x += layout.typeWidth() + 2;
        }
        if (WorkspaceMode.PRINT.active()) {
            screen.addButton(new WorkspaceButton(layout.typeX() - layout.detailsWidth() - 6, layout.headingY(),
                    layout.detailsWidth(), 18, ConfigUi.text(printingDetails ? "less_printing" : "more_printing"), NORMAL),
                    (WorkspaceButton.Action) (b, mouse) -> screen.togglePrintingDetails());
        }
        int columns = layout.modeColumns();
        for (WorkspaceMode mode : WorkspaceMode.values()) {
            int col = mode.ordinal() % columns;
            int left = layout.listX() + col * (layout.listWidth() + 3) / columns;
            int right = layout.listX() + (col + 1) * (layout.listWidth() + 3) / columns - 3;
            int y = layout.headingY() + 22 + mode.ordinal() / columns * 21;
            screen.addButton(new WorkspaceButton(left, y, right - left, 18, mode.page.title(),
                    mode.active() ? SELECTED : NORMAL, mode.page.title(), mode.page.description()), (WorkspaceButton.Action) (b, mouse) -> {
                if (mouse == InputConstants.MOUSE_BUTTON_LEFT && (WorkspaceMode.multi() || !mode.active())) screen.changeWorkspaceSetting(mode::select, true);
            });
        }
    }

    static void drawSidebar(ConfigUi screen, GuiContext ctx, WorkspaceLayout layout, WorkspacePage page) {
        if (layout.sidebarWidth() == 0) return;
        RenderUtils.drawRect(ctx, 8, 42, layout.sidebarWidth(), layout.footerY() - 46, 0xFF19191C);
        int y = layout.navigationY(page);
        int h = layout.navigationButtonHeight();
        RenderUtils.drawRect(ctx, 12, y, layout.sidebarWidth() - 8, h, 0xFF38383E);
        RenderUtils.drawRect(ctx, 12, y, 2, h, 0xFFE8E8ED);
        if (layout.groupGap() >= 15) {
            group(screen, ctx, layout, WorkspacePage.PRINT, "features");
            group(screen, ctx, layout, WorkspacePage.COMMON, "other");
        }
    }

    private static void group(ConfigUi screen, GuiContext ctx, WorkspaceLayout layout, WorkspacePage first, String key) {
        screen.drawString(ctx, ConfigUi.fitText(ConfigUi.text(key), layout.sidebarWidth() - 18, screen::getStringWidth),
                18, layout.navigationY(first) - 13, 0xFFA9A9B0);
    }
}
