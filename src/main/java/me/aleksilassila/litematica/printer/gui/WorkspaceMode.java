package me.aleksilassila.litematica.printer.gui;

import fi.dy.masa.malilib.config.options.ConfigBooleanHotkeyed;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;

/** Display order follows the sidebar, independently of the hotkey's cycling order. */
enum WorkspaceMode {
    PRINT(WorkspacePage.PRINT, PrintModeType.PRINTER, Configs.Core.PRINT),
    MINE(WorkspacePage.MINE, PrintModeType.MINE, Configs.Core.MINE),
    FILL(WorkspacePage.FILL, PrintModeType.FILL, Configs.Core.FILL),
    COVER(WorkspacePage.COVER, PrintModeType.COVER, Configs.Core.COVER),
    FLUID(WorkspacePage.FLUID, PrintModeType.FLUID, Configs.Core.FLUID),
    BEDROCK(WorkspacePage.BEDROCK, PrintModeType.BEDROCK, Configs.Hotkeys.BEDROCK);

    final WorkspacePage page;
    final PrintModeType mode;
    final ConfigBooleanHotkeyed toggle;

    WorkspaceMode(WorkspacePage page, PrintModeType mode, ConfigBooleanHotkeyed toggle) {
        this.page = page;
        this.mode = mode;
        this.toggle = toggle;
    }

    static boolean multi() {
        return Configs.Core.WORK_MODE.getOptionListValue() == WorkingModeType.MULTI;
    }

    boolean active() {
        return multi() ? this.toggle.getBooleanValue() : Configs.Core.WORK_MODE_TYPE.getOptionListValue() == this.mode;
    }

    void select() {
        if (multi()) this.toggle.toggleBooleanValue();
        else Configs.Core.WORK_MODE_TYPE.setOptionListValue(this.mode);
    }
}
