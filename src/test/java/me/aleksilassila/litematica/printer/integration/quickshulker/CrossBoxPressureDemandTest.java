//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.FeatureModuleSet;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.get;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;
import static org.junit.jupiter.api.Assertions.*;

class CrossBoxPressureDemandTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    static class MovingPrint extends PrintHandler {
        Set<Item> local;
        Item needed;
        MovingPrint() { super(null); }
        @Override public Set<Item> movingReturnDemand(Item requested) {
            assertTrue(requested == Items.DIORITE || requested == Items.LEVER);
            return local;
        }
        @Override public boolean needsMaterial(Item item) { return item == Items.PISTON || item == needed; }
    }

    enum LeverCase { ONLY_REMAINDER, BOTH_NEEDED, SAFE_GLASS, REQUEST_CANCELLED, REPLACED_TOKEN, PRIMARY_NOW_NEEDED }

    @ParameterizedTest @EnumSource(LeverCase.class)
    void fullPackMakesOneSlotForALeverAndKeepsOptionalNearbyRemainders(LeverCase scenario) throws Exception {
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var working = Configs.Core.WORK_MODE.getOptionListValue();
        try (var f = new OrderedStorageMenuReuseTest.Fixture()) {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            var print = allocate(MovingPrint.class);
            boolean safeGlass = scenario == LeverCase.SAFE_GLASS;
            boolean extraRemainder = safeGlass || scenario == LeverCase.BOTH_NEEDED;
            print.local = safeGlass ? Set.of(Items.LEVER, Items.CRYING_OBSIDIAN)
                    : Set.of(Items.LEVER, Items.CRYING_OBSIDIAN, Items.GLASS);
            var modules = allocate(FeatureModuleSet.class);
            set(modules, FeatureModuleSet.class, "print", print);
            set(f.runtime, PrinterRuntime.class, "modules", modules);
            f.storage.reset();
            var contents = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            contents.set(4, new ItemStack(Items.CRYING_OBSIDIAN, 5));
            if (extraRemainder) contents.set(18, new ItemStack(Items.GLASS, 7));
            f.borrow(contents, 4, 10, 2);
            if (extraRemainder) {
                contents.set(4, ItemStack.EMPTY);
                f.borrow(contents, 18, 10, 3);
            }
            var levers = new ItemStack(Items.LEVER, 16);
            for (int i = 0; i < 36; i++) {
                if (f.player.inventory.getItem(i).isEmpty()) f.player.inventory.setItem(i, new ItemStack(Items.SHULKER_BOX));
            }
            f.player.inventory.setItem(13, QuickShulkerQueryFixture.box(levers));
            f.level.tick = 100;
            var requests = (QuickShulkerRequestController) get(f.adapter, QuickShulkerAdapter.class, "requests");
            var request = MaterialRequest.single(1L, Items.LEVER, 1, MaterialRequest.Source.PRINT);
            requests.requestItems(request);
            assertEquals(0, OrderedStoragePolicy.countEmptyInventorySlots(f.player));
            assertTrue(f.storage.tryRestoreForBlockedPrintWithdrawal(), "One old tracked stack can make room for the lever");
            if (scenario == LeverCase.REQUEST_CANCELLED) requests.stopProductionForReturns();
            if (scenario == LeverCase.REPLACED_TOKEN) requests.requestItems(MaterialRequest.single(2L, Items.LEVER, 1, MaterialRequest.Source.PRINT));
            if (scenario == LeverCase.PRIMARY_NOW_NEEDED) print.needed = Items.CRYING_OBSIDIAN;
            f.acceptReturnMenu();
            if (scenario == LeverCase.REQUEST_CANCELLED || scenario == LeverCase.REPLACED_TOKEN || scenario == LeverCase.PRIMARY_NOW_NEEDED) {
                assertTrue(f.player.closed);
                assertEquals(1, f.connection.packets.size(), "Only the box open was sent");
                assertEquals(5, f.player.inventory.getItem(2).getCount());
                assertEquals(1, f.tracked().size());
                return;
            }
            int source = safeGlass ? 18 : 4;
            int hand = safeGlass ? 3 : 2;
            var receipt = f.swapResult(source, hand);
            f.opened.initializeContents(f.opened.getStateId() + 1, receipt, ItemStack.EMPTY);
            assertTrue(f.storage.onInventoryContent(f.opened.containerId, receipt, ItemStack.EMPTY));
            assertTrue(f.player.closed);
            assertEquals(safeGlass ? 7 : 5, f.opened.getSlot(source).getItem().getCount());
            assertEquals(1, OrderedStoragePolicy.countEmptyInventorySlots(f.player));
            if (safeGlass) assertTrue(ItemStack.matches(new ItemStack(Items.CRYING_OBSIDIAN, 5), f.player.inventory.getItem(2)));
            else if (extraRemainder) assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 7), f.player.inventory.getItem(3)));
            try (var query = new QuickShulkerQueryFixture(false)) {
                query.configuredSlots(Integer.toString(hand + 1));
                for (int i = 0; i < 36; i++) query.inventory(i, f.player.inventory.getItem(i).copy());
                query.openSucceeds = true;
                assertTrue(query.query(request));
                assertEquals(List.of(13), query.attempts);
                assertTrue(query.receiveContents(Items.LEVER, List.of(levers)));
                assertEquals(List.of(0), query.clickedSource);
                assertEquals(List.of(hand), query.clickedHotbar);
            }
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(working);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fullPrinterKeepsNearbyPersonalMaterialInItsHotbarOrBackpack(boolean parkInBackpack) throws Exception {
        var previousRuntime = RuntimeAccess.currentOrNull();
        try (var f = new QuickShulkerQueryFixture(false)) {
            var print = allocate(MovingPrint.class);
            var modules = allocate(FeatureModuleSet.class);
            var runtime = allocate(PrinterRuntime.class);
            set(modules, FeatureModuleSet.class, "print", print);
            set(runtime, PrinterRuntime.class, "modules", modules);
            RuntimeAccess.install(runtime);

            f.configuredSlots(parkInBackpack ? "1" : "1,2");
            for (int slot = 0; slot < 36; slot++) f.inventory(slot, QuickShulkerQueryFixture.box(new ItemStack(Items.DIRT)));
            var stock = new ItemStack(Items.DIORITE, 19);
            f.slot(35, QuickShulkerQueryFixture.box(stock));
            f.inventory(0, new ItemStack(parkInBackpack ? Items.PISTON : Items.OBSERVER, 8));
            if (parkInBackpack) {
                f.inventory(9, new ItemStack(Items.OBSERVER, 8));
                f.inventory(10, new ItemStack(Items.GRANITE, 8));
                f.needed.add(Items.PISTON);
            } else {
                f.inventory(1, new ItemStack(Items.GRANITE, 8));
            }
            print.local = Set.of(Items.DIORITE);
            f.openSucceeds = true;
            assertTrue(f.query(MaterialRequest.single(1L, Items.DIORITE, 1, MaterialRequest.Source.PRINT)));
            assertEquals(List.of(35), f.attempts);

            print.local = Set.of(Items.DIORITE, Items.OBSERVER);
            assertTrue(f.receiveContents(Items.DIORITE, List.of(stock)));
            assertEquals(List.of(parkInBackpack ? 28 : 0), f.clickedSource);
            assertEquals(List.of(parkInBackpack ? 0 : 1), f.clickedHotbar);
        } finally {
            set(null, RuntimeAccess.class, "current", previousRuntime);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void newlyBorrowedStackInAnotherBoxIsRecheckedWhenItsReturnMenuArrives(boolean neededAgain) throws Exception {
        var previousMode = Configs.Core.WORK_MODE.getOptionListValue();
        var previousType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try (var f = new OrderedStorageMenuReuseTest.Fixture()) {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            var print = allocate(MovingPrint.class);
            var modules = allocate(FeatureModuleSet.class);
            set(modules, FeatureModuleSet.class, "print", print);
            set(f.runtime, PrinterRuntime.class, "modules", modules);
            f.storage.reset();
            f.player.containerMenu = f.player.inventoryMenu;
            var before = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            before.set(4, new ItemStack(Items.PISTON, 32));
            f.borrow(before, 4, 10, 2);
            f.player.inventory.setItem(13, QuickShulkerQueryFixture.box(new ItemStack(Items.DIORITE, 19)));
            for (int i = 0; i < 36; i++) {
                if (f.player.inventory.getItem(i).isEmpty()) f.player.inventory.setItem(i, new ItemStack(Items.DIRT));
            }
            var requests = (QuickShulkerRequestController) get(f.adapter, QuickShulkerAdapter.class, "requests");
            requests.requestItem(Items.DIORITE);
            f.level.tick = 2;
            assertFalse(f.storage.tryRestoreForBlockedPrintWithdrawal(), "Stationary or incomplete demand keeps recent-use protection");
            print.local = Set.of(Items.DIORITE);
            assertTrue(f.storage.tryRestoreForBlockedPrintWithdrawal());
            assertEquals(10, f.click(0).slotNum());
            if (neededAgain) print.local = Set.of(Items.DIORITE, Items.PISTON);
            f.acceptReturnMenu();
            if (neededAgain) {
                assertEquals(1, f.connection.packets.size(), "The open does not authorize a return once the material is needed");
                assertTrue(f.player.closed);
                assertEquals(32, f.player.inventory.getItem(2).getCount());
                assertEquals(1, f.tracked().size());
            } else {
                assertEquals(2, f.connection.packets.size());
                assertEquals(4, f.click(1).slotNum());
                assertEquals(2, f.click(1).buttonNum());
            }
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(previousMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousType);
        }
    }
}
//#endif
