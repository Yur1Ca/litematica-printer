//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.config.Configs;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.HashedPatchMap;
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
            var box = new ItemStack(Items.BLUE_SHULKER_BOX);
            var initial = new ArrayList<>(menu.slots.subList(0, 27).stream().map(s -> s.getItem().copy()).toList());
            initial.set(4, new ItemStack(Items.RED_WOOL, 10));
            initial.set(5, new ItemStack(Items.YELLOW_WOOL, 8));
            box.set(net.minecraft.core.component.DataComponents.CONTAINER,
                    net.minecraft.world.item.component.ItemContainerContents.fromItems(initial));
            var tracked = new ArrayList<OrderedStorageEntry>();
            var prior = OrderedStorageTracking.record(tracked, menu, initial.get(4), box, 4, 9, 10, 1);
            assertNotNull(prior.origin);
            OrderedStorageTracking.record(tracked, menu, initial.get(5), box, 5, 9, 11, 1, prior.origin);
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

    @Test void perStackPrefetchSkipsSmallSourcesAndIgnoresProtectedLooseStacks() throws Exception {
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        try (var f = new Fixture()) {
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
        }
    }

    @Test void perStackPrefetchDoesNotReturnProtectedStacksToMakeRoom() throws Exception {
        boolean old = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(true);
            f.fillPack();
            f.menu.getSlot(f.hand).set(ItemStack.EMPTY);
            assertNull(f.singleHand(List.of(Items.GLASS), 1, -1, -1, false,
                    () -> fail("Prefetch must not request returns")));
            assertTrue(f.listener.packets.isEmpty());
        } finally {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(old);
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

    @Test void parkingAndAnExtraDrawUseOnlyOneEmptySlotAndOnlyOneNecessaryReturn() throws Exception {
        try (var f = new Fixture()) {
            f.fillPack();
            var tracked = f.trackedReturns();
            f.player.inventory.setItem(14, ItemStack.EMPTY);
            int park = f.menu.findSlot(f.player.inventory, 14).orElseThrow();
            var batch = f.singleHand(List.of(Items.GLASS), 1, -1, park, false, () -> tracked);
            assertNotNull(batch);
            f.finish(batch);
            assertTrue(f.player.inventory.getItem(14).is(Items.BIRCH_PLANKS));
            assertTrue(f.player.inventory.getItem(10).is(Items.GLASS));
            assertEquals(9, f.player.inventory.getItem(10).getCount());
            assertTrue(f.menu.getSlot(4).getItem().is(Items.RED_WOOL));
            assertTrue(f.menu.getSlot(5).getItem().isEmpty());
            assertEquals(7, f.player.inventory.getItem(11).getCount());
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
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
}
//#endif
