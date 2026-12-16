//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import java.util.function.Consumer;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.integration.inventory.*;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PrintReserveRestockTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void perStackReserveSkipsProtectedStacksAndResumesAfterRestock(boolean matching) throws Exception {
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        boolean enabled = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        int count = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        try (var f = new MaterialSelectionFixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            Item[] carpet = {Items.RED_CARPET};
            for (int slot : List.of(0, 1, 2)) f.player.inventory.setItem(slot, new ItemStack(Items.RED_CARPET));
            var held = f.player.getMainHandItem();
            assertEquals(0, f.surplus(held, null, 1));
            assertEquals(Integer.MAX_VALUE, f.surplus(held, null, -1));
            assertFalse(f.items(carpet, 1));
            assertTrue(f.traffic.isEmpty());
            assertNull(f.requests.getFirst().findAvailableItem(f.player));

            var replenished = new ItemStack(Items.RED_CARPET, 64);
            f.player.inventory.setItem(2, replenished);
            assertSame(Items.RED_CARPET, f.requests.getFirst().findAvailableItem(f.player));
            assertTrue(matching ? f.matching(stack -> stack.is(Items.RED_CARPET), replenished, 1) : f.items(carpet, 1));
            assertEquals(List.of("select:2"), f.traffic);
            assertEquals(63, f.surplus(f.player.getMainHandItem(), null, 1));
            replenished.shrink(63);
            assertEquals(0, f.surplus(f.player.getMainHandItem(), null, 1));
            for (int slot : List.of(0, 1, 2)) assertEquals(1, f.player.inventory.getItem(slot).getCount());
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(false);
            assertEquals(2, f.surplus(held, null, 1));
        } finally {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(old);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(count);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(enabled);
        }
    }

    @Test void perStackRestockRequiresOneUsableBoxSlot() throws Exception {
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        boolean enabled = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        int count = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        try (var f = new QuickShulkerQueryFixture(false)) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            var source = new Source();
            var requests = new MaterialRequestCoordinator(List.of(source));
            var stock = new CarriedShulkerStock();
            Item[] stone = {Items.STONE};
            f.inventory(0, new ItemStack(Items.STONE));
            f.inventory(34, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE), new ItemStack(Items.STONE)));
            requests.requestFromCarriedBox(Items.STONE, f.player);
            assertNull(stock.find(f.player, stone, 1, null));
            f.query(source.request);
            assertTrue(f.attempts.isEmpty());
            f.inventory(35, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE, 2)));
            assertSame(Items.STONE, stock.find(f.player, stone, 1, null));
            f.query(source.request);
            assertEquals(List.of(35), f.attempts);
        } finally {
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(count);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(old);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(enabled);
        }
    }

    static class Source implements InventoryProvider {
        MaterialRequest request;
        int starts;
        @Override public String id() { return "carried-test-source"; }
        @Override public boolean supportsCarriedBoxFallback() { return true; }
        @Override public MaterialReservation request(MaterialRequest request) {
            starts++;
            this.request = request;
            return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
        }
        @Override public MaterialReservation status(MaterialRequest request) {
            Item available = request.findAvailableItem(net.minecraft.client.Minecraft.getInstance().player);
            return available == null ? new MaterialReservation(request.token(), MaterialReservation.State.PENDING)
                    : MaterialReservation.available(request, available);
        }
    }

    @Test @SuppressWarnings("unchecked")
    void actualPrintShortageDoesNotFinishOnTheLastReservedStone() throws Exception {
        boolean old = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        try (var f = new MaterialSelectionFixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Item[] stone = {Items.STONE};
            f.player.inventory.setItem(0, new ItemStack(Items.STONE));
            f.player.inventory.setItem(10, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE, 64)));
            var box = new Source();
            var coordinator = new MaterialRequestCoordinator(List.of(new PlayerInventoryProvider(f.client), box));
            var printer = new PrintPlacementExecutor(null, null, null, null, null, null, null, coordinator,
                    new FluidContainment());
            var field = PrintPlacementExecutor.class.getDeclaredField("onMissingItems");
            field.setAccessible(true);
            var callback = (Consumer<Item[]>) field.get(printer);
            Class<?>[] signature = {LocalPlayer.class, Item[].class, int.class, MaterialRequest.Source.class, Consumer.class, boolean.class};
            for (int pass = 0; pass < 3; pass++) {
                printer.beginIteration();
                assertEquals(false, f.invoke("switchToItems", signature, f.player, stone, 1, MaterialRequest.Source.PRINT, callback, true));
                coordinator.tick();
                assertEquals(1, box.starts);
                assertTrue(coordinator.isBusy());
            }
            assertEquals(2, box.request.minimumCount());
            f.player.inventory.setItem(0, new ItemStack(Items.STONE, 2));
            coordinator.tick();
            assertFalse(coordinator.isBusy());
            assertEquals(true, f.invoke("switchToItems", signature, f.player, stone, 1, MaterialRequest.Source.PRINT, callback, true));
        } finally {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(old);
        }
    }

    @Test void alternativeNeedsOnlyOneDeliveryOfItsOwnType() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var box = new Source();
            var requests = new MaterialRequestCoordinator(List.of(box));
            var candidates = List.of(Items.STONE, Items.DIRT, Items.DIAMOND_PICKAXE);
            f.player.inventory.setItem(0, new ItemStack(Items.STONE, 64));
            f.player.inventory.setItem(9, new ItemStack(Items.DIRT, 2));
            f.player.inventory.setItem(Inventory.SLOT_OFFHAND, new ItemStack(Items.DIRT, 64));
            requests.requestMissingPrint(candidates, false, f.player);
            assertEquals(65, box.request.minimumCount());
            assertNull(box.request.findAvailableItem(f.player));
            f.player.inventory.setItem(36, new ItemStack(Items.DIAMOND_PICKAXE));
            assertNull(box.request.findAvailableItem(f.player), "Equipment slots cannot satisfy a print withdrawal");
            f.player.inventory.setItem(9, new ItemStack(Items.DIRT, 3));
            assertSame(Items.DIRT, box.request.findAvailableItem(f.player));
            f.player.inventory.setItem(9, ItemStack.EMPTY);
            f.player.inventory.setItem(Inventory.SLOT_OFFHAND, new ItemStack(Items.DIAMOND_PICKAXE));
            assertSame(Items.DIAMOND_PICKAXE, box.request.findAvailableItem(f.player));
        }
    }

    @Test void selectionWithoutAPrintExecutorKeepsReserveAndOtherRequestSourcesSeparate() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            Item[] stone = {Items.STONE};
            f.player.inventory.setItem(0, new ItemStack(Items.STONE));
            assertFalse(f.items(stone, 1));
            assertTrue(f.requests.getFirst().isReservedPrint());
            assertEquals(2, f.requests.getFirst().minimumCount());
            f.installRequests(f.requests);
            assertFalse(f.items(stone, 1, MaterialRequest.Source.FILL));
            assertFalse(f.requests.getLast().isReservedPrint());
            assertEquals(1, f.requests.getLast().minimumCount());
            assertTrue(f.items(stone, -1));
            assertEquals(2, f.requests.size());
        }
    }

    @Test void perStackModeSkipsProtectedStacksAndResumesOnConsumableDelivery() throws Exception {
        boolean oldReserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        boolean oldMode = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        int oldCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        try (var f = new MaterialSelectionFixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            f.player.inventory.setItem(0, new ItemStack(Items.STONE, 1));
            f.player.inventory.setItem(1, new ItemStack(Items.STONE, 1));
            f.player.inventory.setItem(3, new ItemStack(Items.STONE, 64));
            assertEquals(0, f.surplus(f.player.inventory.getItem(0), null, 1));
            assertEquals(63, f.surplus(f.player.inventory.getItem(3), null, 1));
            assertTrue(f.items(new Item[]{Items.STONE}, 1));
            assertEquals(64, f.player.getMainHandItem().getCount());
            f.player.inventory.setItem(3, new ItemStack(Items.STONE, 1));
            assertFalse(f.items(new Item[]{Items.STONE}, 1));
            var request = f.requests.getLast();
            assertTrue(request.isReservedPrint());
            assertEquals(1, request.stackReserve());
            assertNull(request.findAvailableItem(f.player));
            f.player.inventory.setItem(3, new ItemStack(Items.STONE, 2));
            assertSame(Items.STONE, request.findAvailableItem(f.player));
            assertTrue(f.items(new Item[]{Items.STONE}, 1));
        } finally {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(oldReserve);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(oldMode);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(oldCount);
        }
    }

    @Test void noSupplierDoesNotReclassifyTheReservedStockAsAvailable() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var requests = new MaterialRequestCoordinator(List.of(new PlayerInventoryProvider(f.client)));
            f.player.inventory.setItem(0, new ItemStack(Items.STONE));
            assertEquals(MaterialReservation.State.UNAVAILABLE,
                    requests.requestMissingPrint(List.of(Items.STONE), false, f.player).state());
            assertFalse(requests.isBusy());
            assertEquals(1, f.player.getMainHandItem().getCount());
        }
    }

    @Test void filledBoxesCannotConfirmAnEmptyBoxWithdrawal() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var box = new Source();
            var requests = new MaterialRequestCoordinator(List.of(box));
            f.player.inventory.setItem(0, new ItemStack(Items.SHULKER_BOX));
            requests.requestMissingPrint(List.of(Items.SHULKER_BOX), true, f.player);
            f.player.inventory.setItem(10, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE)));
            assertNull(box.request.findAvailableItem(f.player));
            f.player.inventory.setItem(11, new ItemStack(Items.SHULKER_BOX));
            assertSame(Items.SHULKER_BOX, box.request.findAvailableItem(f.player));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void carriedBoxFallbackNeverExchangesTheReservedStackBackIntoTheBox(boolean allowParking) throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            var source = new Source();
            var requests = new MaterialRequestCoordinator(List.of(source));
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIAMOND_PICKAXE));
            f.inventory(0, new ItemStack(Items.STONE, 64));
            if (allowParking) f.inventory(9, ItemStack.EMPTY);
            f.inventory(35, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE, 64)));
            requests.requestFromCarriedBox(Items.STONE, f.player);
            assertEquals(65, source.request.minimumCount());
            f.query(source.request);
            f.extract();
            assertEquals(allowParking ? List.of(27) : List.of(), f.clickedSource);
        }
    }
}
//#endif
