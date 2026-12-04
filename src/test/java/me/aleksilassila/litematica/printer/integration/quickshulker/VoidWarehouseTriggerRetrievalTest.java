//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Material selection skips the warehouse trigger and uses a usable crafting table. */
class VoidWarehouseTriggerRetrievalTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    private static ItemStack trigger(String name) {
        var stack = new ItemStack(Items.CRAFTING_TABLE);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        return stack;
    }

    private static MaterialRequest request(MaterialRequest.Source source, int count) {
        return MaterialRequest.single(72, Items.CRAFTING_TABLE, count, source);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void materialSelectionRejectsTheTriggerAndCanSelectAPlainTable(boolean matching) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var warehouse = trigger("虚空仓库");
            f.player.inventory.setItem(0, warehouse);

            assertFalse(selectTable(f, matching));
            assertTrue(f.traffic.isEmpty(), "A trigger already in hand must not authorize material use");
            if (matching) {
                assertTrue(f.requests.isEmpty(), "A stack predicate alone does not issue ordinary restock requests");
            } else {
                assertEquals(1, f.requests.size());
                assertEquals(MaterialRequest.Source.PRINT, f.requests.getFirst().source());
                assertFalse(f.requests.getFirst().acceptsStack(warehouse));
            }

            f.player.inventory.setItem(3, new ItemStack(Items.CRAFTING_TABLE));
            assertTrue(selectTable(f, matching), "An ordinary table must still be selected for building");
            assertEquals(3, f.player.inventory.getSelectedSlot());
            assertEquals(List.of("select:3"), f.traffic);
            assertSame(warehouse, f.player.inventory.getItem(0));
        }
    }

    private static boolean selectTable(MaterialSelectionFixture f, boolean matching) throws Exception {
        return matching
                ? f.matching(stack -> stack.is(Items.CRAFTING_TABLE), new ItemStack(Items.CRAFTING_TABLE), -1)
                : f.items(new Item[]{Items.CRAFTING_TABLE}, -1);
    }

    @Test void defaultInventoryLookupExcludesTheTriggerButCountsPlainTables() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(9, trigger("虚空仓库"));
            assertFalse(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE));
            f.player.inventory.setItem(10, new ItemStack(Items.CRAFTING_TABLE));
            assertTrue(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE));
        }
    }

    @Test void componentPredicateCountsMatchingItemsAcrossSlots() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var namedTrigger = trigger("虚空仓库");
            var printing = request(MaterialRequest.Source.PRINT, 2);
            f.player.inventory.setItem(9, namedTrigger);
            f.player.inventory.setItem(10, namedTrigger.copy());

            assertFalse(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE,
                    printing::acceptsStack));
            assertFalse(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE,
                    printing::acceptsStack, printing.minimumCount()));
            assertTrue(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE,
                    stack -> ItemStack.isSameItemSameComponents(stack, namedTrigger), 2), "Count matching triggers across slots");
            f.player.inventory.setItem(10, ItemStack.EMPTY);
            assertFalse(InventoryUtils.playerHasItemInInventory(f.player, Items.CRAFTING_TABLE,
                    stack -> ItemStack.isSameItemSameComponents(stack, namedTrigger), 2), "Keep the requested quantity requirement");
        }
    }
}
//#endif
