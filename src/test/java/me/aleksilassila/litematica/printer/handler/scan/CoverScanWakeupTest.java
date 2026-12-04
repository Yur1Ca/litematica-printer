//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEventBus;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.handlers.CoverHandler;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoverScanWakeupTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void changedHeadroomOrSupportWakesTheSelectedSpawnCell(boolean ceiling) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var instance = Minecraft.class.getDeclaredField("instance");
        instance.setAccessible(true);
        var previousClient = instance.get(null);
        var mode = Configs.Core.WORK_MODE.getOptionListValue();
        var feature = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        boolean enabled = Configs.Core.WORK_SWITCH.getBooleanValue();
        try (var world = new ScanIntegrationFixture(0)) {
            var unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            var unsafe = (sun.misc.Unsafe) unsafeField.get(null);
            var client = (Minecraft) unsafe.allocateInstance(Minecraft.class);
            client.level = world.level;
            instance.set(null, client);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.COVER);
            Configs.Core.WORK_SWITCH.setBooleanValue(true);

            var runtime = (PrinterRuntime) unsafe.allocateInstance(PrinterRuntime.class);
            var scanner = world.engine();
            setRuntimeField(runtime, "events", new RuntimeEventBus());
            setRuntimeField(runtime, "scanEngine", scanner);
            var cover = new CoverHandler(runtime);
            Method isTarget = CoverHandler.class.getDeclaredMethod("isCoverTarget", BlockPos.class);
            isTarget.setAccessible(true);
            Predicate<BlockPos> matches = pos -> {
                try {
                    return (boolean) isTarget.invoke(cover, pos);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            };
            var target = new BlockPos(5, 15, 5);
            var changed = ceiling ? target.above() : target.below();
            var scope = List.of(new PrinterBox(target));
            if (ceiling) {
                world.level.world.put(target.below(), Blocks.STONE.defaultBlockState());
                world.level.world.put(changed, Blocks.STONE.defaultBlockState());
            }
            world.tick(100);
            assertEquals(List.of(), ScanIntegrationFixture.drain(scanner.iterable(CoverHandler.NAME, scope,
                    world.level, null, null, 0, ScanIntent.CUSTOM, matches)));

            world.level.world.put(changed, (ceiling ? Blocks.AIR : Blocks.STONE).defaultBlockState());
            scanner.invalidate(changed);
            runtime.events().publish(new RuntimeEvent.BlockUpdated(changed.getX(), changed.getY(), changed.getZ()));
            assertTrue(matches.test(target));

            world.tick(101);
            assertEquals(List.of(target), ScanIntegrationFixture.drain(scanner.iterable(CoverHandler.NAME, scope,
                    world.level, null, null, 0, ScanIntent.CUSTOM, matches)));
        } finally {
            Configs.Core.WORK_SWITCH.setBooleanValue(enabled);
            Configs.Core.WORK_MODE.setOptionListValue(mode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(feature);
            instance.set(null, previousClient);
        }
    }

    private static void setRuntimeField(PrinterRuntime runtime, String name, Object value) throws Exception {
        var field = PrinterRuntime.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(runtime, value);
    }
}
//#endif
