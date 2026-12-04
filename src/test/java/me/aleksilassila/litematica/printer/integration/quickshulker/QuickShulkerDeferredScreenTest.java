//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.config.Configs;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;
import static org.junit.jupiter.api.Assertions.*;

class QuickShulkerDeferredScreenTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    static class Client extends Minecraft {
        Client() { super(null); }
        @Override public void setScreen(Screen screen) {
            try {
                var guard = new me.aleksilassila.litematica.printer.mixin.MixinContainerScreenGuard() { };
                var method = guard.getClass().getSuperclass().getDeclaredMethod("suppressAutomatedQuickShulkerScreen",
                        Screen.class, org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class);
                method.setAccessible(true);
                var callback = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("setScreen", true);
                method.invoke(guard, screen, callback);
                if (!callback.isCancelled()) this.screen = screen;
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }
    }

    static class Level extends QuickShulkerPacketContractTest.AuditLevel {
        @Override public long getGameTime() { return 0; }
    }

    static class Fixture implements AutoCloseable {
        final Object oldClient = get(null, Minecraft.class, "instance");
        final Object oldRuntime = get(null, RuntimeAccess.class, "current");
        final Minecraft client = allocate(Client.class);
        final OrderedStorageDrainTest.Player player = allocate(OrderedStorageDrainTest.Player.class);
        final Connection connection = allocate(Connection.class);
        final PrinterRuntime runtime = allocate(PrinterRuntime.class);
        final ActionBroker broker = new ActionBroker(runtime, new ActionManager());
        final ChestMenu menu;
        final boolean oldWork = Configs.Core.WORK_SWITCH.getBooleanValue();
        final boolean oldQuick = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        final QuickShulkerRequestController requests;
        final QuickShulkerContainerSession session;
        final ContainerScreen screen = allocate(ContainerScreen.class);

        Fixture(boolean orderly) throws Exception {
            player.auditLevel = allocate(Level.class);
            player.inventory = new Inventory(player, new EntityEquipment());
            set(player, Player.class, "abilities", new Abilities());
            set(player, Player.class, "inventoryMenu", new InventoryMenu(player.inventory, true, player));
            connection.packets = new ArrayList<>();
            set(player, net.minecraft.client.player.LocalPlayer.class, "connection", connection);
            menu = ChestMenu.threeRows(7, player.inventory, new SimpleContainer(27));
            menu.slots.get(0).set(new ItemStack(Items.STONE, 64));
            player.containerMenu = menu;
            client.player = player;
            client.level = player.auditLevel;
            client.gameMode = allocate(OrderedStorageDrainTest.GameMode.class);
            set(client, Minecraft.class, "gui", allocate(Gui.class));
            set(client, Minecraft.class, "gameThread", Thread.currentThread());
            set(client, BlockableEventLoop.class, "pendingRunnables", new ConcurrentLinkedQueue<>());
            set(null, Minecraft.class, "instance", client);
            set(runtime, PrinterRuntime.class, "epoch", RuntimeEpoch.INITIAL);
            set(runtime, PrinterRuntime.class, "actionBroker", broker);
            var adapter = new QuickShulkerAdapter(broker);
            set(runtime, PrinterRuntime.class, "quickShulkerAdapter", adapter);
            RuntimeAccess.install(runtime);

            requests = (QuickShulkerRequestController) get(adapter, QuickShulkerAdapter.class, "requests");
            session = (QuickShulkerContainerSession) get(requests, QuickShulkerRequestController.class, "containerSession");
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            set(screen, AbstractContainerScreen.class, "menu", menu);
            var box = QuickShulkerQueryFixture.box(new ItemStack(Items.STONE, 64));
            session.begin(box, true);
            if (orderly) {
                @SuppressWarnings("unchecked")
                var restore = (RestoreSession<OrderedStorageEntry>) get(requests.orderedStorage(),
                        OrderedStorageController.class, "restoreSession");
                restore.schedule(new OrderedStorageEntry(new ItemStack(Items.STONE), box, 0, 10, 2, 0));
                restore.beginContainerWait(40);
            } else {
                set(requests, QuickShulkerRequestController.class, "isOpenHandler", true);
                set(requests, QuickShulkerRequestController.class, "openHandlerTimeout", 1);
            }
            requests.onContainerOpen(7, MenuType.GENERIC_9x3);
        }
        List<ItemStack> snapshot(AbstractContainerMenu target) {
            return target.slots.stream().map(slot -> slot.getItem().copy()).toList();
        }

        @Override public void close() throws Exception {
            Configs.Core.WORK_SWITCH.setBooleanValue(oldWork);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuick);
            set(null, Minecraft.class, "instance", oldClient);
            set(null, RuntimeAccess.class, "current", oldRuntime);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void matchingExtractionAndReturnStayHiddenAcrossTheFirstRenderFrame(boolean orderly) throws Exception {
        try (var f = new Fixture(orderly)) {
            f.client.setScreen(f.screen);
            assertNull(f.client.screen);
            assertFalse(f.session.owns(7));
            assertFalse(f.requests.shouldSuppressContainerScreen(7));
            assertTrue(f.requests.confirmContainer(7, f.snapshot(f.menu), ItemStack.EMPTY));
            assertNull(f.client.screen);
            assertTrue(f.session.owns(7));
            assertTrue(f.requests.shouldSuppressContainerScreen(7));
        }
    }

    @Test void aServerCorrectionReturnsTheOwnedScreenWithItsCarriedStack() throws Exception {
        try (var f = new Fixture(false)) {
            f.client.setScreen(f.screen);
            assertTrue(f.requests.confirmContainer(7, f.snapshot(f.menu), ItemStack.EMPTY));
            assertNull(f.client.screen);
            var correction = new ItemStack(Items.DIAMOND_PICKAXE);
            f.menu.setCarried(correction);
            f.requests.resetRuntime();
            assertSame(f.screen, f.client.screen);
            assertSame(correction, f.menu.getCarried());
            assertFalse(f.player.closed);
            assertTrue(f.connection.packets.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"differentContents", "timeout", "cancel"})
    void returnsTheExactDeferredScreenWhenTheOpenIsUnconfirmed(String reason) throws Exception {
        try (var f = new Fixture(false)) {
            f.client.setScreen(f.screen);
            assertNull(f.client.screen);
            switch (reason) {
                case "differentContents" -> {
                    var contents = new java.util.ArrayList<>(f.snapshot(f.menu));
                    contents.set(0, ItemStack.EMPTY);
                    assertFalse(f.requests.confirmContainer(7, contents, ItemStack.EMPTY));
                }
                case "timeout" -> f.requests.tick();
                case "cancel" -> f.requests.resetRuntime();
            }
            assertSame(f.screen, f.client.screen);
            assertFalse(f.player.closed);
            assertTrue(f.connection.packets.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"scope", "connection", "replacementMenu", "otherScreen"})
    void doesNotReviveAnObsoleteScreen(String change) throws Exception {
        try (var f = new Fixture(false)) {
            f.client.setScreen(f.screen);
            assertNull(f.client.screen);
            switch (change) {
                case "scope" -> f.requests.discardForClientScopeChange();
                case "connection" -> set(f.player, net.minecraft.client.player.LocalPlayer.class, "connection", allocate(Connection.class));
                case "replacementMenu" -> f.player.containerMenu = ChestMenu.threeRows(7, f.player.inventory);
                case "otherScreen" -> {
                    f.client.setScreen(allocate(PauseScreen.class));
                    f.client.setScreen(null);
                }
            }
            f.requests.resetRuntime();
            assertNull(f.client.screen);
            assertFalse(f.player.closed);
        }
    }

    @Test void aDifferentTypeOrMenuInstanceShowsNormally() throws Exception {
        try (var f = new Fixture(false)) {
            f.requests.onContainerOpen(7, MenuType.ANVIL);
            f.client.setScreen(f.screen);
            assertSame(f.screen, f.client.screen);
            f.client.setScreen(null);
            f.requests.onContainerOpen(7, MenuType.GENERIC_9x3);
            f.player.containerMenu = ChestMenu.threeRows(7, f.player.inventory);
            f.client.setScreen(f.screen);
            assertSame(f.screen, f.client.screen);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"menu", "manual", "connection", "confirmedMenu"})
    void matchingContentsDoNotAuthorizeAReplacedCandidate(String change) throws Exception {
        try (var f = new Fixture(false)) {
            f.client.setScreen(f.screen);
            var contents = f.snapshot(f.menu);
            if (change.equals("confirmedMenu")) assertTrue(f.requests.confirmContainer(7, contents, ItemStack.EMPTY));
            switch (change) {
                case "menu", "confirmedMenu" -> f.player.containerMenu = ChestMenu.threeRows(7, f.player.inventory);
                case "manual" -> f.client.setScreen(allocate(PauseScreen.class));
                case "connection" -> set(f.player, net.minecraft.client.player.LocalPlayer.class, "connection", allocate(Connection.class));
            }
            assertFalse(f.requests.confirmContainer(7, contents, ItemStack.EMPTY));
            f.requests.resetRuntime();
            assertFalse(f.player.closed);
            assertTrue(f.connection.packets.isEmpty());
        }
    }

    @Test void screensOpenNormallyWhileTheRuntimeIsAbsentOrInitializing() throws Exception {
        try (var f = new Fixture(false)) {
            set(null, me.aleksilassila.litematica.printer.runtime.RuntimeAccess.class, "current", null);
            f.client.setScreen(f.screen);
            assertSame(f.screen, f.client.screen);
            set(null, me.aleksilassila.litematica.printer.runtime.RuntimeAccess.class, "current",
                    allocate(me.aleksilassila.litematica.printer.runtime.PrinterRuntime.class));
            var pause = allocate(PauseScreen.class);
            f.client.setScreen(pause);
            assertSame(pause, f.client.screen);
            f.client.setScreen(f.screen);
            assertSame(f.screen, f.client.screen);
        }
    }

    @Test void orderlyTimeoutDoesNotCloseAnUnconfirmedMenuReusingAnEarlierId() throws Exception {
        boolean oldOrderly = Configs.Placement.STORE_ORDERLY.getBooleanValue();
        try (var f = new Fixture(true)) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
            f.requests.setExternalRequestAllowed(true);
            // The server may reuse an ID saved by a previous confirmed return.
            set(f.requests.orderedStorage(), OrderedStorageController.class, "automatedContainerId", 7);
            f.client.setScreen(f.screen);
            assertNull(f.client.screen);
            for (int tick = 0; tick < 40; tick++) f.requests.tick();
            assertFalse(f.player.closed);
            assertSame(f.screen, f.client.screen);
            assertTrue(f.connection.packets.isEmpty());
        } finally {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(oldOrderly);
        }
    }
}
//#endif
