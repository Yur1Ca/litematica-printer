package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.GuideRepairRegressionTest.Fixture;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTasks;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RepeaterBlock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.util.List;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.GuideRepairRegressionTest.POS;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS;
import static org.junit.jupiter.api.Assertions.*;

class ToolClickRegressionTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void aWrongAxisLogCannotStartOrContinueAnAutoStripTask() throws Exception {
        boolean old = Configs.Print.STRIP_LOGS.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.STRIP_LOGS.setBooleanValue(true);
            var goal = Blocks.STRIPPED_OAK_LOG.defaultBlockState().setValue(AXIS, Direction.Axis.X);
            var wrong = Blocks.OAK_LOG.defaultBlockState().setValue(AXIS, Direction.Axis.Z);
            assertNull(PrintTasks.tryCreate(f.context(goal, wrong), () -> 0, block -> Blocks.OAK_LOG));

            var empty = f.context(goal, Blocks.AIR.defaultBlockState());
            var task = PrintTasks.tryCreate(empty, () -> 0, block -> Blocks.OAK_LOG);
            assertNotNull(task);
            var placed = task.buildAction(empty);
            placed.actionHandle().onSuccess(empty, placed.action());
            f.level.blocks.put(POS, wrong);
            assertFalse(task.shouldKeep(f.level, f.schematic));
        } finally {
            Configs.Print.STRIP_LOGS.setBooleanValue(old);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyToolConversionsSneakWithABlockingOffhand(boolean shield) throws Exception {
        boolean old = Configs.Print.STRIP_LOGS.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.STRIP_LOGS.setBooleanValue(true);
            f.client.player.getInventory().setItem(40, new ItemStack(shield ? Items.SHIELD : Items.STICK));
            var log = f.context(Blocks.STRIPPED_OAK_LOG.defaultBlockState(), Blocks.OAK_LOG.defaultBlockState());
            var task = PrintTasks.tryCreate(log, () -> 0, block -> Blocks.OAK_LOG);
            assertNotNull(task);
            assertQueuedShift(f, task.buildAction(log).action(), shield);
            for (var goal : List.of(Blocks.FARMLAND, Blocks.DIRT_PATH)) {
                var soil = f.context(goal.defaultBlockState(), Blocks.DIRT.defaultBlockState());
                assertQueuedShift(f, f.guides.buildAction(soil).orElseThrow(), shield);
            }
            var repeater = Blocks.REPEATER.defaultBlockState();
            var adjust = f.context(repeater.cycle(RepeaterBlock.DELAY), repeater);
            assertQueuedShift(f, f.guides.buildAction(adjust).orElseThrow(), false);
        } finally {
            Configs.Print.STRIP_LOGS.setBooleanValue(old);
        }
    }

    @Test void blockingDependsOnTheComponentEvenForNonstandardItems() throws Exception {
        try (var f = new Fixture()) {
            var shield = new ItemStack(Items.SHIELD);
            var stick = new ItemStack(Items.STICK);
            stick.set(DataComponents.BLOCKS_ATTACKS, shield.remove(DataComponents.BLOCKS_ATTACKS));
            var soil = f.context(Blocks.FARMLAND.defaultBlockState(), Blocks.DIRT.defaultBlockState());
            f.client.player.getInventory().setItem(40, stick);
            assertQueuedShift(f, f.guides.buildAction(soil).orElseThrow(), true);
            f.client.player.getInventory().setItem(40, shield);
            assertQueuedShift(f, f.guides.buildAction(soil).orElseThrow(), false);
        }
    }

    @Test void onlyExplicitShiftReachesTheClickQueue() throws Exception {
        try (var f = new Fixture()) {
            assertQueuedShift(f, new ClickAction(), false);
            assertQueuedShift(f, new ClickAction().setShift(), true);
        }
    }

    private static void assertQueuedShift(Fixture f, Action action, boolean expected) {
        assertInstanceOf(ClickAction.class, action);
        assertEquals(expected ? Boolean.TRUE : null, action.getShift());
        var port = (ActionPort) Proxy.newProxyInstance(ActionPort.class.getClassLoader(),
                new Class<?>[]{ActionPort.class}, (proxy, method, args) -> {
                    assertEquals("queueClick", method.getName());
                    assertEquals(expected, args[3]);
                    return true;
                });
        assertTrue(action.queueAction(port, POS, Direction.UP, !expected, f.client.player, null));
    }
}
