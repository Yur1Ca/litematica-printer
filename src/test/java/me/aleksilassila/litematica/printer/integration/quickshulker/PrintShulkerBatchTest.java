//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.HashedPatchMap;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.get;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;

class PrintShulkerBatchTest {
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    static class Listener extends ShulkerOpenRecoveryLifecycleTest.FenceConnection {
        @Override public HashedPatchMap.HashGenerator decoratedHashOpsGenenerator() { return component -> component.hashCode(); }
    }

    static class Fixture extends CancelledSwapLifecycleTest.Fixture {
        final Listener listener = allocate(Listener.class);
        final int hand;
        int appliedPackets;
        Fixture() throws Exception {
            listener.packets = new ArrayList<>();
            listener.transport = allocate(net.minecraft.network.Connection.class);
            listener.onSend = p -> InventoryRecoveryFence.sent(listener.transport, p);
            set(player, LocalPlayer.class, "connection", listener);
            menu = new ShulkerBoxMenu(4, player.inventory);
            player.containerMenu = menu;
            hand = menu.findSlot(player.inventory, 2).orElseThrow();
            menu.getSlot(0).set(new ItemStack(Items.STONE, 64));
            menu.getSlot(1).set(new ItemStack(Items.GLASS, 9));
            menu.getSlot(2).set(new ItemStack(Items.OAK_PLANKS, 1));
        }

        List<ItemStack> contents() { return menu.slots.stream().map(s -> s.getItem().copy()).toList(); }
        PrintShulkerBatch singleHand(List<Item> upcoming, int reserve, int boxSlot, int parking,
                                     boolean mustMakeRoom, Supplier<List<OrderedStorageEntry>> returns) {
            return PrintShulkerBatch.start(client, menu, upcoming, reserve, 0, hand, 0,
                    boxSlot, parking, mustMakeRoom, returns, List::of);
        }
        void fillPack() {
            for (int i = 0; i < 36; i++) player.inventory.setItem(i, new ItemStack(Items.DIAMOND_PICKAXE));
            menu.getSlot(hand).set(new ItemStack(Items.BIRCH_PLANKS, 3));
        }
        List<OrderedStorageEntry> trackedReturns() {
            return trackedReturns(false);
        }
        List<OrderedStorageEntry> trackedReturns(boolean spareLoan) {
            var box = new ItemStack(Items.BLUE_SHULKER_BOX);
            var initial = new ArrayList<>(menu.slots.subList(0, 27).stream().map(s -> s.getItem().copy()).toList());
            initial.set(4, new ItemStack(Items.RED_WOOL, 10));
            initial.set(5, new ItemStack(Items.YELLOW_WOOL, 8));
            if (spareLoan) initial.set(6, new ItemStack(Items.GREEN_WOOL, 9));
            box.set(net.minecraft.core.component.DataComponents.CONTAINER,
                    net.minecraft.world.item.component.ItemContainerContents.fromItems(initial));
            var tracked = new ArrayList<OrderedStorageEntry>();
            var prior = OrderedStorageTracking.record(tracked, menu, initial.get(4), box, 4, 9, 10, 1);
            assertNotNull(prior.origin);
            OrderedStorageTracking.record(tracked, menu, initial.get(5), box, 5, 9, 11, 1, prior.origin);
            if (spareLoan) {
                OrderedStorageTracking.record(tracked, menu, initial.get(6), box, 6, 9, 12, 1, prior.origin);
                initial.set(6, ItemStack.EMPTY);
                player.inventory.setItem(12, new ItemStack(Items.GREEN_WOOL, 6));
            }
            initial.set(4, ItemStack.EMPTY);
            initial.set(5, ItemStack.EMPTY);
            box.set(net.minecraft.core.component.DataComponents.CONTAINER,
                    net.minecraft.world.item.component.ItemContainerContents.fromItems(initial));
            player.inventory.setItem(9, box);
            player.inventory.setItem(10, new ItemStack(Items.RED_WOOL, 5));
            player.inventory.setItem(11, new ItemStack(Items.YELLOW_WOOL, 7));
            return tracked;
        }
        void apply() {
            while (appliedPackets < listener.packets.size()) {
                var p = listener.packets.get(appliedPackets++);
                if (!(p instanceof ServerboundContainerClickPacket click) || click.containerInput() != ContainerInput.SWAP) continue;
                menu.clicked(click.slotNum(), click.buttonNum(), click.containerInput(), player);
            }
        }

        ConfirmedMenuBatch.Result reply(ConfirmedMenuBatch batch) {
            apply();
            batch.observe(menu.containerId, contents(), menu.getCarried());
            assertEquals(ConfirmedMenuBatch.Result.WAITING, batch.result(), "A snapshot precedes its ordered marker");
            InventoryRecoveryFence.received(listener.transport);
            return batch.result();
        }

        void finish(PrintShulkerBatch batch) {
            for (int phase = 0; phase < 16; phase++) {
                var result = reply(batch.transaction);
                if (result == ConfirmedMenuBatch.Result.CONFIRMED) return;
                assertEquals(ConfirmedMenuBatch.Result.WAITING, result);
            }
            fail("The bounded plan did not complete");
        }
    }

    @Test void theLastSwapInEachStageRequestsItsFullSnapshot() throws Exception {
        try (var f = new Fixture()) {
            int parking = f.menu.findSlot(f.player.inventory, 9).orElseThrow();
            int otherHand = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            f.menu.getSlot(f.hand).set(new ItemStack(Items.BIRCH_PLANKS, 3));
            var batch = new ConfirmedMenuBatch(f.client, f.menu);
            assertTrue(batch.stagePlayer(parking, f.hand));
            assertTrue(batch.swap(0, f.hand));
            assertTrue(batch.swap(1, otherHand));
            assertTrue(batch.send());
            assertSwapStage(f, 0, parking);

            int nextStage = f.listener.packets.size();
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch));
            assertSwapStage(f, nextStage, 0, 1);
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch));
            assertTrue(f.menu.getSlot(parking).getItem().is(Items.BIRCH_PLANKS));
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            assertTrue(f.menu.getSlot(otherHand).getItem().is(Items.GLASS));
        }
    }

    @Test void restoringAConfirmedParkedStackAlsoRequestsItsSnapshotInTheSwap() throws Exception {
        try (var f = new Fixture()) {
            int parking = f.menu.findSlot(f.player.inventory, 9).orElseThrow();
            var held = new ItemStack(Items.BIRCH_PLANKS, 3);
            f.menu.getSlot(f.hand).set(held.copy());
            var batch = new ConfirmedMenuBatch(f.client, f.menu);
            assertTrue(batch.stagePlayer(parking, f.hand));
            assertTrue(batch.swap(0, f.hand));
            assertTrue(batch.send());
            batch.cancelRemaining();

            int recovery = f.listener.packets.size();
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch));
            assertSwapStage(f, recovery, parking);
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, f.reply(batch));
            assertTrue(f.menu.getSlot(parking).getItem().isEmpty());
            assertTrue(ItemStack.matches(held, f.menu.getSlot(f.hand).getItem()));
            assertEquals(64, f.menu.getSlot(0).getItem().getCount());
        }
    }

    private static void assertSwapStage(Fixture f, int from, int... slots) {
        var packets = f.listener.packets.subList(from, f.listener.packets.size());
        assertEquals(slots.length + 1, packets.size(), "Only the real swaps and the ordered marker are needed");
        for (int i = 0; i < slots.length; i++) {
            var swap = assertInstanceOf(ServerboundContainerClickPacket.class, packets.get(i));
            assertEquals(ContainerInput.SWAP, swap.containerInput());
            assertEquals(slots[i], swap.slotNum());
            assertEquals(i == slots.length - 1 ? -1 : f.menu.getStateId(), swap.stateId());
        }
        var marker = assertInstanceOf(ServerboundClientCommandPacket.class, packets.getLast());
        assertEquals(ServerboundClientCommandPacket.Action.REQUEST_STATS, marker.getAction());
    }

    @Test void oneMenuDeliversIndependentOriginalSlotsAndWaitsForTheOrderedServerReply() throws Exception {
        try (var f = new Fixture()) {
            var batch = f.singleHand(List.of(Items.GLASS, Items.OAK_PLANKS), 1, -1, -1, false, List::of);
            assertNotNull(batch);
            batch.transaction.observe(f.menu.containerId, f.contents(), ItemStack.EMPTY);
            assertEquals(ConfirmedMenuBatch.Result.WAITING, batch.transaction.result());
            assertTrue(f.listener.packets.stream().noneMatch(p -> p instanceof ServerboundContainerClickPacket click
                    && click.slotNum() == 0), "The primary waits for its working slot to clear");
            f.finish(batch);
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            assertEquals(9, f.player.inventory.getItem(9).getCount());
            assertTrue(f.menu.getSlot(1).getItem().isEmpty());
            assertTrue(f.menu.getSlot(2).getItem().is(Items.OAK_PLANKS), "A reserve-only extra is not fetched");
        }
    }

    @Test void extraDrawUsesTheFirstUnreservedPlainStackThatClearsTheReserve() throws Exception {
        try (var f = new Fixture()) {
            f.player.inventory.setItem(10, new ItemStack(Items.GLASS));
            f.menu.getSlot(1).set(new ItemStack(Items.GLASS));
            f.menu.getSlot(2).set(new ItemStack(Items.GLASS, 9));
            var named = new ItemStack(Items.GLASS, 8);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("Personal"));
            f.menu.getSlot(3).set(named.copy());
            f.menu.getSlot(4).set(new ItemStack(Items.GLASS, 7));
            f.menu.getSlot(5).set(new ItemStack(Items.GLASS, 13));

            var batch = PrintShulkerBatch.start(f.client, f.menu, List.of(Items.GLASS), 2, 0, f.hand,
                    1 << 2, -1, -1, false, List::of, List::of);
            assertNotNull(batch, "One loose glass plus the first source stack only reaches the reserve");
            f.finish(batch);
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 7), f.player.inventory.getItem(9)));
            assertTrue(f.menu.getSlot(4).getItem().isEmpty());
            assertEquals(1, f.menu.getSlot(1).getItem().getCount());
            assertEquals(9, f.menu.getSlot(2).getItem().getCount());
            assertTrue(ItemStack.matches(named, f.menu.getSlot(3).getItem()));
            assertEquals(13, f.menu.getSlot(5).getItem().getCount());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyPlaceableCraftingTablesCountAsLooseStock(boolean warehouseTrigger) throws Exception {
        try (var f = new Fixture()) {
            var held = new ItemStack(Items.CRAFTING_TABLE, 2);
            if (warehouseTrigger) held.set(DataComponents.CUSTOM_NAME, Component.literal("虚空仓库"));
            f.player.inventory.setItem(9, held.copy());
            var supply = new ItemStack(Items.CRAFTING_TABLE, 9);
            f.menu.getSlot(1).set(supply.copy());
            var batch = f.singleHand(List.of(Items.CRAFTING_TABLE), 1, -1, -1, false, List::of);
            if (warehouseTrigger) {
                assertNotNull(batch);
                f.finish(batch);
                assertTrue(f.menu.getSlot(1).getItem().isEmpty());
                assertTrue(ItemStack.matches(supply, f.player.inventory.getItem(10)));
            } else {
                assertNull(batch);
                assertTrue(f.listener.packets.isEmpty());
                assertTrue(ItemStack.matches(supply, f.menu.getSlot(1).getItem()));
            }
            assertTrue(ItemStack.matches(held, f.player.inventory.getItem(9)));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void confirmedStockChangeCanResolveTheEarlierSwapWithoutAnotherRequest(boolean interveningInput) throws Exception {
        try (var f = new Fixture()) {
            var sync = new InventorySwitchGuard(f.client, () -> 0L).printInventory();
            var parked = new ItemStack(Items.BIRCH_PLANKS, 3);
            f.player.inventory.setItem(9, parked);
            sync.recordSwap(9, parked, 2, ItemStack.EMPTY, true);
            sync.observeInventorySlot(2, new ItemStack(Items.SANDSTONE));
            assertTrue(sync.isConflicted());

            var batch = new ConfirmedMenuBatch(f.client, f.menu);
            assertTrue(batch.swap(0, f.hand));
            assertTrue(batch.send());
            batch.watchPrintInventoryConflict(sync);
            batch.observe(f.menu.containerId, f.contents(), ItemStack.EMPTY); // queued before the source changed
            assertFalse(batch.reusePrintInventoryReceipt(batch.result()));
            int sent = f.listener.packets.size();

            f.apply();
            batch.observe(f.menu.containerId, f.contents(), ItemStack.EMPTY);
            assertFalse(batch.reusePrintInventoryReceipt(batch.result()), "The terminal snapshot still needs its ordered reply");
            if (interveningInput) InventoryRecoveryFence.invalidate(f.listener.transport);
            InventoryRecoveryFence.received(f.listener.transport);
            assertEquals(interveningInput, !batch.reusePrintInventoryReceipt(batch.result()));
            assertEquals(interveningInput, sync.isConflicted());
            assertEquals(sent, f.listener.packets.size(), "Reusing a receipt sends no inventory query");
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nearbySupplyAddsNoReceiptAndLeavesTheNextWorkingHandFree(boolean spareHand) throws Exception {
        try (var f = new Fixture()) {
            f.menu.getSlot(3).set(new ItemStack(Items.REPEATER, 8));
            if (!spareHand) f.player.inventory.setItem(5, new ItemStack(Items.DIRT, 11));
            var hands = java.util.stream.IntStream.rangeClosed(3, 5)
                    .mapToObj(index -> f.menu.findSlot(f.player.inventory, index).orElseThrow()).toList();
            var offered = new AtomicBoolean();
            var batch = PrintShulkerBatch.start(f.client, f.menu, () -> List.of(Items.GLASS), 0, 0, f.hand,
                    0, 10, -1, false, () -> fail("An optional draw must not request pressure returns"), () -> hands,
                    () -> { offered.set(true); return List.of(Items.REPEATER); });
            assertNotNull(batch);
            assertEquals(spareHand, offered.get());
            var clicks = f.listener.packets.stream().filter(ServerboundContainerClickPacket.class::isInstance)
                    .map(ServerboundContainerClickPacket.class::cast).filter(click -> click.containerInput() == ContainerInput.SWAP)
                    .map(click -> (int) click.slotNum()).toList();
            assertEquals(spareHand ? List.of(0, 1, 3) : List.of(0, 1), clicks);
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(f.player.inventory.getItem(2).is(Items.STONE));
            assertTrue(f.player.inventory.getItem(3).is(Items.GLASS));
            assertEquals(spareHand, f.player.inventory.getItem(4).is(Items.REPEATER));
            assertTrue(spareHand ? f.player.inventory.getItem(5).isEmpty() : f.player.inventory.getItem(5).is(Items.DIRT));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyThePrimaryFitsWithoutLookingUpOptionalSupplies(boolean needsParking) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            f.player.inventory.setItem(9, ItemStack.EMPTY); // The opened box is temporarily absent.
            f.player.inventory.setItem(7, ItemStack.EMPTY); // This working slot was not enabled.
            int parking = -1;
            if (needsParking) {
                f.player.inventory.setItem(14, ItemStack.EMPTY);
                parking = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            } else {
                f.menu.getSlot(f.hand).set(ItemStack.EMPTY);
            }
            int occupied = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            assertNull(PrintShulkerBatch.start(f.client, f.menu, () -> fail("No destination for another stack"), 0,
                    0, f.hand, 0, 9, parking, false, () -> fail("The primary fits"), () -> List.of(f.hand, occupied),
                    () -> fail("No destination for nearby supplies")));
            assertTrue(f.listener.packets.isEmpty(), "The existing single withdrawal handles the primary");
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nearbySupplySharesExistingParkingStagesAndKeepsASpareMainSlot(boolean spareMain) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            f.player.inventory.setItem(3, new ItemStack(Items.DIRT, 11));
            f.player.inventory.setItem(9, ItemStack.EMPTY);
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            if (spareMain) f.player.inventory.setItem(15, ItemStack.EMPTY);
            int secondHand = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            int firstParking = f.menu.findSlot(f.player.inventory, 9).orElseThrow();
            int secondParking = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var batch = PrintShulkerBatch.start(f.client, f.menu, List::of, 0, 0, f.hand,
                    0, 10, firstParking, false, () -> fail("No return is needed for this batch"), () -> List.of(secondHand),
                    () -> List.of(Items.GLASS));
            if (!spareMain) {
                assertNull(batch, "The original single withdrawal can park without taking the last free slot");
                assertTrue(f.listener.packets.isEmpty());
                return;
            }
            assertNotNull(batch);
            assertEquals(List.of(firstParking, secondParking), f.listener.packets.stream()
                    .filter(ServerboundContainerClickPacket.class::isInstance).map(ServerboundContainerClickPacket.class::cast)
                    .filter(click -> click.containerInput() == ContainerInput.SWAP).map(click -> (int) click.slotNum()).toList());
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(f.player.inventory.getItem(2).is(Items.STONE));
            assertTrue(f.player.inventory.getItem(3).is(Items.GLASS));
            assertTrue(f.player.inventory.getItem(9).is(Items.BIRCH_PLANKS));
            assertTrue(f.player.inventory.getItem(14).is(Items.DIRT));
            assertTrue(f.player.inventory.getItem(15).isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fullPackLeavesOneEmptyWorkingSlotByReturningToTheSameBox(boolean directlyFromHotbar) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var tracked = f.trackedReturns();
            int spareHand = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            if (directlyFromHotbar) {
                f.player.inventory.setItem(3, f.player.inventory.getItem(11));
                f.player.inventory.setItem(11, new ItemStack(Items.DIAMOND_PICKAXE));
                tracked.get(1).playerInventorySlot = 3;
            } else {
                f.player.inventory.setItem(3, new ItemStack(Items.COBBLESTONE, 2));
            }

            var batch = PrintShulkerBatch.start(f.client, f.menu, List.of(), 1, 0, f.hand, 0,
                    9, -1, true, () -> tracked, () -> List.of(f.hand, spareHand));
            assertNotNull(batch);
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(ItemStack.matches(new ItemStack(Items.RED_WOOL, 5), f.menu.getSlot(4).getItem()));
            assertTrue(ItemStack.matches(new ItemStack(Items.YELLOW_WOOL, 7), f.menu.getSlot(5).getItem()));
            assertTrue(ItemStack.matches(new ItemStack(Items.STONE, 64), f.player.inventory.getItem(2)));
            assertTrue(f.player.inventory.getItem(3).isEmpty());
            if (!directlyFromHotbar) assertTrue(ItemStack.matches(new ItemStack(Items.COBBLESTONE, 2), f.player.inventory.getItem(11)));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fullPackTakesNearbyStockOnlyWhenItsSourceBoxCanFreeEnoughSpace(boolean twoReturns) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var tracked = f.trackedReturns();
            f.player.inventory.setItem(3, new ItemStack(Items.COBBLESTONE, 2));
            int spare = f.menu.findSlot(f.player.inventory, 3).orElseThrow();

            var batch = PrintShulkerBatch.start(f.client, f.menu, List::of, 1, 0, f.hand, 0,
                    9, -1, true, () -> twoReturns ? tracked : List.of(tracked.getFirst()),
                    () -> List.of(f.hand, spare), () -> List.of(Items.GLASS));
            assertNotNull(batch);
            f.finish(batch);

            assertTrue(ItemStack.matches(new ItemStack(Items.STONE, 64), f.player.inventory.getItem(2)));
            assertTrue(ItemStack.matches(new ItemStack(Items.RED_WOOL, 5), f.menu.getSlot(4).getItem()));
            if (twoReturns) {
                assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 9), f.player.inventory.getItem(3)));
                assertTrue(f.menu.getSlot(1).getItem().isEmpty());
                assertTrue(ItemStack.matches(new ItemStack(Items.YELLOW_WOOL, 7), f.menu.getSlot(5).getItem()));
                assertTrue(ItemStack.matches(new ItemStack(Items.COBBLESTONE, 2), f.player.inventory.getItem(11)));
            } else {
                assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 9), f.menu.getSlot(1).getItem()));
                assertTrue(ItemStack.matches(new ItemStack(Items.YELLOW_WOOL, 7), f.player.inventory.getItem(11)));
                assertTrue(ItemStack.matches(new ItemStack(Items.COBBLESTONE, 2), f.player.inventory.getItem(3)));
            }
        }
    }

    @Test void perStackPrefetchSkipsSmallSourcesAndIgnoresProtectedLooseStacks() throws Exception {
        boolean enabled = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            f.player.inventory.setItem(12, new ItemStack(Items.GLASS));
            f.player.inventory.setItem(13, new ItemStack(Items.GLASS));
            f.menu.getSlot(1).set(new ItemStack(Items.GLASS));
            f.menu.getSlot(3).set(new ItemStack(Items.GLASS, 9));
            var batch = f.singleHand(List.of(Items.GLASS), 1, -1, -1, false, List::of);
            assertNotNull(batch);
            f.finish(batch);
            assertEquals(9, f.player.inventory.getItem(9).getCount());
            assertTrue(f.menu.getSlot(3).getItem().isEmpty());
            assertEquals(1, f.menu.getSlot(1).getItem().getCount());
            assertEquals(1, f.player.inventory.getItem(12).getCount());
            assertEquals(1, f.player.inventory.getItem(13).getCount());
        } finally {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(old);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(enabled);
        }
    }

    @Test void perStackPrefetchDoesNotReturnProtectedStacksToMakeRoom() throws Exception {
        boolean enabled = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            f.fillPack();
            f.menu.getSlot(f.hand).set(ItemStack.EMPTY);
            assertNull(f.singleHand(List.of(Items.GLASS), 1, -1, -1, false,
                    () -> fail("Prefetch must not request returns")));
            assertTrue(f.listener.packets.isEmpty());
        } finally {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(old);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(enabled);
        }
    }

    @Test void missingFenceOnlyRefreshesAndNeverRepeatsTheSwaps() throws Exception {
        try (var f = new Fixture()) {
            var batch = f.singleHand(List.of(Items.GLASS), 0, -1, -1, false, List::of);
            assertNotNull(batch);
            int firstPhasePackets = f.listener.packets.size();
            set(batch.transaction, ConfirmedMenuBatch.class, "sentAt", System.nanoTime() - 6_000_000_000L);
            assertEquals(ConfirmedMenuBatch.Result.WAITING, batch.transaction.result());
            assertEquals(firstPhasePackets + 2, f.listener.packets.size());
            var refresh = assertInstanceOf(ServerboundContainerClickPacket.class, f.listener.packets.get(firstPhasePackets));
            assertEquals(ContainerInput.PICKUP, refresh.containerInput());
            assertEquals(-1, refresh.slotNum());
            assertEquals(-1, refresh.stateId());
            assertEquals(ConfirmedMenuBatch.Result.WAITING, batch.transaction.result());
            assertEquals(firstPhasePackets + 2, f.listener.packets.size());
            set(batch.transaction, ConfirmedMenuBatch.class, "sentAt", System.nanoTime() - 31_000_000_000L);
            assertEquals(ConfirmedMenuBatch.Result.UNCONFIRMED, batch.transaction.result());
            assertFalse(batch.transaction.matchesConfirmed(1, ItemStack.EMPTY));
            assertEquals(firstPhasePackets + 2, f.listener.packets.size());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void eachTouchedSlotNeedsItsLatestReceiptAndLiveComponents(boolean changeLiveStack) throws Exception {
        try (var f = new Fixture()) {
            int otherHand = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            var batch = new ConfirmedMenuBatch(f.client, f.menu);
            assertTrue(batch.swap(0, f.hand));
            assertTrue(batch.swap(1, otherHand));
            assertTrue(batch.send());
            f.apply();
            batch.observe(f.menu.containerId, f.contents(), ItemStack.EMPTY);
            var latest = f.contents();
            var changed = changeLiveStack ? f.menu.getSlot(otherHand).getItem() : latest.get(otherHand);
            var name = net.minecraft.core.component.DataComponents.CUSTOM_NAME;
            changed.set(name, net.minecraft.network.chat.Component.literal("Different glass"));
            var touched = java.util.Set.of(0, 1, f.hand, otherHand);
            batch.observe(f.menu.containerId, new java.util.AbstractList<>() {
                public int size() { return latest.size(); }
                public ItemStack get(int i) {
                    assertTrue(touched.contains(i), "A batch only needs the contents of its own slots");
                    return latest.get(i);
                }
            }, ItemStack.EMPTY);
            if (!changeLiveStack) changed.remove(name); // The packet contents belonged to the caller.
            assertEquals(ConfirmedMenuBatch.Result.WAITING, batch.result());
            InventoryRecoveryFence.received(f.listener.transport);
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, batch.result());
            assertTrue(batch.matchesConfirmed(f.hand, new ItemStack(Items.STONE, 64)));
            assertFalse(batch.matchesSent(otherHand));
            assertEquals(f.appliedPackets, f.listener.packets.size());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aPickupThatFillsParkingOrStagingInTransitNeverEntersTheBox(boolean parking) throws Exception {
        try (var f = new Fixture()) {
            int changingSlot = parking ? 14 : 9;
            int parkingSlot = -1;
            if (parking) {
                f.menu.getSlot(f.hand).set(new ItemStack(Items.PISTON));
                parkingSlot = f.menu.findSlot(f.player.inventory, changingSlot).orElseThrow();
            }
            assertTrue(f.player.inventory.getItem(changingSlot).isEmpty());
            var batch = f.singleHand(List.of(Items.GLASS), 0, -1, parkingSlot, false, List::of);
            assertNotNull(batch);

            f.player.inventory.setItem(changingSlot, new ItemStack(Items.DIAMOND_PICKAXE));
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, f.reply(batch.transaction));
            assertEquals(f.appliedPackets, f.listener.packets.size(), "A correction stops the unsent box clicks");
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.DIAMOND_PICKAXE));
            assertTrue(f.menu.slots.subList(0, 27).stream().noneMatch(slot -> slot.getItem().is(Items.DIAMOND_PICKAXE)));
            assertEquals(64, f.menu.getSlot(0).getItem().getCount());
            assertTrue(f.menu.getCarried().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aLateHotbarPickupIsRecoveredBeforeFinishingTheBatch(boolean stowed) throws Exception {
        try (var f = new Fixture()) {
            var batch = startDrawWithLatePickup(f, stowed);
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, f.reply(batch.transaction));

            assertTrue(f.player.inventory.getItem(stowed ? 2 : 3).is(Items.GOLDEN_PICKAXE));
            assertTrue(f.player.inventory.getItem(13).isEmpty());
            assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 9), f.menu.getSlot(1).getItem()));
            if (stowed) {
                assertTrue(ItemStack.matches(new ItemStack(Items.STONE, 64), f.menu.getSlot(0).getItem()));
            } else {
                assertTrue(f.menu.getSlot(0).getItem().isEmpty());
                assertTrue(ItemStack.matches(new ItemStack(Items.STONE, 64), f.player.inventory.getItem(2)));
            }
            assertTrue(f.menu.getCarried().isEmpty());
        }
    }

    @Test void aLateHotbarPickupIsNotSwappedBackWithoutConfirmingTheWithdrawnStack() throws Exception {
        try (var f = new Fixture()) {
            var batch = startDrawWithLatePickup(f, false);
            f.apply();
            f.player.inventory.setItem(3, new ItemStack(Items.GLASS, 8));
            int sent = f.listener.packets.size();
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, f.reply(batch.transaction));
            assertEquals(sent, f.listener.packets.size());
            assertEquals(8, f.player.inventory.getItem(3).getCount());
        }
    }

    private static PrintShulkerBatch startDrawWithLatePickup(Fixture f, boolean stowed) {
        f.fillPack();
        f.player.inventory.setItem(2, ItemStack.EMPTY);
        f.player.inventory.setItem(13, ItemStack.EMPTY);
        PrintShulkerBatch batch;
        if (stowed) {
            batch = f.singleHand(List.of(Items.GLASS), 0, 10, -1, false, List::of);
            f.player.inventory.setItem(2, new ItemStack(Items.GOLDEN_PICKAXE));
        } else {
            f.player.inventory.setItem(3, ItemStack.EMPTY);
            int otherHand = f.menu.findSlot(f.player.inventory, 3).orElseThrow();
            batch = PrintShulkerBatch.start(f.client, f.menu, () -> List.of(Items.GLASS), 0, 0, f.hand,
                    0, 10, -1, false, List::of, () -> List.of(f.hand, otherHand), List::of);
            f.player.inventory.setItem(3, new ItemStack(Items.GOLDEN_PICKAXE));
        }
        assertNotNull(batch);
        return batch;
    }

    @Test void timeoutInTheLastStageRetainsOnlyTheEarlierConfirmedLoan() throws Exception {
        try (var f = new Fixture()) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
            int boxSlot = 11;
            var contents = f.contents().subList(0, 27);
            var box = QuickShulkerQueryFixture.box(contents.toArray(ItemStack[]::new));
            f.player.inventory.setItem(boxSlot, box);
            var session = (QuickShulkerContainerSession) get(f.requests, QuickShulkerRequestController.class, "containerSession");
            session.begin(box, false, contents);
            session.bindOwnedMenu(f.client);
            var batch = f.singleHand(List.of(Items.GLASS), 0, boxSlot, -1, false, List::of);
            assertNotNull(batch);
            set(f.requests, QuickShulkerRequestController.class, "printBatch", batch);
            set(f.requests, QuickShulkerRequestController.class, "shulkerInventoryMenuSlot", boxSlot);

            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertTrue(f.player.inventory.getItem(9).is(Items.GLASS));
            f.apply(); // The primary also moved, but its full snapshot and marker never arrived.
            assertTrue(f.player.inventory.getItem(2).is(Items.STONE));
            set(batch.transaction, ConfirmedMenuBatch.class, "sentAt", System.nanoTime() - 31_000_000_000L);
            f.requests.completeTransfer();

            var loans = (List<?>) get(f.requests.orderedStorage(), OrderedStorageController.class, "trackedItems");
            assertEquals(1, loans.size());
            var glass = (OrderedStorageEntry) loans.getFirst();
            assertTrue(glass.itemStack.is(Items.GLASS));
            assertEquals(9, glass.borrowedCount);
            assertEquals(9, glass.playerInventorySlot);
            assertEquals(boxSlot, glass.originalBoxSlot);
            assertEquals(1, glass.sourceContainerSlot);
            assertNotNull(glass.origin);
            assertTrue(f.player.closed);
        }
    }

    @Test void aFullPackCanReturnToItsOriginalSlotAndTakeOnlyThePrimaryInThatSameMenu() throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var tracked = f.trackedReturns();
            var batch = f.singleHand(List.of(), 1, -1, -1, true, () -> tracked);
            assertNotNull(batch);
            f.finish(batch);
            assertTrue(f.menu.getSlot(4).getItem().is(Items.RED_WOOL));
            assertEquals(5, f.menu.getSlot(4).getItem().getCount());
            assertTrue(f.player.inventory.getItem(10).is(Items.BIRCH_PLANKS));
            assertEquals(3, f.player.inventory.getItem(10).getCount());
            assertEquals(64, f.menu.getSlot(f.hand).getItem().getCount());
            assertTrue(f.menu.getSlot(0).getItem().isEmpty());
            assertTrue(f.menu.getSlot(5).getItem().isEmpty(), "One primary requires just one return");
            assertTrue(f.menu.getCarried().isEmpty());
        }
    }

    @Test void parkingOnlyTakesThePrimaryWhenAnExtraWouldDisplaceARemainder() throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            f.trackedReturns();
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var batch = f.singleHand(List.of(Items.GLASS), 1, -1, park, false,
                    () -> fail("The primary already has a parking slot"));
            assertNull(batch, "The controller can deliver the primary by itself");
            assertTrue(f.listener.packets.isEmpty());
            assertTrue(f.menu.getSlot(4).getItem().isEmpty());
            assertTrue(f.menu.getSlot(5).getItem().isEmpty());
            assertEquals(5, f.player.inventory.getItem(10).getCount());
            assertEquals(7, f.player.inventory.getItem(11).getCount());
        }
    }

    @Test void optionalDrawsFillVacantSlotsWithoutMovingAnyRemainder() throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            f.trackedReturns();
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            f.player.inventory.setItem(15, ItemStack.EMPTY);
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var batch = f.singleHand(List.of(Items.GLASS, Items.OAK_PLANKS), 0, -1, park, false,
                    () -> fail("The optional second draw must yield to a carried stack"));
            assertNotNull(batch);
            f.finish(batch);
            assertTrue(f.player.inventory.getItem(14).is(Items.BIRCH_PLANKS));
            assertEquals(9, f.player.inventory.getItem(15).getCount());
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            assertTrue(f.menu.getSlot(2).getItem().is(Items.OAK_PLANKS));
            assertEquals(5, f.player.inventory.getItem(10).getCount());
        }
    }

    @Test void aWholeStackReturnCannotOverwriteTheDebtForAnEarlierExchange() throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var tracked = f.trackedReturns();
            tracked.getFirst().displaced = new ItemStack(Items.BIRCH_PLANKS);
            var batch = f.singleHand(List.of(), 1, -1, -1, true, () -> tracked);
            assertNotNull(batch);
            f.finish(batch);
            assertTrue(f.menu.getSlot(4).getItem().isEmpty());
            assertTrue(f.player.inventory.getItem(10).is(Items.RED_WOOL));
            assertEquals(7, f.menu.getSlot(5).getItem().getCount());
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aTemporarilyRemovedSourceBoxKeepsItsOwnPlayerSlot(boolean hasOtherSpace) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            int boxSlot = 9;
            f.player.inventory.setItem(boxSlot, ItemStack.EMPTY);
            f.menu.getSlot(f.hand).set(ItemStack.EMPTY);
            if (hasOtherSpace) f.player.inventory.setItem(11, ItemStack.EMPTY);

            var batch = f.singleHand(List.of(Items.GLASS), 1, boxSlot, -1, false, List::of);
            if (hasOtherSpace) {
                assertNotNull(batch);
                f.finish(batch);
                assertTrue(f.player.inventory.getItem(11).is(Items.GLASS));
                assertEquals(9, f.player.inventory.getItem(11).getCount());
                assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            } else {
                assertNull(batch, "Only the primary withdrawal can use the empty hand");
                assertTrue(f.listener.packets.isEmpty());
                assertTrue(f.menu.getSlot(1).getItem().is(Items.GLASS));
            }
            assertTrue(f.player.inventory.getItem(boxSlot).isEmpty(), "The plugin writes the box back here on close");
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void parkingWithNoExtraTransferLeavesThePrimaryToTheSingleWithdrawal(boolean extraInStock) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            if (!extraInStock) f.player.inventory.setItem(10, new ItemStack(Items.GLASS, 2));
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            // Glass can be needed, but the only free space is already reserved for parking.
            var batch = f.singleHand(List.of(Items.GLASS, Items.OAK_PLANKS, Items.BRICK), 1, -1, park, false, List::of);
            assertAll(() -> assertNull(batch), () -> assertTrue(f.listener.packets.isEmpty()));
        }
    }

    @Test void parkingAndTakingLeaveAllRemaindersAloneWhenThereIsEnoughSpace() throws Exception {
        try (var f = new Fixture()) {
            f.menu.getSlot(f.hand).set(new ItemStack(Items.BIRCH_PLANKS, 3));
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var batch = f.singleHand(List.of(Items.GLASS), 1, -1, park, false, () -> fail("No extra space required"));
            assertNotNull(batch);
            f.finish(batch);
            assertTrue(f.player.inventory.getItem(14).is(Items.BIRCH_PLANKS));
            assertEquals(9, f.player.inventory.getItem(9).getCount());
            assertEquals(64, f.menu.getSlot(f.hand).getItem().getCount());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void parallelOptionalDrawsDoNotReturnLoansWhenThePrimaryFits(boolean spareLoan) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var loans = f.trackedReturns(spareLoan);
            var remainders = loans.stream().map(l -> f.player.inventory.getItem(l.playerInventorySlot).copy()).toList();
            f.player.inventory.setItem(1, new ItemStack(Items.OAK_LOG, 6));
            f.player.inventory.setItem(3, new ItemStack(Items.BRICKS, 4));
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var hands = List.of(f.menu.findSlot(f.player.inventory, 1).orElseThrow(),
                    f.menu.findSlot(f.player.inventory, 3).orElseThrow());

            var batch = PrintShulkerBatch.start(f.client, f.menu, List.of(Items.GLASS, Items.OAK_PLANKS),
                    0, 0, f.hand, 0, 9, park, false, () -> fail("Only the optional draws need room"), () -> hands);
            assertNull(batch);
            assertTrue(f.listener.packets.isEmpty());
            assertTrue(f.player.inventory.getItem(14).isEmpty());
            for (int i = 0; i < loans.size(); i++) {
                assertTrue(ItemStack.matches(remainders.get(i), f.player.inventory.getItem(loans.get(i).playerInventorySlot)));
                assertTrue(f.menu.getSlot(loans.get(i).sourceContainerSlot).getItem().isEmpty());
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyTheAdmittedWorkingHotbarSlotCanReturnInPlace(boolean workingSlot) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var entry = f.trackedReturns().getFirst();
            int at = workingSlot ? 2 : 7;
            f.player.inventory.setItem(at, f.player.inventory.getItem(10));
            f.player.inventory.setItem(10, new ItemStack(Items.DIAMOND_PICKAXE));
            entry.playerInventorySlot = at;
            var batch = f.singleHand(List.of(), 1, -1, -1, true, () -> List.of(entry));
            if (!workingSlot) {
                assertNull(batch);
                assertTrue(f.listener.packets.isEmpty());
                assertTrue(f.player.inventory.getItem(7).is(Items.RED_WOOL));
                assertTrue(f.player.inventory.getItem(2).is(Items.BIRCH_PLANKS));
            } else {
                assertNotNull(batch);
                f.finish(batch);
                assertTrue(f.player.inventory.getItem(2).is(Items.STONE));
                assertTrue(f.menu.getSlot(4).getItem().is(Items.RED_WOOL));
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fourNearbyDrawsShareTwoStagesOrTheWholePlanFallsBack(boolean rejectedSlot) throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var rawHands = List.of(0, 1, 3, 4);
            for (int hand : rawHands) f.player.inventory.setItem(hand, new ItemStack(Items.DIRT, 11));
            var rawParking = List.of(9, 14, 15, 16, 17);
            for (int slot : rawParking) f.player.inventory.setItem(slot, ItemStack.EMPTY);
            f.player.inventory.setItem(18, ItemStack.EMPTY);
            f.menu.getSlot(3).set(new ItemStack(Items.REDSTONE_TORCH, 8));
            f.menu.getSlot(4).set(new ItemStack(Items.REPEATER, 8));
            if (rejectedSlot) {
                var source = f.menu.getSlot(4);
                f.menu.slots.set(4, new net.minecraft.world.inventory.Slot(source.container, source.getContainerSlot(), 0, 0) {
                    @Override public boolean mayPickup(net.minecraft.world.entity.player.Player player) { return false; }
                });
            }
            var handSlots = rawHands.stream().map(raw -> f.menu.findSlot(f.player.inventory, raw).orElseThrow()).toList();
            var parking = rawParking.stream().map(raw -> f.menu.findSlot(f.player.inventory, raw).orElseThrow()).toList();
            var nearby = List.of(Items.GLASS, Items.OAK_PLANKS, Items.REDSTONE_TORCH, Items.REPEATER);
            var batch = PrintShulkerBatch.start(f.client, f.menu, List::of, 0, 0, f.hand,
                    0, 10, parking.getFirst(), false, () -> fail("These extra lanes must not force returns"), () -> handSlots, () -> nearby);
            if (rejectedSlot) {
                assertNull(batch);
                assertTrue(f.listener.packets.isEmpty(), "A candidate must not submit its partial plan");
                return;
            }
            assertNotNull(batch);
            assertEquals(parking, swapSourceSlots(f));
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            var sent = new ArrayList<>(parking);
            sent.addAll(List.of(0, 1, 2, 3, 4));
            assertEquals(sent, swapSourceSlots(f));
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(f.player.inventory.getItem(2).is(Items.STONE));
            for (int i = 0; i < rawHands.size(); i++) assertTrue(f.player.inventory.getItem(rawHands.get(i)).is(nearby.get(i)));
            assertTrue(f.player.inventory.getItem(18).isEmpty());
        }
    }

    private static List<Integer> swapSourceSlots(Fixture f) {
        return f.listener.packets.stream().filter(ServerboundContainerClickPacket.class::isInstance)
                .map(ServerboundContainerClickPacket.class::cast).filter(click -> click.containerInput() == ContainerInput.SWAP)
                .map(click -> (int) click.slotNum()).toList();
    }
}
//#endif
