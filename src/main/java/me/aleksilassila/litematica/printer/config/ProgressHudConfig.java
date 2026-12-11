package me.aleksilassila.litematica.printer.config;

import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigInteger;

/** The selected placement can be tracked independently of the printer work switch. */
public final class ProgressHudConfig extends ConfigBuilders {
    private ProgressHudConfig() {}

    public static final ConfigBoolean ENABLED = toggle("progressHud", false);
    public static final ConfigInteger OFFSET_RIGHT = integer("progressHudX").defaultValue(10).range(0, 4096)
            .setVisible(ENABLED::getBooleanValue).build();
    public static final ConfigInteger OFFSET_TOP = integer("progressHudY").defaultValue(10).range(0, 4096)
            .setVisible(ENABLED::getBooleanValue).build();
    public static final ConfigBoolean SHOW_BAR = bool("progressHudBar").defaultValue(true)
            .setVisible(ENABLED::getBooleanValue).build();
    public static final ConfigInteger UPDATE_INTERVAL = integer("progressHudUpdateInterval").defaultValue(5).range(1, 100)
            .setVisible(ENABLED::getBooleanValue).build();
    public static final ConfigBoolean HIDE_WHEN_EMPTY = bool("progressHudHideWhenEmpty").defaultValue(true)
            .setVisible(ENABLED::getBooleanValue).build();
}
