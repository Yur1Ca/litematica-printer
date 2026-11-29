//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerQueryFixture.box;

class QuickShulkerTargetSelectionTest {
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    @Test void laterConfiguredEmptyHotbarWinsBeforeClearingAnOccupiedSlot() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1,2");
            f.inventory(0, new ItemStack(Items.DIRT));
            f.extract();
            assertEquals(List.of(1), f.clickedHotbar);
            assertEquals(List.of(0), f.clickedSource, "Extract directly instead of clearing hotbar first");
        }
    }

    @Test void occupiedConfiguredSlotStillUsesAnEmptyMainInventorySlot() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            f.inventory(0, new ItemStack(Items.DIRT));
            f.extract();
            assertEquals(List.of(0), f.clickedHotbar);
            assertEquals(List.of(27), f.clickedSource);
        }
    }

    @Test void fullInventoryCanExchangeOrdinaryMaterialWithTheSourceBox() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIRT, 64));
            f.slot(35, box(new ItemStack(Items.STONE)));
            f.query(List.of(Items.STONE), false);
            assertEquals(List.of(35), f.attempts);
            f.extract();
            assertEquals(List.of(0), f.clickedSource);
            assertEquals(List.of(0), f.clickedHotbar);
        }
    }

    @Test void unconfiguredEmptyHotbarCannotOpenUntilConfigurationChanges() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, box(new ItemStack(Items.DIRT, 64)));
            f.slot(35, box(new ItemStack(Items.STONE)));
            f.inventory(1, ItemStack.EMPTY);
            f.query(List.of(Items.STONE), false);
            assertTrue(f.attempts.isEmpty());
            f.configuredSlots("1,2");
            f.query(List.of(Items.STONE), false);
            assertEquals(List.of(35), f.attempts);
        }
    }

    @Test void fullInventoryKeepsNeededMaterialAndSelectsAnotherConfiguredHotbar() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1,2");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIRT, 64));
            f.inventory(0, new ItemStack(Items.PISTON, 16));
            f.needed.add(Items.PISTON);
            f.extract();
            assertEquals(List.of(0), f.clickedSource);
            assertEquals(List.of(1), f.clickedHotbar);
        }
    }

    @Test void soleConfiguredHotbarCanKeepItsWorkingStackInTheMainInventory() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIRT, 64));
            f.inventory(0, new ItemStack(Items.PISTON, 16));
            f.inventory(9, new ItemStack(Items.DIAMOND_PICKAXE));
            f.needed.add(Items.PISTON);
            f.extract();
            // First SWAP parks the piston in main slot 10 (menu position 28), leaving the tool alone.
            assertEquals(List.of(28), f.clickedSource);
            assertEquals(List.of(0), f.clickedHotbar);
        }
    }

    @Test void singleLooseStackIsPreservedWhenAnotherPlainBlockHasSpareStacks() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIRT, 64));
            f.inventory(0, new ItemStack(Items.GRANITE, 16));
            f.extract();
            assertEquals(List.of(27), f.clickedSource, "Use a spare dirt stack before displacing the only granite");
        }
    }

    @Test void abundantWorkingMaterialStillAllowsTheNextDistinctMaterial() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.PISTON, 16));
            f.needed.add(Items.PISTON);
            f.extract();
            assertEquals(List.of(0), f.clickedSource, "Other piston stacks cover the complete preflight");
        }
    }

    @Test void twoSinglePistonsCannotBeExchangedWhenBothAreRequired() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, box(new ItemStack(Items.DIRT)));
            f.inventory(0, new ItemStack(Items.PISTON));
            f.inventory(15, new ItemStack(Items.PISTON));
            f.needed.add(Items.PISTON);
            f.extract();
            assertTrue(f.clickedSource.isEmpty());
        }
    }

    @Test void noSafeRoomSkipsOpeningInsteadOfTradingAwayTheWorkingMaterial() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            for (int i = 0; i < 36; i++) f.inventory(i, box(new ItemStack(Items.DIRT, 64)));
            f.inventory(0, new ItemStack(Items.PISTON, 16));
            f.slot(35, box(new ItemStack(Items.STONE)));
            f.needed.add(Items.PISTON);
            f.query(List.of(Items.STONE), false);
            assertTrue(f.attempts.isEmpty());
        }
    }

    @Test void protectedToolAndSourceBoxNeverBecomeDestinations() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            boolean old = fi.dy.masa.litematica.config.Configs.Generic.PICK_BLOCK_AVOID_TOOLS.getBooleanValue();
            try {
                fi.dy.masa.litematica.config.Configs.Generic.PICK_BLOCK_AVOID_TOOLS.setBooleanValue(true);
                f.configuredSlots("1,2");
                f.inventory(0, new ItemStack(Items.DIAMOND_PICKAXE));
                f.inventory(1, box(new ItemStack(Items.STONE)));
                f.query(List.of(Items.STONE), false);
                assertTrue(f.attempts.isEmpty());
            } finally {
                fi.dy.masa.litematica.config.Configs.Generic.PICK_BLOCK_AVOID_TOOLS.setBooleanValue(old);
            }
        }
    }

    @Test void sourceHotbarSlotStaysProtectedEvenWhenOpeningTemporarilyEmptiesIt() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("2");
            f.inventory(1, ItemStack.EMPTY);
            f.extract(37);
            assertTrue(f.clickedHotbar.isEmpty());
            assertTrue(f.player.closed);
        }
    }

    @Test void extractionRechecksTargetsChangedAfterTheOpeningAttempt() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            f.configuredSlots("1");
            f.slot(35, box(new ItemStack(Items.STONE)));
            f.query(List.of(Items.STONE), false);
            assertEquals(List.of(35), f.attempts);
            for (int i = 0; i < 36; i++) f.inventory(i, new ItemStack(Items.DIRT, 64));
            f.slot(35, box(new ItemStack(Items.STONE)));
            f.extract();
            assertEquals(List.of(0), f.clickedSource);
            assertEquals(List.of(0), f.clickedHotbar);
        }
    }

    @Test void warehouseTriggerIsSkippedInBothTheBoxLookupAndOpenMenu() throws Exception {
        try (var f = new QuickShulkerQueryFixture(false)) {
            ItemStack trigger = new ItemStack(Items.CRAFTING_TABLE);
            trigger.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Void Warehouse"));
            f.slot(35, box(trigger));
            f.query(List.of(Items.CRAFTING_TABLE), false);
            assertTrue(f.attempts.isEmpty());
            f.extract(35, Items.CRAFTING_TABLE, trigger, new ItemStack(Items.CRAFTING_TABLE));
            assertEquals(List.of(1), f.clickedSource);
        }
    }
}
//#endif
