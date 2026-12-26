//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.MixinChunkRendererSchematicVbo;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Characterizes the public material entry points before narrowing their execution dependencies. */
class MaterialSelectorBaselineTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    @Test void onlyStandaloneSourcesRenderForTheirBucketOrEnabledIce() throws Exception {
        var visible = MixinChunkRendererSchematicVbo.class.getDeclaredMethod("litematicaPrinter$isAvailable",
                BlockState.class, InventoryAvailabilityTracker.class);
        visible.setAccessible(true);
        boolean render = Configs.Core.RENDER_ONLY_HOLDING_ITEMS.getBooleanValue();
        boolean ice = Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        try (var f = new MaterialSelectionFixture();
             var schematic = new MineSelectionRefreshTest.HeadlessSchematicBinding()) {
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            var inventory = new InventoryAvailabilityTracker();
            var water = Blocks.WATER.defaultBlockState();
            var lava = Blocks.LAVA.defaultBlockState();
            var slab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
            f.inventory.setItem(0, new ItemStack(Items.WATER_BUCKET));
            inventory.tick(f.player);
            assertTrue((boolean) visible.invoke(null, water, inventory));
            assertFalse((boolean) visible.invoke(null, water.setValue(LiquidBlock.LEVEL, 1), inventory));
            assertFalse((boolean) visible.invoke(null, lava, inventory));
            assertFalse((boolean) visible.invoke(null, slab, inventory));

            f.inventory.setItem(0, new ItemStack(Items.LAVA_BUCKET));
            f.inventory.setItem(1, new ItemStack(Items.ICE));
            f.inventory.setItem(2, new ItemStack(Items.OAK_SLAB));
            inventory.tick(f.player);
            assertTrue((boolean) visible.invoke(null, lava, inventory));
            assertTrue((boolean) visible.invoke(null, slab, inventory));
            assertFalse((boolean) visible.invoke(null, water, inventory));
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            assertTrue((boolean) visible.invoke(null, water, inventory));
        } finally {
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(render);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(ice);
        }
    }

    @Test void missingHudReusesLooseInventoryButExcludesBoxContentsAndRechecksComponents() throws Exception {
        boolean work = Configs.Core.WORK_SWITCH.getBooleanValue();
        boolean hud = Configs.Core.MISSING_MATERIAL_HUD.getBooleanValue();
        boolean render = Configs.Core.RENDER_ONLY_HOLDING_ITEMS.getBooleanValue();
        try (var f = new MaterialSelectionFixture();
             var schematic = new MineSelectionRefreshTest.HeadlessSchematicBinding()) {
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Core.MISSING_MATERIAL_HUD.setBooleanValue(true);
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(true);
            var inventory = new InventoryAvailabilityTracker();
            var missing = new MissingMaterialTracker();
            f.inventory.setItem(14, filledBox());
            f.inventory.setItem(40, new ItemStack(Items.STONE));
            f.inventory.setItem(39, new ItemStack(Items.IRON_HELMET));
            for (Item item : List.of(Items.STONE, Items.IRON_HELMET, Items.DIAMOND, Items.DIRT)) {
                missing.recordMissing(new Item[]{item}, null, null, 0);
            }
            inventory.tick(f.player);
            assertTrue(inventory.isAvailable(Items.DIAMOND));
            f.inventory.backpackReads = 0;
            missing.tick(f.player, 1, inventory::hasInventoryItem);
            assertEquals(0, f.inventory.backpackReads);
            assertEquals(List.of(Items.DIAMOND, Items.DIRT),
                    missing.snapshot().stream().map(e -> e.iconStack().getItem()).toList());
            long revision = inventory.availabilityRevision();
            inventory.tick(f.player);
            assertEquals(revision, inventory.availabilityRevision());

            missing.recordMissing(new Item[]{Items.SHULKER_BOX},
                    stack -> stack.is(Items.SHULKER_BOX) && !stack.has(DataComponents.CONTAINER), null, 1);
            missing.tick(f.player, 2, inventory::hasInventoryItem);
            assertEquals(3, missing.snapshot().size());
            f.inventory.getItem(14).remove(DataComponents.CONTAINER);
            inventory.tick(f.player);
            assertFalse(inventory.isAvailable(Items.DIAMOND));
            missing.tick(f.player, 3, inventory::hasInventoryItem);
            assertEquals(2, missing.snapshot().size());
            f.inventory.setItem(16, new ItemStack(Items.DIRT));
            long gain = inventory.gainRevision();
            inventory.tick(f.player);
            assertTrue(inventory.gainedSince(new Item[]{Items.DIRT}, gain));
            assertFalse(inventory.gainedSince(new Item[]{Items.STONE}, gain));
            missing.tick(f.player, 4, inventory::hasInventoryItem);
            assertEquals(1, missing.snapshot().size());
            assertTrue(missing.snapshot().getFirst().iconStack().is(Items.DIAMOND));
            f.inventory.setItem(16, ItemStack.EMPTY);
            inventory.tick(f.player);
            assertFalse(inventory.hasInventoryItem(Items.DIRT));
            inventory.reset();
            assertFalse(inventory.hasInventoryItem(Items.IRON_HELMET));
        } finally {
            Configs.Core.WORK_SWITCH.setBooleanValue(work);
            Configs.Core.MISSING_MATERIAL_HUD.setBooleanValue(hud);
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(render);
        }
    }

    @Test void heldLaterCandidateWinsWithoutSelectingTheEarlierCandidate() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(0, new ItemStack(Items.DIRT, 8));
            f.player.inventory.setItem(1, new ItemStack(Items.STONE, 8));
            assertTrue(f.items(new Item[]{Items.STONE, Items.DIRT}, -1));
            assertEquals(0, f.player.inventory.getSelectedSlot());
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void candidateOrderPrecedesSlotOrderAndFirstMatchingSlotWins() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(1, new ItemStack(Items.DIRT, 64));
            f.player.inventory.setItem(7, new ItemStack(Items.STONE, 3));
            f.player.inventory.setItem(8, new ItemStack(Items.STONE, 64));
            assertTrue(f.items(new Item[]{Items.STONE, Items.DIRT}, -1));
            assertEquals(List.of("select:7"), f.traffic);
            assertEquals(7, f.player.inventory.getSelectedSlot());
            assertEquals(3, f.player.getMainHandItem().getCount());
            assertFalse(f.guard.isWaiting(), "A hotbar selection does not acquire the backpack confirmation barrier");
        }
    }

    @Test void backpackSwapWaitsAcrossTheTickBoundaryEvenWhenTheStackArrivesImmediately() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(10, new ItemStack(Items.STONE, 3));
            f.player.inventory.setItem(11, new ItemStack(Items.STONE, 64));
            assertFalse(f.items(new Item[]{Items.STONE}, -1));
            assertEquals(List.of("select:2", "swap:10:2"), f.traffic);
            assertTrue(f.guard.isWaiting());
            f.player.inventory.setItem(2, f.player.inventory.removeItemNoUpdate(10));
            assertFalse(f.items(new Item[]{Items.STONE}, -1));
            assertFalse(f.matching(stack -> stack.is(Items.STONE), new ItemStack(Items.STONE), -1));
            assertTrue(f.requests.isEmpty());
            assertEquals(List.of("select:2", "swap:10:2"), f.traffic);
            f.tick++;
            assertTrue(f.items(new Item[]{Items.STONE}, -1));
            assertEquals(List.of("select:2", "swap:10:2"), f.traffic);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void ordinaryPrintUsesTheBackpackStackImmediatelyOnlyWhenVanillaSwappedBothSlots(boolean predicted) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            ((MaterialSelectionFixture.GameMode) f.client.gameMode).predictSwap = predicted;
            f.player.inventory.setItem(10, new ItemStack(Items.STONE, 3));
            assertEquals(predicted, f.invoke("switchToItems",
                    new Class<?>[]{LocalPlayer.class, Item[].class, int.class, MaterialRequest.Source.class,
                            java.util.function.Consumer.class, boolean.class},
                    f.player, new Item[]{Items.STONE}, 1, MaterialRequest.Source.PRINT, null, true));
            assertEquals(!predicted, f.guard.isWaiting());
            assertEquals(List.of("select:2", "swap:10:2"), f.traffic);
            assertEquals(predicted ? 3 : 0, f.player.getMainHandItem().getCount());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void failedFirstInventoryWriteDoesNotTryAnotherStackOrRequestMore(boolean matching) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(10, new ItemStack(Items.STONE, 3));
            f.player.inventory.setItem(11, new ItemStack(Items.STONE, 64));
            f.client.gameMode = null;
            assertFalse(matching ? f.matching(stack -> stack.is(Items.STONE), new ItemStack(Items.STONE), -1)
                    : f.items(new Item[]{Items.STONE}, -1));
            assertEquals(List.of("select:2"), f.traffic);
            assertTrue(f.requests.isEmpty());
            assertFalse(f.guard.isWaiting());
        }
    }

    @Test void reserveCountsAllMainInventoryStacksButExcludesOffhandAndAllowsOnlySurplus() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var held = new ItemStack(Items.STONE, 1);
            f.player.inventory.setItem(0, held);
            f.player.inventory.setItem(10, new ItemStack(Items.STONE, 3));
            f.player.inventory.setItem(40, new ItemStack(Items.STONE, 64));
            assertEquals(0, f.surplus(held, null, 4));
            assertFalse(f.items(new Item[]{Items.STONE}, 4));
            assertEquals(1, f.requests.size());
            f.player.inventory.setItem(35, new ItemStack(Items.STONE, 1));
            assertEquals(1, f.surplus(held, null, 4));
            assertTrue(f.items(new Item[]{Items.STONE}, 4));
            assertTrue(f.traffic.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void provenSurplusInTheSelectedStackDoesNotScanTheBackpack(boolean matching) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.inventory.setItem(0, new ItemStack(Items.STONE, 16));
            var fallback = new ItemStack(Items.STONE);
            f.inventory.backpackReads = 0;

            assertTrue(matching ? f.matching(stack -> stack.is(Items.STONE), fallback, 1)
                    : f.items(new Item[]{Items.STONE}, 1));
            assertEquals(0, f.inventory.backpackReads);
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void reserveDoesNotRestrictUnlimitedEmptyDamageableOrCreativeStacks() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            assertEquals(0, f.surplus(null, null, 0));
            assertEquals(Integer.MAX_VALUE, f.surplus(new ItemStack(Items.STONE), null, -1));
            assertEquals(Integer.MAX_VALUE, f.surplus(ItemStack.EMPTY, null, 999));
            assertEquals(Integer.MAX_VALUE, f.surplus(new ItemStack(Items.DIAMOND_PICKAXE), null, 999));
            f.player.getAbilities().instabuild = true;
            assertEquals(Integer.MAX_VALUE, f.surplus(new ItemStack(Items.STONE), null, 999));
            assertTrue(f.blocked(new Item[]{Items.STONE}, null, 999).isEmpty());
        }
    }

    @Test void reserveDiagnosticUsesCandidateThenSlotOrderAndReturnsACopy() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(1, new ItemStack(Items.DIRT, 1));
            var first = new ItemStack(Items.STONE, 2);
            f.player.inventory.setItem(10, first);
            f.player.inventory.setItem(11, new ItemStack(Items.STONE, 3));
            ItemStack blocked = f.blocked(new Item[]{Items.STONE, Items.DIRT}, null, 5);
            assertTrue(blocked.is(Items.STONE));
            assertEquals(2, blocked.getCount());
            assertNotSame(first, blocked);
            blocked.shrink(1);
            assertEquals(2, first.getCount());
            assertTrue(f.blocked(new Item[]{Items.STONE}, null, -1).isEmpty());
            assertTrue(f.blocked(new Item[]{Items.STONE}, null, 4).isEmpty());
        }
    }

    @Test void predicateReserveCountsOnlyEligibleStacksAndIgnoresCandidateItemOrder() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(0, filledBox());
            var empty = new ItemStack(Items.SHULKER_BOX);
            f.player.inventory.setItem(10, empty);
            f.player.inventory.setItem(40, new ItemStack(Items.SHULKER_BOX));
            assertEquals(0, f.surplus(empty, MaterialRequest::isEmptyShulker, 1));
            assertTrue(MaterialRequest.isEmptyShulker(f.blocked(new Item[]{Items.DIRT}, MaterialRequest::isEmptyShulker, 1)));
            assertFalse(f.matching(MaterialRequest::isEmptyShulker, new ItemStack(Items.SHULKER_BOX), 1));
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.getFirst().emptyShulkerOnly());
        }
    }

    @Test void predicateSkipsFilledHandAndEarlierFilledBoxThenWaitsForTheEmptyBoxSwap() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(0, filledBox());
            f.player.inventory.setItem(1, filledBox());
            f.player.inventory.setItem(10, new ItemStack(Items.SHULKER_BOX));
            assertFalse(f.matching(MaterialRequest::isEmptyShulker, new ItemStack(Items.SHULKER_BOX), -1));
            assertEquals(List.of("select:2", "swap:10:2"), f.traffic);
            assertTrue(f.guard.isWaiting());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void creativeItemsChooseTheFirstCandidateBeforeScanningTheInventory() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.getAbilities().instabuild = true;
            f.player.inventory.setItem(7, new ItemStack(Items.DIRT, 64));
            assertTrue(f.items(new Item[]{Items.STONE, Items.DIRT}, 999));
            assertEquals(List.of("select:2", "creative:38"), f.traffic);
            assertTrue(f.player.getMainHandItem().is(Items.STONE));
            assertEquals(1, f.player.getMainHandItem().getCount());
            assertFalse(f.guard.isWaiting());
        }
    }

    @Test void creativePredicatePrefersExistingEligibleInventoryOverFallback() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.getAbilities().instabuild = true;
            f.player.inventory.setItem(7, new ItemStack(Items.DIRT, 4));
            assertTrue(f.matching(stack -> stack.is(Items.STONE) || stack.is(Items.DIRT), new ItemStack(Items.STONE), 999));
            assertEquals(List.of("select:7"), f.traffic);
            assertTrue(f.player.getMainHandItem().is(Items.DIRT));
        }
    }

    @Test void creativePredicateFallbackCopiesTheRequestedStack() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.getAbilities().instabuild = true;
            var fallback = new ItemStack(Items.STONE, 3);
            assertTrue(f.matching(stack -> stack.is(Items.STONE), fallback, 999));
            assertEquals(List.of("select:2", "creative:38"), f.traffic);
            assertEquals(3, f.player.getMainHandItem().getCount());
            assertNotSame(fallback, f.player.getMainHandItem());
            f.player.getMainHandItem().shrink(1);
            assertEquals(3, fallback.getCount());
            assertTrue(f.requests.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void invalidPredicateFallbackCannotCreateOrRequestMaterial(boolean creative) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.getAbilities().instabuild = creative;
            assertFalse(f.matching(null, new ItemStack(Items.SHULKER_BOX), -1));
            assertFalse(f.matching(stack -> false, new ItemStack(Items.SHULKER_BOX), -1));
            assertFalse(f.matching(MaterialRequest::isEmptyShulker, filledBox(), -1));
            assertFalse(f.matching(MaterialRequest::isEmptyShulker, null, -1));
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.isEmpty());
        }
    }

    @ParameterizedTest @EnumSource(value = MaterialRequest.Source.class, names = {"PRINT", "MINE", "PICK_BLOCK"})
    void missingItemsPreserveCandidateOrderAndOwnerAtTheRealCoordinator(MaterialRequest.Source source) throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            assertFalse(f.items(new Item[]{Items.DIRT, Items.STONE}, -1, source));
            assertEquals(1, f.requests.size());
            MaterialRequest request = f.requests.getFirst();
            assertEquals(List.of(Items.DIRT, Items.STONE), request.acceptedItems());
            assertEquals(Items.DIRT, request.preferredItem());
            assertEquals(source, request.source());
            assertFalse(request.emptyShulkerOnly());
            assertTrue(f.traffic.isEmpty());
        }
    }

    @Test void defaultSourceAndEmptyBoxRequestRemainPrintOwned() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            assertFalse(f.items(new Item[]{Items.STONE}, -1));
            assertEquals(MaterialRequest.Source.PRINT, f.requests.getFirst().source());
            var emptyRequests = new ArrayList<MaterialRequest>();
            f.installRequests(emptyRequests);
            assertFalse(f.matching(MaterialRequest::isEmptyShulker, new ItemStack(Items.SHULKER_BOX), -1));
            assertEquals(1, emptyRequests.size());
            assertEquals(MaterialRequest.Source.PRINT, emptyRequests.getFirst().source());
            assertTrue(emptyRequests.getFirst().emptyShulkerOnly());
            assertFalse(emptyRequests.getFirst().acceptsStack(filledBox()));
        }
    }

    @Test void nullPlayerAndEmptyCandidatesRetainTheirExistingShortCircuitBehavior() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            assertEquals(false, f.invoke("switchToItems", new Class<?>[]{LocalPlayer.class, Item[].class, int.class},
                    null, new Item[]{Items.STONE}, -1));
            assertEquals(false, f.invoke("switchToMatchingStack", new Class<?>[]{LocalPlayer.class, Predicate.class,
                    ItemStack.class, int.class}, null, (Predicate<ItemStack>) stack -> true, new ItemStack(Items.STONE), -1));
            assertTrue(f.items(null, -1));
            assertTrue(f.items(new Item[0], -1));
            assertTrue(f.blocked(null, null, 0).isEmpty());
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void laterDecisionReadsTheCurrentGuardAndProviderRatherThanKeepingTheEarlierRuntimeServices() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(0, new ItemStack(Items.STONE));
            assertTrue(f.items(new Item[]{Items.STONE}, -1));
            var replacement = new InventorySwitchGuard(f.client, () -> f.tick);
            replacement.markSwitchIfNeeded(Items.STONE);
            set(f.runtime, PrinterRuntime.class, "inventorySwitchGuard", replacement);
            assertFalse(f.items(new Item[]{Items.STONE}, -1));
            assertFalse(f.matching(stack -> stack.is(Items.STONE), new ItemStack(Items.STONE), -1));
            var currentRequests = new ArrayList<MaterialRequest>();
            f.installRequests(currentRequests);
            f.tick++;
            assertFalse(f.items(new Item[]{Items.DIRT}, -1));
            assertTrue(f.requests.isEmpty());
            assertEquals(List.of(Items.DIRT), currentRequests.getFirst().acceptedItems());
        }
    }

    private static ItemStack filledBox() {
        var stack = new ItemStack(Items.SHULKER_BOX);
        stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.DIAMOND, 64))));
        return stack;
    }

    @Test void reserveBlockedSelectionCountsTheMainInventoryOnlyOncePerDecision() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            for (int slot = 0; slot < 36; slot++) f.player.inventory.setItem(slot, new ItemStack(Items.STONE));
            int[] evaluations = {0};
            Predicate<ItemStack> predicate = stack -> { evaluations[0]++; return stack.is(Items.STONE); };
            assertFalse(f.matching(predicate, new ItemStack(Items.STONE), 36));
            assertTrue(evaluations[0] <= 74, "Selection should scan matches and count reserves, not recount for every stack: " + evaluations[0]);
            assertTrue(f.traffic.isEmpty());
            assertTrue(f.requests.isEmpty());

            // A later decision must observe newly arrived stock, even within the same client tick.
            f.player.inventory.getItem(35).grow(1);
            assertTrue(f.matching(predicate, new ItemStack(Items.STONE), 36));
            f.player.inventory.getItem(35).shrink(1);
            assertFalse(f.matching(predicate, new ItemStack(Items.STONE), 36));
            assertTrue(f.traffic.isEmpty());
        }
    }

    @Test void predicateReserveDoesNotHideALaterDamageableStack() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            f.player.inventory.setItem(0, new ItemStack(Items.STONE));
            f.player.inventory.setItem(7, new ItemStack(Items.DIAMOND_PICKAXE));
            Predicate<ItemStack> predicate = stack -> stack.is(Items.STONE) || stack.is(Items.DIAMOND_PICKAXE);
            assertTrue(f.matching(predicate, new ItemStack(Items.STONE), 999));
            assertEquals(List.of("select:7"), f.traffic);
            assertTrue(f.player.getMainHandItem().is(Items.DIAMOND_PICKAXE));
        }
    }
}
//#endif
