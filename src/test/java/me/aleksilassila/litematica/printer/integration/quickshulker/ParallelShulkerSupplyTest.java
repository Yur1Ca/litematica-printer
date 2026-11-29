//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class ParallelShulkerSupplyTest {
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    private static int bar(PrintShulkerBatchTest.Fixture f, int slot) {
        return f.menu.findSlot(f.player.inventory, slot).orElseThrow();
    }

    private static Set<Integer> pendingBoxWrites(PrintShulkerBatchTest.Fixture f) {
        return f.listener.packets.subList(f.appliedPackets, f.listener.packets.size()).stream()
                .filter(ServerboundContainerClickPacket.class::isInstance).map(ServerboundContainerClickPacket.class::cast)
                .filter(p -> p.containerInput() == ContainerInput.SWAP && p.slotNum() >= 0 && p.slotNum() < 27)
                .map(p -> (int) p.slotNum()).collect(Collectors.toSet());
    }

    @Test void threeEmptyPermittedHandsTakeThreeDifferentStacksWithOneReceipt() throws Exception {
        try (var f = new PrintShulkerBatchTest.Fixture()) {
            var batch = PrintShulkerBatch.start(f.client, f.menu, List.of(Items.GLASS, Items.OAK_PLANKS),
                    0, 0, f.hand, 0, 9, -1, false, List::of, () -> List.of(bar(f, 1), bar(f, 3)));
            assertNotNull(batch);
            assertEquals(Set.of(0, 1, 2), pendingBoxWrites(f));
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(f.menu.getSlot(f.hand).getItem().is(Items.STONE));
            assertEquals(Set.of(Items.GLASS, Items.OAK_PLANKS),
                    Set.of(f.player.inventory.getItem(1).getItem(), f.player.inventory.getItem(3).getItem()));
        }
    }

    private static PrintShulkerBatch startFull(PrintShulkerBatchTest.Fixture f) {
        f.fillPack();
        var entries = f.trackedReturns();
        f.player.inventory.setItem(1, new ItemStack(Items.OAK_LOG, 6));
        var batch = PrintShulkerBatch.start(f.client, f.menu, List.of(Items.GLASS), 1, 0, f.hand, 0,
                9, -1, true, () -> entries, () -> List.of(bar(f, 1)));
        assertNotNull(batch);
        return batch;
    }

    @Test void twoOccupiedHandsReturnTheirLoansTogetherBeforeDrawingFromTheSameBox() throws Exception {
        try (var f = new PrintShulkerBatchTest.Fixture()) {
            var batch = startFull(f);
            assertEquals(Set.of(), pendingBoxWrites(f));
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(Set.of(4, 5), pendingBoxWrites(f));
            assertEquals(ConfirmedMenuBatch.Result.WAITING, f.reply(batch.transaction));
            assertEquals(Set.of(0, 1), pendingBoxWrites(f));
            assertEquals(ConfirmedMenuBatch.Result.CONFIRMED, f.reply(batch.transaction));
            assertTrue(ItemStack.matches(new ItemStack(Items.RED_WOOL, 5), f.menu.getSlot(4).getItem()));
            assertTrue(ItemStack.matches(new ItemStack(Items.YELLOW_WOOL, 7), f.menu.getSlot(5).getItem()));
            assertTrue(ItemStack.matches(new ItemStack(Items.GLASS, 9), f.player.inventory.getItem(1)));
            assertTrue(ItemStack.matches(new ItemStack(Items.STONE, 64), f.menu.getSlot(f.hand).getItem()));
            var parked = List.of(f.player.inventory.getItem(10), f.player.inventory.getItem(11));
            assertTrue(parked.stream().anyMatch(s -> ItemStack.matches(new ItemStack(Items.BIRCH_PLANKS, 3), s)));
            assertTrue(parked.stream().anyMatch(s -> ItemStack.matches(new ItemStack(Items.OAK_LOG, 6), s)));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cancellationOrACorrectedLoanStopsBothPendingBoxWrites(boolean cancel) throws Exception {
        try (var f = new PrintShulkerBatchTest.Fixture()) {
            var batch = startFull(f);
            if (cancel) batch.transaction.cancelRemaining();
            else f.player.inventory.setItem(11, new ItemStack(Items.NETHERITE_HOE));
            var result = ConfirmedMenuBatch.Result.WAITING;
            for (int stage = 0; stage < 3 && result == ConfirmedMenuBatch.Result.WAITING; stage++) {
                assertEquals(Set.of(), pendingBoxWrites(f), "Only a confirmed inverse between player slots can follow");
                result = f.reply(batch.transaction);
            }
            assertEquals(ConfirmedMenuBatch.Result.CHANGED, result);
            assertTrue(f.menu.getSlot(4).getItem().isEmpty());
            assertTrue(f.menu.getSlot(5).getItem().isEmpty());
            assertEquals(64, f.menu.getSlot(0).getItem().getCount());
            assertEquals(9, f.menu.getSlot(1).getItem().getCount());
            assertTrue(f.menu.getCarried().isEmpty());
            if (cancel) {
                assertTrue(ItemStack.matches(new ItemStack(Items.RED_WOOL, 5), f.player.inventory.getItem(10)));
                assertTrue(ItemStack.matches(new ItemStack(Items.YELLOW_WOOL, 7), f.player.inventory.getItem(11)));
                assertTrue(ItemStack.matches(new ItemStack(Items.OAK_LOG, 6), f.player.inventory.getItem(1)));
                assertTrue(ItemStack.matches(new ItemStack(Items.BIRCH_PLANKS, 3), f.menu.getSlot(f.hand).getItem()));
            } else {
                assertTrue(f.menu.slots.stream().anyMatch(slot -> slot.container == f.player.inventory
                        && slot.getItem().is(Items.NETHERITE_HOE)));
            }
        }
    }
}
//#endif
