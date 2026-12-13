package me.aleksilassila.litematica.printer.config;

import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import me.aleksilassila.litematica.printer.config.builder.*;

public class ConfigBuilders {
    public static ColorConfigBuilder color(String key) { return new ColorConfigBuilder(key); }
    public static BooleanHotkeyConfigBuilder booleanHotkey(String translateKey) {
        return new BooleanHotkeyConfigBuilder(translateKey);
    }

    protected static ConfigBoolean toggle(String key, boolean defaultValue) {
        return bool(key).defaultValue(defaultValue).build();
    }

    protected static ConfigBoolean toggleWhen(String key, ConfigBoolean enabled) {
        return bool(key).defaultValue(false).setVisible(enabled::getBooleanValue).build();
    }

    public static BooleanConfigBuilder bool(String translateKey) {
        return new BooleanConfigBuilder(translateKey);
    }

    public static HotkeyConfigBuilder hotkey(String translateKey) {
        return new HotkeyConfigBuilder(translateKey);
    }

    protected static ConfigInteger boundedInt(String key, int defaultValue, int min, int max) {
        return integer(key).defaultValue(defaultValue).range(min, max).build();
    }

    public static IntegerConfigBuilder integer(String translateKey) {
        return new IntegerConfigBuilder(translateKey);
    }

    public static StringListConfigBuilder stringList(String translateKey) {
        return new StringListConfigBuilder(translateKey);
    }

    public static OptionListConfigBuilder optionList(String translateKey) {
        return new OptionListConfigBuilder(translateKey);
    }
}
