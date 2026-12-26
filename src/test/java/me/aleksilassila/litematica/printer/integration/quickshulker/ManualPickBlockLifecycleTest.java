//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import me.aleksilassila.litematica.printer.testsupport.UnsafeTestAccess;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.integration.inventory.ManualEasyPlace;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.PlayerInventoryProvider;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.mods.QuickShulkerBridge;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static org.junit.jupiter.api.Assertions.*;

class ManualPickBlockLifecycleTest {
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    static class Fixture extends PickBlockInventoryExclusionTest.Fixture {
        private final Object previousInventoryClient;

        Fixture() throws Exception {
            CancelledSwapLifecycleTest.set(player, net.minecraft.world.entity.LivingEntity.class,
                    "equipment", new net.minecraft.world.entity.EntityEquipment());
            previousInventoryClient = CancelledSwapLifecycleTest.get(null, InventoryUtils.class, "client");
            setInventoryClient(client);
        }

        private static void setInventoryClient(Object client) throws Exception {
            var field = InventoryUtils.class.getDeclaredField("client");
            UnsafeTestAccess.setStaticReference(field, client);
        }

        @Override public void close() throws Exception {
            try { setInventoryClient(previousInventoryClient); } finally { super.close(); }
        }
    }

    private static CallbackInfoReturnable<InteractionResult> easyPlace(ItemStack stack) throws Exception {
        var type = Class.forName("me.aleksilassila.litematica.printer.mixin.printer.litematica.MixinEasyPlaceUtils");
        var method = type.getDeclaredMethod("litematicaPrinter$restock", CallbackInfoReturnable.class, ItemStack.class,
                net.minecraft.core.BlockPos.class, net.minecraft.world.level.block.state.BlockState.class);
        method.setAccessible(true);
        var callback = new CallbackInfoReturnable<InteractionResult>("handleEasyPlace", true);
        method.invoke(null, callback, stack, net.minecraft.core.BlockPos.ZERO, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        return callback;
    }

    static class CountingInventory extends Inventory {
        int searches;
        int mainStackReads;
        int readsOfUnrelatedSlot;
        CountingInventory(Player player, EntityEquipment equipment) { super(player, equipment); }
        @Override public int findSlotMatchingItem(ItemStack stack) {
            searches++;
            return super.findSlotMatchingItem(stack);
        }
        @Override public NonNullList<ItemStack> getNonEquipmentItems() {
            mainStackReads++;
            return super.getNonEquipmentItems();
        }
        @Override public ItemStack getItem(int slot) {
            if (slot == 12) readsOfUnrelatedSlot++;
            return super.getItem(slot);
        }
    }

    static class PickMode extends MiningInteractionRegressionTest.GameMode {
        int swaps, source, selections, lastSentSlot;
        @Override public void litematica_printer$recordSentHotbarSlot(int slot) {
            selections++;
            lastSentSlot = slot;
        }
        @Override public void handleContainerInput(int id, int slot, int button, ContainerInput input, Player player) {
            assertEquals(player.inventoryMenu.containerId, id);
            assertSame(ContainerInput.SWAP, input);
            swaps++;
            source = slot;
            player.inventoryMenu.clicked(slot, button, input, player);
        }
    }

    static class RealPick extends Fixture {
        final CountingInventory stock = new CountingInventory(player, handEquipment);
        final PickMode mode = QuickShulkerPacketContractTest.allocate(PickMode.class);
        RealPick() throws Exception {
            player.inventory = stock;
            CancelledSwapLifecycleTest.set(client.level, net.minecraft.world.level.Level.class, "isClientSide", true);
            CancelledSwapLifecycleTest.set(player, net.minecraft.world.entity.Entity.class, "level", client.level);
            CancelledSwapLifecycleTest.set(player, net.minecraft.world.entity.LivingEntity.class, "equipment", handEquipment);
            CancelledSwapLifecycleTest.set(player, Player.class, "inventoryMenu", new InventoryMenu(stock, true, player));
            player.containerMenu = player.inventoryMenu;
            client.gameMode = mode;
            CancelledSwapLifecycleTest.set(runtime, PrinterRuntime.class, "materialRequests",
                    new MaterialRequestCoordinator(List.of(new PlayerInventoryProvider(client), external, next)));
        }
        boolean pick(ItemStack stack) {
            stock.readsOfUnrelatedSlot = 0;
            return QuickShulkerBridge.handleRealPickBlock(client, stack);
        }
        List<Integer> sentHotbarSlots() {
            return connection.packets.stream().filter(ServerboundSetCarriedItemPacket.class::isInstance)
                    .map(packet -> ((ServerboundSetCarriedItemPacket) packet).getSlot()).toList();
        }
    }

    @ParameterizedTest @ValueSource(ints = {4, 16, Inventory.SLOT_OFFHAND})
    void realPickSelectsTheMatchedStackAfterOneSearch(int source) throws Exception {
        try (var f = new RealPick()) {
            var wanted = new ItemStack(Items.WHITE_BANNER);
            wanted.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("target"));
            f.stock.setItem(0, new ItemStack(Items.WHITE_BANNER));
            f.stock.setItem(source, wanted.copy());
            assertTrue(f.pick(wanted));
            assertEquals(1, f.stock.searches);
            assertEquals(0, f.stock.readsOfUnrelatedSlot);
            assertTrue(ItemStack.isSameItemSameComponents(wanted, f.stock.getItem(f.stock.getSelectedSlot())));
            assertEquals(1, f.mode.selections);
            assertEquals(f.stock.getSelectedSlot(), f.mode.lastSentSlot);
            assertEquals(List.of(f.mode.lastSentSlot), f.sentHotbarSlots());
            assertEquals(source == 4 ? 0 : 1, f.mode.swaps);
            if (source != 4) assertEquals(source == Inventory.SLOT_OFFHAND ? InventoryMenu.SHIELD_SLOT : source, f.mode.source);
            assertTrue(f.external.sent.isEmpty());
            assertEquals(0, f.next.calls);
        }
    }

    @Test void sameTickPickBackToTheOriginalSlotRecordsBothSentSelections() throws Exception {
        try (var f = new RealPick()) {
            var wanted = new ItemStack(Items.STONE);
            f.stock.setItem(0, wanted);
            InventoryUtils.setHotbarSlot(4, f.stock);
            assertTrue(f.pick(wanted));
            assertTrue(f.pick(wanted));
            assertEquals(List.of(4, 0), f.sentHotbarSlots());
            assertEquals(2, f.mode.selections);
            assertEquals(0, f.mode.lastSentSlot);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void missingRealPickChecksLooseStockOnceAndHonorsTheProviderSwitch(boolean enabled) throws Exception {
        try (var f = new RealPick()) {
            f.external.enabled = enabled;
            Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            var stone = new ItemStack(Items.STONE);
            assertEquals(enabled, f.pick(stone));
            assertEquals(1, f.stock.searches);
            assertEquals(0, f.stock.readsOfUnrelatedSlot, "The first provider dispatch already knows loose stock is absent");
            if (enabled) {
                assertTrue(f.pick(stone));
                assertTrue(f.pick(new ItemStack(Items.DIRT)));
                assertEquals(1, f.stock.searches);
            }
            assertEquals(enabled ? List.of(Items.STONE) : List.of(), f.external.sent);
            assertEquals(enabled ? 0 : 1, f.next.calls);
            assertEquals(0, f.mode.swaps);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void missingOrdinaryPickScansOnceThenChecksForDeliveryOnLaterTicks(boolean realPick) throws Exception {
        try (var f = new RealPick()) {
            var stone = new ItemStack(Items.STONE);
            f.stock.readsOfUnrelatedSlot = 0;
            f.stock.mainStackReads = 0;
            assertTrue(realPick ? f.pick(stone)
                    : easyPlace(stone).isCancelled());
            assertEquals(1, f.stock.searches, "Only the input checks loose stock before dispatch");
            assertEquals(0, f.stock.mainStackReads);
            assertEquals(0, f.stock.readsOfUnrelatedSlot);
            var requests = f.runtime.materialRequests();
            long token = requests.activeToken();
            assertNotEquals(0, token);
            requests.tick();
            assertEquals(token, requests.activeToken());
            assertEquals(1, f.stock.mainStackReads, "Exact delivery checks read the main stack list directly");
            assertEquals(1, f.stock.searches);
            assertEquals(0, f.stock.readsOfUnrelatedSlot);
            f.stock.setItem(2, stone);
            requests.tick();
            assertFalse(requests.isBusy());
            assertTrue(requests.wasPickDelivered(token));
            assertEquals(List.of(Items.STONE), f.external.sent);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void plainSchematicMaterialRejectsNamedStockUntilAPlainStackArrives(boolean useEasyPlace) throws Exception {
        try (var f = new RealPick()) {
            var plain = new ItemStack(Items.WHITE_BANNER);
            var named = plain.copy();
            named.set(DataComponents.CUSTOM_NAME, Component.literal("keep"));
            f.stock.setItem(0, named);
            assertTrue(useEasyPlace ? easyPlace(plain).isCancelled() : QuickShulkerBridge.handlePickBlock(f.player, plain));
            var requests = f.runtime.materialRequests();
            long token = requests.activePickToken(plain);
            assertNotEquals(0, token);
            assertEquals(0, requests.activePickToken(named));
            requests.tick();
            assertEquals(token, requests.activeToken());
            f.stock.setItem(2, new ItemStack(Items.WHITE_BANNER, 10));
            requests.tick();
            assertTrue(requests.wasPickDelivered(token));
            assertEquals(2, f.stock.getSelectedSlot());
            assertSame(named, f.stock.getItem(0));
        }
    }

    @Test void plainBuildItemMayUseTheExactOffhandButNotANamedMainHand() throws Exception {
        try (var f = new RealPick()) {
            var plain = new ItemStack(Items.WHITE_BANNER);
            var named = plain.copy();
            named.set(DataComponents.CUSTOM_NAME, Component.literal("keep"));
            f.stock.setItem(0, named);
            f.handEquipment.set(EquipmentSlot.MAINHAND, named);
            assertTrue(ItemStack.isSameItemSameComponents(named, f.player.getMainHandItem()));
            assertNull(ManualEasyPlace.verifiedHand(InteractionHand.MAIN_HAND, plain));
            f.handEquipment.set(EquipmentSlot.OFFHAND, plain.copy());
            assertFalse(QuickShulkerBridge.handlePickBlock(f.player, plain));
            assertFalse(easyPlace(plain).isCancelled());
            assertTrue(f.external.sent.isEmpty());
            assertSame(InteractionHand.OFF_HAND, ManualEasyPlace.verifiedHand(InteractionHand.MAIN_HAND, plain));
        }
    }

    @Test void aGenericToolStillAcceptsWear() throws Exception {
        try (var f = new RealPick()) {
            var required = new ItemStack(Items.FLINT_AND_STEEL);
            var worn = required.copy();
            worn.setDamageValue(3);
            f.stock.setItem(0, worn);
            f.handEquipment.set(EquipmentSlot.MAINHAND, worn);
            assertFalse(easyPlace(required).isCancelled());
            assertSame(InteractionHand.MAIN_HAND, ManualEasyPlace.verifiedHand(InteractionHand.MAIN_HAND, required));
            assertTrue(f.external.sent.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void realPickCompletesOnlyAfterTheExactLooseStackArrives(boolean equippedPumpkin) throws Exception {
        try (var f = new RealPick()) {
            var wanted = new ItemStack(equippedPumpkin ? Items.CARVED_PUMPKIN : Items.WHITE_BANNER);
            var other = wanted.copy();
            if (equippedPumpkin) f.handEquipment.set(net.minecraft.world.entity.EquipmentSlot.HEAD, other);
            else {
                other.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("keep"));
                f.stock.setItem(11, other);
            }
            assertTrue(f.pick(wanted));
            var requests = f.runtime.materialRequests();
            long token = requests.activeToken();
            assertNotEquals(0, token);
            for (int i = 0; i < 3; i++) requests.tick();
            assertEquals(token, requests.activeToken());
            assertTrue(f.pick(wanted));
            f.stock.setItem(2, wanted.copy());
            requests.tick();
            assertTrue(requests.wasPickDelivered(token));
            assertEquals(2, f.stock.getSelectedSlot());
            assertEquals(List.of(wanted.getItem()), f.external.sent);
            assertEquals(0, f.next.calls);
        }
    }

    @Test void aStackOnTheCursorBlocksRealPickBeforeAnySearchOrSwap() throws Exception {
        try (var f = new RealPick()) {
            var cursor = new ItemStack(Items.DIRT);
            f.player.inventoryMenu.setCarried(cursor);
            f.stock.setItem(16, new ItemStack(Items.STONE));
            assertTrue(f.pick(new ItemStack(Items.STONE)));
            assertSame(cursor, f.player.inventoryMenu.getCarried());
            assertEquals(0, f.stock.searches);
            assertEquals(0, f.mode.swaps);
            assertTrue(f.external.sent.isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void rewrittenEasyPlaceWaitsForMaterialsRegardlessOfPrinterSwitches(boolean work, boolean print) throws Exception {
        boolean oldPrint = Configs.Core.PRINT.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Core.WORK_SWITCH.setBooleanValue(work);
            Configs.Core.PRINT.setBooleanValue(print);
            var callback = easyPlace(new ItemStack(Items.STONE));
            assertTrue(callback.isCancelled(), "Do not run native picking or placement while acquisition is pending");
            assertSame(InteractionResult.FAIL, callback.getReturnValue());
            assertEquals(List.of(Items.STONE), f.external.sent);
            long token = f.coordinator.activeToken();
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            Configs.Core.PRINT.setBooleanValue(false);
            for (String owner : List.of("print", "fill", "fluid", "mine", "cover", "bedrock")) f.coordinator.cancelOwner(owner);
            for (int tick = 0; tick < 60; tick++) {
                f.coordinator.tick();
                assertTrue(easyPlace(new ItemStack(Items.STONE)).isCancelled());
                assertEquals(token, f.coordinator.activeToken(), "Feature cancellation must not replace a manual token");
                assertTrue(f.broker.isResourceHeld(ResourceLease.INVENTORY));
            }
            assertEquals(List.of(Items.STONE), f.external.sent, "Repeated Easy Place must not duplicate the external request");
            f.player.inventory.setItem(2, new ItemStack(Items.STONE, 16));
            f.coordinator.tick();
            assertFalse(easyPlace(new ItemStack(Items.STONE)).isCancelled(), "Arrival returns control to native Easy Place");
            assertFalse(f.coordinator.isBusy());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
        } finally {
            Configs.Core.PRINT.setBooleanValue(oldPrint);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"easy_place", "middle_click"})
    void manualEntryCannotBypassAnOccupiedContainerWhilePrinterIsOff(String entry) throws Exception {
        try (var f = new Fixture()) {
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            f.startSync("RESYNC");
            for (int tick = 0; tick < 300; tick++) {
                boolean consumed = entry.equals("easy_place")
                        ? easyPlace(new ItemStack(Items.STONE)).isCancelled()
                        : QuickShulkerBridge.handlePickBlock(f.player, Items.STONE);
                assertTrue(consumed);
                f.coordinator.tick();
            }
            assertTrue(f.external.sent.isEmpty());
            f.assertSyncStillOwnsInventory();
        }
    }

    @Test void changingSessionDiscardsTheOldManualRequestBeforeANewOneStarts() throws Exception {
        try (var f = new Fixture()) {
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            assertTrue(easyPlace(new ItemStack(Items.STONE)).isCancelled());
            long previous = f.coordinator.activeToken();
            f.resetScope("client_scope_changed");
            assertFalse(f.coordinator.isBusy());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
            assertTrue(easyPlace(new ItemStack(Items.DIRT)).isCancelled());
            assertNotEquals(previous, f.coordinator.activeToken());
            assertEquals(List.of(Items.STONE, Items.DIRT), f.external.sent);
        }
    }
}
//#endif
