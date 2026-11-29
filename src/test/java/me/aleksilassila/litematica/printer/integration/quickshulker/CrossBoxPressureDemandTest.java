//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.FeatureModuleSet;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.get;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;
import static org.junit.jupiter.api.Assertions.*;

class CrossBoxPressureDemandTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    static class MovingPrint extends PrintHandler {
        Set<Item> local;
        MovingPrint() { super(null); }
        @Override public Set<Item> movingReturnDemand(Item requested) {
            assertSame(Items.DIORITE, requested);
            return local;
        }
        @Override public boolean needsMaterial(Item item) { return item == Items.PISTON; }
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
