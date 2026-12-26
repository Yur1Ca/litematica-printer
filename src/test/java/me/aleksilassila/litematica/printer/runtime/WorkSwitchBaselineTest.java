//#if MC == 260100
package me.aleksilassila.litematica.printer.runtime;

import fi.dy.masa.malilib.config.options.ConfigBase;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.hotkeys.KeybindMulti;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import me.aleksilassila.litematica.printer.InitHandler;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockEngine;
import me.aleksilassila.litematica.printer.testsupport.UnsafeTestAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkSwitchBaselineTest {
    @BeforeAll static void bootstrap() { ConnectionDisconnectTest.bootstrap(); }

    @Test void hiddenCycleKeyLeavesMultiModeAlone() {
        var key = (KeybindMulti) Configs.Hotkeys.SWITCH_PRINTER_MODE.getKeybind();
        var mode = Configs.Core.WORK_MODE.getOptionListValue();
        var type = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.BEDROCK);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.MULTI);
            assertFalse(key.getCallback().onKeyAction(KeyAction.PRESS, key));
            assertSame(PrintModeType.BEDROCK, Configs.Core.WORK_MODE_TYPE.getOptionListValue());

            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            assertTrue(key.getCallback().onKeyAction(KeyAction.PRESS, key));
            assertSame(PrintModeType.PRINTER, Configs.Core.WORK_MODE_TYPE.getOptionListValue());
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(mode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(type);
        }
    }

    @Test void closeAllDisablesEveryMultiModeAndResetsOnce() throws Exception {
        try (var f = new ConnectionDisconnectTest.Fixture()) {
            var saved = snapshotCallbacks();
            var switches = List.of(Configs.Core.PRINT, Configs.Core.MINE, Configs.Core.FILL,
                    Configs.Core.FLUID, Configs.Core.COVER, Configs.Hotkeys.BEDROCK);
            var previous = switches.stream().map(s -> s.getBooleanValue()).toList();
            var mode = Configs.Core.WORK_MODE.getOptionListValue();
            var type = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
            var key = (KeybindMulti) Configs.Hotkeys.CLOSE_ALL_MODE.getKeybind();
            var pressed = ConnectionDisconnectTest.get(key, KeybindMulti.class, "pressed");
            try {
                ConnectionDisconnectTest.set(f.client, Minecraft.class, "gui", UnsafeTestAccess.allocate(Gui.class));
                ConnectionDisconnectTest.set(f.runtime, PrinterRuntime.class, "hudStats", new HudStatsManager(f.client, () -> 0));
                ConnectionDisconnectTest.set(f.runtime, PrinterRuntime.class, "bedrockEngine",
                        new BedrockEngine(f.client, null, () -> 0, null));
                Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.MULTI);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.BEDROCK);
                switches.forEach(s -> s.setBooleanValue(true));
                registerCallbacks();
                ConnectionDisconnectTest.set(key, KeybindMulti.class, "pressed", true);
                assertTrue(key.getCallback().onKeyAction(KeyAction.PRESS, key));
                switches.forEach(s -> assertFalse(s.getBooleanValue(), s.getName()));
                assertFalse(Configs.Core.WORK_SWITCH.getBooleanValue());
                assertSame(PrintModeType.PRINTER, Configs.Core.WORK_MODE_TYPE.getOptionListValue());
                assertEquals(1, f.resets.get());
            } finally {
                for (var callback : saved) callback.field().set(callback.target(), callback.value());
                ConnectionDisconnectTest.set(key, KeybindMulti.class, "pressed", pressed);
                Configs.Core.WORK_MODE.setOptionListValue(mode);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(type);
                for (int i = 0; i < switches.size(); i++) switches.get(i).setBooleanValue(previous.get(i));
            }
        }
    }

    private static void registerCallbacks() throws Exception {
        // Register the actual callbacks, without config file or renderer initialization.
        var initialize = InitHandler.class.getDeclaredMethod("initConfigCallback");
        initialize.setAccessible(true);
        initialize.invoke(new InitHandler());
    }

    @Test void actualTotalSwitchCallbackResetsTheScopeAndFlushesDiagnostics() throws Exception {
        try (var f = new ConnectionDisconnectTest.Fixture()) {
            var saved = snapshotCallbacks();
            try {
                registerCallbacks();
                var lines = new ArrayList<String>();
                var timing = new RuntimeTiming(true, () -> 1_000_000);
                f.scope.register(new RuntimeDiagnostics(timing, lines::add, 100));
                timing.finish("print", RuntimeTiming.Stage.MODULE_TICK, 0);

                Configs.Core.WORK_SWITCH.setBooleanValue(false);

                assertEquals(1, f.resets.get(), "Total switch off retains the existing global scope reset");
                assertEquals(RuntimeEpoch.INITIAL.next(), f.runtime.epoch());
                assertEquals(1, lines.size());
                assertTrue(lines.get(0).contains("epoch=0 ticks=0 reason=epoch_end"));
                assertTrue(lines.get(0).contains("print/MODULE_TICK"));
                assertTrue(timing.snapshot().samples().isEmpty());

                Configs.Core.WORK_SWITCH.setBooleanValue(true);
                assertEquals(1, f.resets.get(), "Enabling is not a scope reset");
                Configs.Core.WORK_SWITCH.setBooleanValue(false);
                assertEquals(2, f.resets.get());
                assertEquals(RuntimeEpoch.INITIAL.next().next(), f.runtime.epoch());
                assertEquals(2, lines.size());
                assertFalse(lines.get(1).contains("print/MODULE_TICK"));
            } finally {
                // Restore callbacks before Fixture restores config values and the previous runtime.
                for (var callback : saved) callback.field().set(callback.target(), callback.value());
            }
        }
    }

    private static List<SavedCallback> snapshotCallbacks() throws Exception {
        var saved = new ArrayList<SavedCallback>();
        var configCallback = ConfigBase.class.getDeclaredField("callback");
        configCallback.setAccessible(true);
        for (var group : Configs.class.getDeclaredClasses()) {
            for (var field : group.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) && ConfigBase.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    Object config = field.get(null);
                    saved.add(new SavedCallback(config, configCallback, configCallback.get(config)));
                }
            }
        }
        var keyCallback = KeybindMulti.class.getDeclaredField("callback");
        keyCallback.setAccessible(true);
        Object key = Configs.Hotkeys.CLOSE_ALL_MODE.getKeybind();
        saved.add(new SavedCallback(key, keyCallback, keyCallback.get(key)));
        return saved;
    }

    private record SavedCallback(Object target, Field field, Object value) { }
}
//#endif
