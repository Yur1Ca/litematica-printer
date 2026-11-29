//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.get;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static org.junit.jupiter.api.Assertions.*;

class OrderedPressureBatchTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    private record Batch(OrderedStorageDrain drain, Connection network, OrderedStorageEntry first, OrderedStorageEntry other) {}

    private static Batch start(OrderedStorageMenuReuseTest.Fixture f) throws Exception {
        f.storage.reset();
        f.player.containerMenu = f.player.inventoryMenu;
        var box = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
        box.set(4, new ItemStack(Items.PISTON, 32));
        box.set(18, new ItemStack(Items.REDSTONE_TORCH, 16));
        f.borrow(box, 4, 10, 2);
        box.set(4, ItemStack.EMPTY);
        f.borrow(box, 18, 10, 3);
        var otherBox = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
        otherBox.set(6, new ItemStack(Items.GLASS, 7));
        f.borrow(otherBox, 6, 11, 4);
        var first = f.tracked().get(0);
        var second = f.tracked().get(1);
        var other = f.tracked().get(2);
        assertSame(first.origin, second.origin);
        assertNotSame(first.origin, other.origin);
        f.player.inventory.setItem(13, f.player.inventory.getItem(3));
        f.player.inventory.setItem(3, ItemStack.EMPTY);
        second.playerInventorySlot = 13;
        for (int i = 0; i < 36; i++) {
            if (f.player.inventory.getItem(i).isEmpty()) f.player.inventory.setItem(i, new ItemStack(Items.DIRT, 5));
        }
        f.player.inventory.setItem(0, new ItemStack(Items.FEATHER, 3));
        var network = new Connection(PacketFlow.CLIENTBOUND);
        set(f.connection, ClientCommonPacketListenerImpl.class, "connection", network);
        f.opened = new ShulkerBoxMenu(7, f.player.inventory);
        f.player.containerMenu = f.opened;
        assertTrue(first.origin.beginReturn(f.player, f.opened));
        f.session().schedule(first);
        var drain = (OrderedStorageDrain) get(f.storage, OrderedStorageController.class, "drain");
        int scratch = f.opened.findSlot(f.player.inventory, 0).orElseThrow();
        assertFalse(drain.startPressureBatch(f.client, f.opened, List.of(first, first), scratch));
        assertTrue(f.connection.packets.isEmpty(), "A repeated source would undo the first number-key swap");
        assertTrue(drain.startPressureBatch(f.client, f.opened, List.of(first, second), scratch));
        return new Batch(drain, network, first, other);
    }

    @org.junit.jupiter.api.Test void aLostReplyRefreshesOnlyTheReceiptAndEventuallyYieldsWithTheLedgerIntact() throws Exception {
        try (var f = new OrderedStorageMenuReuseTest.Fixture()) {
            var drain = start(f).drain();
            var tracked = List.copyOf(f.tracked());
            var pending = get(drain, OrderedStorageDrain.class, "pressureBatch");
            set(pending, ConfirmedMenuBatch.class, "sentAt", System.nanoTime() - 6_000_000_000L);
            f.storage.tick();
            f.storage.tick();
            assertTrue(drain.active());
            assertEquals(6, f.connection.packets.size(), "Two staged swaps and two receipt requests");
            assertEquals(2, actualSwaps(f));
            set(pending, ConfirmedMenuBatch.class, "sentAt", System.nanoTime() - 31_000_000_000L);
            f.storage.tick();
            assertFalse(drain.active());
            assertEquals(tracked, f.tracked());
            assertEquals(0, OrderedStoragePolicy.countEmptyInventorySlots(f.player));
            assertTrue(f.player.closed);
        }
    }

    @org.junit.jupiter.api.Test void replacingTheMenuRetainsUnconfirmedLoansAndNeverClosesTheNewWindow() throws Exception {
        try (var f = new OrderedStorageMenuReuseTest.Fixture()) {
            var drain = start(f).drain();
            var tracked = List.copyOf(f.tracked());
            var replacement = new ShulkerBoxMenu(8, f.player.inventory);
            f.player.containerMenu = replacement;
            f.storage.tick();
            assertFalse(drain.active(), "An already-sent cursor-free batch has no moves to undo on a replacement window");
            assertFalse(f.storage.onInventoryContent(7, f.snapshot(), ItemStack.EMPTY));
            assertSame(replacement, f.player.containerMenu);
            assertFalse(f.player.closed);
            assertEquals(tracked, f.tracked());
            assertEquals(2, actualSwaps(f), "The unopened second stage must not touch the replacement menu");
        }
    }

    private static long actualSwaps(OrderedStorageMenuReuseTest.Fixture f) {
        return f.connection.packets.stream().filter(p -> p instanceof ServerboundContainerClickPacket click
                && click.containerInput() == ContainerInput.SWAP && click.slotNum() >= 0).count();
    }

    private enum BoxUpdate { ON_CLOSE, IMMEDIATE, REPLACED, UNRELATED_MENU_CHANGE }

    @ParameterizedTest @CsvSource({"true,false,ON_CLOSE", "false,false,ON_CLOSE", "false,true,ON_CLOSE",
            "true,true,ON_CLOSE", "true,true,IMMEDIATE", "true,true,REPLACED", "true,true,UNRELATED_MENU_CHANGE"})
    void oneMenuReturnsOnlyConfirmedLoansAndCancellationStopsFurtherBoxWrites(boolean acceptFirst, boolean cancelInFlight,
                                                                               BoxUpdate update) throws Exception {
        try (var f = new OrderedStorageMenuReuseTest.Fixture()) {
            var batch = start(f);
            var first = batch.first();
            var other = batch.other();
            var drain = batch.drain();
            var network = batch.network();
            var second = f.tracked().get(1);
            if (cancelInFlight) f.storage.cancelDrain();
            var server = new ArrayList<>(f.snapshot());
            assertEquals(0, OrderedStoragePolicy.countEmptyInventorySlots(f.player), "Dispatch does not predict free space");
            int processed = 0, touchesFirst = 0, touchesSecond = 0;
            for (int stage = 0; stage < 4 && drain.active(); stage++) {
                int markers = 0, snapshots = 0;
                while (processed < f.connection.packets.size()) {
                    var packet = f.connection.packets.get(processed++);
                    if (packet instanceof ServerboundContainerClickPacket click) {
                        if (click.slotNum() < 0) { snapshots++; continue; }
                        assertEquals(ContainerInput.SWAP, click.containerInput());
                        if (click.slotNum() == 4) {
                            touchesFirst++;
                            if (!acceptFirst) continue;
                        }
                        if (click.slotNum() == 18) touchesSecond++;
                        int hot = f.opened.findSlot(f.player.inventory, click.buttonNum()).orElseThrow();
                        Collections.swap(server, click.slotNum(), hot);
                    } else if (packet instanceof ServerboundClientCommandPacket) {
                        InventoryRecoveryFence.sent(network, packet);
                        markers++;
                    }
                }
                assertEquals(1, markers);
                assertEquals(1, snapshots);
                if (stage == 0 && update != BoxUpdate.ON_CLOSE) {
                    var box = server.get(f.opened.findSlot(f.player.inventory, 10).orElseThrow());
                    if (update == BoxUpdate.UNRELATED_MENU_CHANGE) server.set(8, new ItemStack(Items.COAL));
                    else if (update == BoxUpdate.REPLACED) box.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                            net.minecraft.network.chat.Component.literal("Other box"));
                    else saveBox(box, server);
                }
                f.opened.initializeContents(2 + stage, server, ItemStack.EMPTY);
                f.storage.onInventoryContent(7, server, ItemStack.EMPTY);
                assertEquals(3, f.tracked().size(), "The snapshot alone cannot retire a borrowed stack");
                InventoryRecoveryFence.received(network);
                f.storage.tick();
            }
            assertFalse(drain.active());
            boolean returnedSecond = acceptFirst && !cancelInFlight;
            assertEquals(1, touchesFirst, "A correction must never replay a box write");
            assertEquals(returnedSecond ? 1 : 0, touchesSecond);
            assertEquals(!acceptFirst ? List.of(first, second, other) : returnedSecond ? List.of(other) : List.of(second, other), f.tracked());
            assertEquals((acceptFirst ? 1 : 0) + (returnedSecond ? 1 : 0), OrderedStoragePolicy.countEmptyInventorySlots(f.player));
            assertEquals(returnedSecond ? 16 : 0, f.opened.getSlot(18).getItem().getCount());
            if (returnedSecond) assertTrue(f.player.inventory.getItem(13).isEmpty());
            else assertTrue(ItemStack.matches(new ItemStack(Items.REDSTONE_TORCH, 16), f.player.inventory.getItem(13)));
            assertEquals(acceptFirst ? 32 : 0, f.opened.getSlot(4).getItem().getCount());
            assertTrue(ItemStack.matches(new ItemStack(Items.FEATHER, 3), f.player.inventory.getItem(0)));
            assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 7), f.player.inventory.getItem(4)));
            assertTrue(f.opened.getCarried().isEmpty());
            assertEquals(processed, f.connection.packets.size());
            if (acceptFirst && cancelInFlight) {
                saveBox(f.player.inventory.getItem(10), server);
                boolean original = update == BoxUpdate.ON_CLOSE || update == BoxUpdate.IMMEDIATE;
                assertEquals(original ? 10 : -1, StoppedWorkReturns.originalBoxSlot(second, f.player));
                // Even transiently changing the box must not authorize its sibling loan's new snapshot.
                assertEquals(original, second.origin.matchesContents(server.subList(0, 27)));
                if (original) finishAfterStop(f, second);
            }
        }
    }

    private static void saveBox(ItemStack box, List<ItemStack> menu) {
        box.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(menu.subList(0, 27)));
    }

    private static void finishAfterStop(OrderedStorageMenuReuseTest.Fixture f, OrderedStorageEntry second) throws Exception {
        var work = me.aleksilassila.litematica.printer.config.Configs.Core.WORK_SWITCH;
        boolean previous = work.getBooleanValue();
        try {
            f.player.inventory.setItem(4, ItemStack.EMPTY); // The glass from the other box was used.
            work.setBooleanValue(false);
            assertTrue(f.storage.beginStoppedReturns(false, -1));
            int open = f.connection.packets.size();
            for (int i = 0; i < 5 && f.connection.packets.size() == open; i++) {
                f.level.tick++;
                f.adapter.tick();
            }
            assertEquals(10, f.click(open).slotNum());
            f.opened = new ShulkerBoxMenu(8, f.player.inventory);
            f.player.containerMenu = f.opened;
            f.adapter.onContainerOpen(8, net.minecraft.world.inventory.MenuType.SHULKER_BOX);
            var contents = OrderedStorageStacks.snapshotShulker(f.player.inventory.getItem(10));
            for (int i = 0; i < contents.size(); i++) f.opened.getSlot(i).set(contents.get(i));
            f.reply(f.opened, 1, f.snapshot(), ItemStack.EMPTY);
            for (int slot : List.of(f.opened.findSlot(f.player.inventory, second.playerInventorySlot).orElseThrow(), 18)) {
                var click = f.click(++open);
                assertEquals(slot, click.slotNum());
                f.opened.clicked(slot, click.buttonNum(), click.containerInput(), f.player);
                f.reply(f.opened, f.opened.getStateId() + 1, f.snapshot(), f.opened.getCarried().copy());
            }
            assertEquals(16, f.opened.getSlot(18).getItem().getCount());
            assertTrue(f.player.inventory.getItem(13).isEmpty());
            assertFalse(f.tracked().contains(second));
        } finally {
            work.setBooleanValue(previous);
        }
    }
}
//#endif
