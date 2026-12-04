//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import java.util.EnumSet;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.inventory.PlayerInventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.TakeItOutAdapter;
import me.aleksilassila.litematica.printer.integration.voidwarehouse.VoidWarehouseRestockAdapter;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.PotDecorations;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerQueryFixture.box;

class QuickShulkerQueryTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void delayedPrintRechecksItsTargetBeforeOpening(boolean stillReachable) throws Exception {
        var quick = me.aleksilassila.litematica.printer.config.Configs.Placement.QUICK_SHULKER;
        boolean previous = quick.getBooleanValue();
        try (var f = new QuickShulkerQueryFixture(true, true)) {
            quick.setBooleanValue(true);
            f.slot(10, box(new ItemStack(Items.GLASS, 64)));
            f.openSucceeds = true;
            var request = MaterialRequest.single(77, Items.GLASS, 1, MaterialRequest.Source.PRINT);
            assertTrue(f.request(request, 1));
            assertTrue(f.attempts.isEmpty());
            var type = f.controller.getClass();
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            type.getMethod("guardUnopenedPrint", MaterialRequest.class, java.util.function.BooleanSupplier.class)
                    .invoke(f.controller, request, (java.util.function.BooleanSupplier) () -> {
                        calls.incrementAndGet();
                        return stillReachable;
                    });
            assertEquals(stillReachable, f.request(request, 0));
            assertEquals(1, calls.get());
            assertEquals(stillReachable ? List.of(10) : List.of(), f.attempts);
            assertEquals(!stillReachable, type.getMethod("expiredPrint", long.class).invoke(f.controller, 77L));
            if (!stillReachable) {
                assertTrue(f.request(MaterialRequest.single(78, Items.GLASS, 1, MaterialRequest.Source.PRINT), 0));
                assertEquals(List.of(10), f.attempts, "A fresh attempt may open the same box on return");
            }
        } finally {
            quick.setBooleanValue(previous);
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"0,false,false,false", "0,true,false,true", "1,true,false,false",
            "2,true,false,false", "4,true,false,false", "5,true,false,false", "8,true,false,false", "0,true,true,false"})
    void printingReturnsOnlyForRealStockWithoutAUsableDestination(int mainSpace, boolean stock,
                                                                   boolean spare, boolean expectReturn) throws Exception {
        var work = me.aleksilassila.litematica.printer.config.Configs.Core.WORK_SWITCH;
        var quick = me.aleksilassila.litematica.printer.config.Configs.Placement.QUICK_SHULKER;
        var orderly = me.aleksilassila.litematica.printer.config.Configs.Placement.STORE_ORDERLY;
        boolean oldWork = work.getBooleanValue(), oldQuick = quick.getBooleanValue(), oldOrderly = orderly.getBooleanValue();
        try (var f = new QuickShulkerQueryFixture(true, true)) {
            work.setBooleanValue(true);
            quick.setBooleanValue(true);
            orderly.setBooleanValue(true);
            f.configuredSlots("1");
            for (int slot = 9; slot < 36; slot++) f.inventory(slot, new ItemStack(Items.DIAMOND_PICKAXE));
            for (int i = 0; i < mainSpace; i++) f.inventory(35 - i, ItemStack.EMPTY);
            f.inventory(0, new ItemStack(spare ? Items.STONE : Items.PISTON));
            f.needed.add(Items.PISTON);
            if (stock) f.slot(10, box(new ItemStack(Items.GLASS, 64)));
            f.openSucceeds = true;
            var request = new MaterialRequest(77, List.of(Items.GLASS), Items.GLASS, 1, MaterialRequest.Source.PRINT);
            assertEquals(stock, f.request(request, 0));
            assertEquals(expectReturn ? 1 : 0, f.pressureRequests);
            assertEquals(stock && !expectReturn ? List.of(10) : List.of(), f.attempts);
            assertTrue(f.player.inventory.getItem(1).isEmpty(), "A disabled hotbar slot stays untouched");
        } finally {
            work.setBooleanValue(oldWork);
            quick.setBooleanValue(oldQuick);
            orderly.setBooleanValue(oldOrderly);
        }
    }
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    @Test void cooldownDoesNotBlockMissingMaterialsButStillDefersOpeningAvailableOnes() throws Exception {
        var quickShulker = me.aleksilassila.litematica.printer.config.Configs.Placement.QUICK_SHULKER;
        var orderly = me.aleksilassila.litematica.printer.config.Configs.Placement.STORE_ORDERLY;
        boolean oldQuickShulker = quickShulker.getBooleanValue();
        boolean oldOrderly = orderly.getBooleanValue();
        try (var f = new QuickShulkerQueryFixture(true)) {
            quickShulker.setBooleanValue(true);
            orderly.setBooleanValue(false);
            f.slot(9, box(new ItemStack(Items.STONE)));
            assertFalse(f.request(List.of(Items.DIRT), 5), "Missing material must not hold the printer during cooldown");
            assertTrue(f.request(List.of(Items.STONE), 5), "Available material must still respect opening cooldown");
            assertTrue(f.attempts.isEmpty(), "Neither request may invoke the optional mod during cooldown");
        } finally {
            quickShulker.setBooleanValue(oldQuickShulker);
            orderly.setBooleanValue(oldOrderly);
        }
    }

    @Test void missingCandidatesDecodeEachCarriedBoxAtMostOncePerQuery() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            f.slot(9, box(new ItemStack(Items.STONE)));
            f.slot(10, box(new ItemStack(Items.STONE)));
            f.slot(11, box(new ItemStack(Items.STONE)));
            assertFalse(f.query(List.of(Items.DIRT, Items.GLASS, Items.DIAMOND), false));
            assertEquals(3, f.decodes, "Changing the requested item does not change the same carried box contents");
            assertTrue(f.attempts.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {64, 10})
    void firstMatchingBoxSuppliesItsWholeNinthSlotAfterOneDecode(int count) throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var contents = new java.util.ArrayList<>(java.util.Collections.nCopies(9, ItemStack.EMPTY));
            contents.set(8, new ItemStack(Items.STONE, count));
            f.slot(9, box(contents.toArray(ItemStack[]::new)));
            for (int slot = 10; slot <= 12; slot++) f.slot(slot, box(new ItemStack(Items.STONE, 32)));
            f.openSucceeds = true;

            assertTrue(f.query(List.of(Items.STONE), false));
            assertEquals(List.of(9), f.attempts);
            assertEquals(1, f.decodes);
            assertTrue(f.receiveContents(Items.STONE, contents));
            assertEquals(List.of(8), f.clickedSource);
            int hotbar = f.clickedHotbar.getFirst();
            var menu = f.player.containerMenu;
            menu.clicked(8, hotbar, net.minecraft.world.inventory.ContainerInput.SWAP, f.player);
            assertTrue(menu.getSlot(8).getItem().isEmpty());
            assertEquals(count, f.player.inventory.getItem(hotbar).getCount());
        }
    }

    @Test void plainPickSkipsTheNamedStackInTheFirstSlot() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var plain = new ItemStack(Items.WHITE_BANNER, 10);
            var named = plain.copy();
            named.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("keep"));
            var contents = new java.util.ArrayList<>(java.util.Collections.nCopies(9, ItemStack.EMPTY));
            contents.set(0, named);
            contents.set(8, plain);
            f.slot(9, box(contents.toArray(ItemStack[]::new)));
            f.openSucceeds = true;
            assertTrue(f.query(MaterialRequest.pick(1, plain)));
            assertTrue(f.receiveContents(Items.WHITE_BANNER, contents));
            assertEquals(List.of(8), f.clickedSource);
        }
    }

    @Test void compactSnapshotStillChecksTrailingEmptySlotsBeforeWithdrawing() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            f.slot(9, box(new ItemStack(Items.STONE, 10)));
            f.openSucceeds = true;
            assertTrue(f.query(List.of(Items.STONE), false));
            assertFalse(f.receiveContents(Items.STONE, List.of(new ItemStack(Items.STONE, 10), new ItemStack(Items.DIRT))));
            assertTrue(f.clickedSource.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void decoratedPickSkipsOtherVariantsInTheInventoryAndBox(boolean banner) throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var wanted = new ItemStack(banner ? Items.WHITE_BANNER : Items.DECORATED_POT);
            var wrong = wanted.copy();
            if (banner) {
                var pattern = net.minecraft.core.Holder.direct(new BannerPattern(
                        net.minecraft.resources.Identifier.withDefaultNamespace("stripe_top"), "stripe_top"));
                wanted.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(List.of(
                        new BannerPatternLayers.Layer(pattern, net.minecraft.world.item.DyeColor.BLUE))));
                wrong.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(List.of(
                        new BannerPatternLayers.Layer(pattern, net.minecraft.world.item.DyeColor.RED))));
            } else {
                wanted.set(DataComponents.POT_DECORATIONS, new PotDecorations(
                        Items.ANGLER_POTTERY_SHERD, Items.BRICK, Items.BRICK, Items.BRICK));
                wrong.set(DataComponents.POT_DECORATIONS, new PotDecorations(
                        Items.BRICK, Items.ANGLER_POTTERY_SHERD, Items.BRICK, Items.BRICK));
            }
            var pick = MaterialRequest.pick(1, wanted);
            var inventory = new PlayerInventoryProvider(f.client);
            assertTrue(inventory.supports(pick));
            assertFalse(new VoidWarehouseRestockAdapter(null).supports(pick));
            assertFalse(new TakeItOutAdapter().supports(pick));
            assertTrue(new QuickShulkerAdapter(null).supports(pick));
            f.inventory(20, wrong);
            assertEquals(MaterialReservation.State.UNAVAILABLE, inventory.request(pick).state());
            f.inventory(21, wanted.copy());
            assertEquals(MaterialReservation.State.AVAILABLE, inventory.request(pick).state());
            f.inventory(21, ItemStack.EMPTY);

            f.slot(9, box(wrong));
            f.slot(10, box(wrong, wanted));
            f.openSucceeds = true;
            assertTrue(f.query(pick));
            assertEquals(List.of(10), f.attempts);
            assertTrue(f.receiveContents(wanted.getItem(), List.of(wrong, wanted)));
            assertEquals(List.of(1), f.clickedSource);
            var menu = f.player.containerMenu;
            int hotbar = f.clickedHotbar.getFirst();
            menu.clicked(1, hotbar, net.minecraft.world.inventory.ContainerInput.SWAP, f.player);
            assertTrue(ItemStack.isSameItemSameComponents(wanted, f.player.inventory.getItem(hotbar)));
            assertTrue(ItemStack.isSameItemSameComponents(wrong, menu.getSlot(0).getItem()));
        }
    }

    @Test void openerChangingTheBoxCannotReplaceTheSnapshotUsedForConfirmation() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var carried = box(new ItemStack(Items.STONE, 10));
            f.slot(9, carried);
            f.openSucceeds = true;
            f.onOpen = () -> carried.set(DataComponents.CONTAINER,
                    ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE, 9))));
            assertTrue(f.query(List.of(Items.STONE), false));
            assertFalse(f.receiveContents(Items.STONE, List.of(new ItemStack(Items.STONE, 9))));
            assertTrue(f.clickedSource.isEmpty());
        }
    }

    @Test void candidatePriorityPrecedesSlotPriorityAndFailedOpenDoesNotStopFallback() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            f.slot(9, box(new ItemStack(Items.DIRT)));
            f.slot(10, box(new ItemStack(Items.STONE)));
            f.slot(11, box(new ItemStack(Items.STONE), new ItemStack(Items.DIRT)));
            assertFalse(f.query(List.of(Items.STONE, Items.DIRT), false));
            assertEquals(List.of(10, 11, 9, 11), f.attempts);
        }
    }

    @Test void filledNestedBoxesAndNonSingleOuterStacksCannotSatisfyAnEmptyBoxRequest() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            f.slot(9, box(box(new ItemStack(Items.STONE))));
            f.slot(10, box(new ItemStack(Items.SHULKER_BOX)));
            var invalid = box(new ItemStack(Items.SHULKER_BOX)); invalid.setCount(2); f.slot(11, invalid);
            assertFalse(f.query(List.of(Items.SHULKER_BOX), true));
            assertEquals(List.of(10), f.attempts);
        }
    }

    @Test void aLaterQueryReadsMutatedComponentsAndTheCurrentInventory() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var carried = box(new ItemStack(Items.STONE)); f.slot(9, carried);
            f.query(List.of(Items.DIRT, Items.GLASS), false);
            assertTrue(f.attempts.isEmpty());
            carried.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIRT))));
            f.query(List.of(Items.DIRT), false);
            assertEquals(List.of(9), f.attempts);
            f.slot(9, ItemStack.EMPTY); f.slot(12, box(new ItemStack(Items.GLASS)));
            f.attempts.clear(); f.query(List.of(Items.GLASS), false);
            assertEquals(List.of(12), f.attempts);
        }
    }

    @Test void anOptionalModOpenAttemptInvalidatesEarlierReadContents() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var carried = box(new ItemStack(Items.STONE)); f.slot(9, carried);
            f.onOpen = () -> carried.set(DataComponents.CONTAINER,
                    ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIRT))));
            f.query(List.of(Items.STONE, Items.DIRT), false);
            assertEquals(List.of(9, 9), f.attempts, "A failed third-party open can have changed stack components");
        }
    }

    @Test void aThrowingOptionalModCannotLeaveStaleContentsForTheNextCandidate() throws Exception {
        try (var f = new QuickShulkerQueryFixture(true)) {
            var carried = box(new ItemStack(Items.STONE)); f.slot(9, carried);
            f.onOpen = () -> {
                carried.set(DataComponents.CONTAINER,
                        ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIRT))));
                throw new IllegalStateException("Optional mod failed after changing box contents");
            };
            assertFalse(f.query(List.of(Items.STONE, Items.DIRT), false));
            assertEquals(List.of(9, 9), f.attempts,
                    "An exception must not hide the newly available next candidate");
        }
    }
}
//#endif
