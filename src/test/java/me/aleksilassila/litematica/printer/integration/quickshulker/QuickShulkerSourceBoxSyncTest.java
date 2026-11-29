//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.*;

class QuickShulkerSourceBoxSyncTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    private record SlotReply(int index, ItemStack stack) { }

    private static final class MenuReplies extends Replies {
        final List<SlotReply> changes = new ArrayList<>();
        List<ItemStack> snapshot;

        @Override public void sendInitialData(AbstractContainerMenu menu, List<ItemStack> items, ItemStack cursor, int[] data) {
            snapshot = items.stream().map(ItemStack::copy).toList();
        }

        @Override public void sendSlotChange(AbstractContainerMenu menu, int slot, ItemStack stack) {
            changes.add(new SlotReply(slot, stack.copy()));
        }
    }

    @Test void closeOnlyBoxWaitsForItsInventorySlotWhileOtherBoxesRemainUsable() throws Exception {
        try (var f = new ConfirmationAdvanceTest.Fixture(false)) {
            var session = confirmedPluginWrite(f);
            var write = session.pendingWrite(f.player, 10);
            assertNotNull(write);
            assertTrue(write.waiting(f.player));
            var contents = fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(write.updated, 27);
            assertEquals(8, contents.get(0).getCount());
            assertTrue(contents.get(1).isEmpty());
            assertNull(session.pendingWrite(f.player, 11), "Another box can be opened in the same tick");
            session.playerInventorySnapshot();
            assertNotNull(session.pendingWrite(f.player, 10), "An unsolicited earlier baseline is insufficient");
            f.player.tickCount += 12;
            f.player.inventory.setItem(10, write.updated.copy());
            assertNull(session.pendingWrite(f.player, 10));

            session.begin(f.player.inventory.getItem(10), true);
            session.opened(8, MenuType.GENERIC_9x3);
            var wrong = new ArrayList<>(f.contents());
            wrong.set(0, new ItemStack(Items.DIRT));
            assertFalse(session.confirm(8, wrong, ItemStack.EMPTY));
            assertTrue(session.confirm(8, f.contents(), ItemStack.EMPTY));
        }
    }

    @Test void missingCloseUpdateRefreshesOnceThenReleasesTheMaterialWait() throws Exception {
        try (var f = new ConfirmationAdvanceTest.Fixture(false)) {
            var session = confirmedPluginWrite(f);
            var transport = allocate(net.minecraft.network.Connection.class);
            CancelledSwapLifecycleTest.set(f.connection, ClientCommonPacketListenerImpl.class, "connection", transport);
            f.connection.beforeSend = packet -> InventoryRecoveryFence.sent(transport, packet);
            int before = f.clicks().size();
            f.player.tickCount += 20;
            assertTrue(session.pendingWrite(f.player, 10).waiting(f.player));
            session.pendingWrite(f.player, 10);
            assertEquals(before + 1, f.clicks().size());
            assertEquals(-1, f.clicks().getLast().slotNum());
            session.playerInventorySnapshot();
            assertNotNull(session.pendingWrite(f.player, 10), "A snapshot sent before our refresh can arrive after we requested it");
            assertInstanceOf(ServerboundClientCommandPacket.class, f.connection.packets.get(f.connection.packets.size() - 2));
            InventoryRecoveryFence.received(transport);
            f.player.tickCount += 20;
            assertFalse(session.pendingWrite(f.player, 10).waiting(f.player));
            assertEquals(before + 1, f.clicks().size());
            session.playerInventorySnapshot();
            assertNull(session.pendingWrite(f.player, 10), "A fresh full server reply may confirm a rolled-back save");
        }
    }

    @Test void changedOffhandSourceParksInMainInventoryBeforeAnUnconfiguredHotbarSlot() throws Exception {
        try (var f = new ConfirmationAdvanceTest.Fixture(false)) {
            fi.dy.masa.litematica.util.InventoryUtils.setPickBlockableSlots("1,2,3,4,5");
            var entry = new OrderedStorageEntry(new ItemStack(Items.STONE, 8), ItemStack.EMPTY, 0, 10, 40, 0);
            entry.offhandSource = 12;
            entry.previousOffhand = new ItemStack(Items.SHIELD);
            f.player.inventory.setItem(40, new ItemStack(Items.STONE, 2));
            for (int i = 0; i < 5; i++) f.player.inventory.setItem(i, new ItemStack(Items.DIRT));
            f.player.inventory.setItem(12, new ItemStack(Items.APPLE));
            assertEquals(9, OrderedOffhandReturn.destination(f.player, entry));
            f.player.inventory.setItem(12, new ItemStack(Items.SHIELD));
            assertEquals(12, OrderedOffhandReturn.destination(f.player, entry), "Restore a verified original exchange first");
        }
    }

    private static QuickShulkerContainerSession confirmedPluginWrite(ConfirmationAdvanceTest.Fixture f) {
        var session = new QuickShulkerContainerSession();
        var bricks = new ItemStack(Items.BRICKS, 8);
        var wool = new ItemStack(Items.WHITE_WOOL, 9);
        var box = QuickShulkerQueryFixture.box(bricks, wool);
        f.player.inventory.setItem(10, box);
        f.menu.getSlot(0).set(bricks.copy());
        f.menu.getSlot(1).set(wool.copy());
        session.begin(box, true);
        session.opened(7, MenuType.GENERIC_9x3);
        assertTrue(session.confirm(7, f.contents(), ItemStack.EMPTY));
        session.bindOwnedMenu(f.client);
        f.menu.getSlot(1).set(ItemStack.EMPTY);
        session.recordConfirmedWrite(10);
        f.player.closeContainer();
        session.reset();
        return session;
    }

    @ParameterizedTest @CsvSource({"35,false", "8,false", "8,true"})
    void nextOpenSeesTheUpdatedBoxEvenWhenItIsBroadcastAfterTheHotbar(int boxSlot, boolean saveOnClose) throws Exception {
        try (var client = new ConfirmationAdvanceTest.Fixture(false, false, boxSlot)) {
            var player = allocate(AuditPlayer.class);
            player.levelForAudit = allocate(AuditLevel.class);
            var inventory = new Inventory(player, new EntityEquipment());
            player.inventoryForAudit = inventory;
            var box = client.player.inventory.getItem(boxSlot).copy();
            inventory.setItem(boxSlot, box);
            var inventoryMenu = new InventoryMenu(inventory, false, player);
            var inventoryReplies = new MenuReplies();
            inventoryMenu.setSynchronizer(inventoryReplies);
            SimpleContainer boxInventory = saveOnClose ? new SimpleContainer(27)
                    : new net.kyrptonaught.quickshulker.api.ItemStackInventory(box, 27);
            if (saveOnClose) boxInventory.setItem(0, new ItemStack(Items.STONE, 64));
            var server = new ShulkerBoxMenu(7, inventory, boxInventory);
            var replies = new MenuReplies();
            server.setSynchronizer(replies);
            replies.snapshot = null;

            var click = client.clicks().getFirst();
            server.suppressRemoteUpdates();
            server.clicked(click.slotNum(), click.buttonNum(), click.containerInput(), player);
            server.setRemoteCarried(HashedStack.EMPTY);
            server.resumeRemoteUpdates();
            if (click.stateId() == server.getStateId()) server.broadcastChanges();
            else server.broadcastFullState();
            assertTrue(boxInventory.getItem(0).isEmpty());
            assertEquals(!saveOnClose, fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(box, 27).getFirst().isEmpty());

            if (replies.snapshot != null) {
                client.menu.initializeContents(1, replies.snapshot, ItemStack.EMPTY);
                client.content(replies.snapshot, ItemStack.EMPTY);
            }
            for (var change : replies.changes) {
                // Vanilla ignores slot updates for a menu that was already closed by a preceding reply.
                if (client.player.containerMenu == client.menu) client.slot(change.index(), change.stack());
            }
            assertTrue(client.player.closed);
            assertEquals(64, client.player.inventory.getItem(2).getCount());

            // Some plugins save the box only on close. That change is still due in inventoryMenu.
            if (saveOnClose) box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(boxInventory.getItems()));
            // ServerPlayer.doCloseContainer carries the old menu's remote slot state across the close.
            inventoryMenu.transferState(server);
            inventoryMenu.broadcastChanges();
            assertEquals(saveOnClose ? 1 : 0, inventoryReplies.changes.size(),
                    "Only a box changed after the last menu broadcast is resent on close");
            for (var change : inventoryReplies.changes) client.player.inventoryMenu.getSlot(change.index()).set(change.stack());

            var next = new QuickShulkerContainerSession();
            next.begin(client.player.inventory.getItem(boxSlot), false);
            next.opened(8, MenuType.SHULKER_BOX);
            assertTrue(next.confirm(8, server.slots.stream().map(s -> s.getItem().copy()).toList(), ItemStack.EMPTY),
                    "The next real box menu must still match the client box after extraction");
        }
    }
}
//#endif
