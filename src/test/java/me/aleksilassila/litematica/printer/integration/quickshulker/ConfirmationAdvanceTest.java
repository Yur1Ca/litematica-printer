//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.enums.QuickShulkerModeType;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.utils.InventorySwitchGuard;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.PlayerEquipment;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import static org.junit.jupiter.api.Assertions.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.*;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;

/** Real adapter/controller/bridge and server packet payloads; no client tick advances a successful reply. */
public class ConfirmationAdvanceTest {
    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    @Test void aValidOpeningReplyAfterFourteenClientTicksImmediatelyStartsExtraction() throws Exception {
        try (var f = new Fixture(8)) {
            f.sendOpen();
            for (int tick = 0; tick < 14; tick++) f.adapter("tick", new Class<?>[0]);
            f.receiveOpen();
            assertEquals(List.of(ContainerInput.PICKUP, ContainerInput.SWAP),
                    f.clicks().stream().map(ServerboundContainerClickPacket::containerInput).toList());
        }
    }

    @ParameterizedTest @CsvSource({"-1,2999,true", "-1,3000,false", "50,1999,true", "50,2000,false",
            "1000,3999,true", "1000,4000,false", "2147483647,5999,true", "2147483647,6000,false"})
    void openingDeadlineUsesElapsedTimeAndOwnConnectionLatency(int latency, long delayMillis, boolean inTime) throws Exception {
        try (var f = new Fixture(8)) {
            var clock = f.openClock(latency);
            f.sendOpen();
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(delayMillis));
            f.receiveOpen(); // No intervening client tick.
            assertEquals(inTime ? 2 : 1, f.clicks().size());
            assertEquals(inTime, (boolean) f.adapter("isOpenHandler", new Class<?>[0]));
            assertFalse(f.player.closed);
            if (inTime) assertEquals(ContainerInput.SWAP, f.clicks().getLast().containerInput());
            else assertSame(f.menu, f.player.containerMenu, "A late OPEN remains available to the player");
        }
    }

    @ParameterizedTest @CsvSource({"false,false", "true,false", "true,true"})
    void stoppingBeforeAnOpeningReplyOnlyClosesTheRequestedBox(boolean orderly, boolean restart) throws Exception {
        try (var f = new Fixture(8)) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(orderly);
            f.openClock(50);
            f.sendOpen();
            f.stopWork();
            f.adapter("reset", new Class<?>[0]); // The material coordinator also resets its provider.
            if (restart) Configs.Core.WORK_SWITCH.setBooleanValue(true);
            f.adapter("tick", new Class<?>[0]);
            f.receiveOpen();
            assertTrue(f.player.closed, "The server opened the requested box after work had stopped");
            assertSame(f.player.inventoryMenu, f.player.containerMenu);
            assertEquals(1, f.clicks().size(), "Never withdraw from a cancelled opening");
            assertFalse(f.leased.get());
        }
    }

    @Test void aLaterManualRequestCannotTakeOwnershipOfThePendingPrinterOpen() throws Exception {
        try (var f = new Fixture(8)) {
            f.openClock(50);
            f.sendOpen();
            f.adapter("allowExternalRequest", new Class<?>[0]);
            f.stopWork();
            f.receiveOpen();
            assertTrue(f.player.closed);
            assertEquals(1, f.clicks().size());
        }
    }

    @Test void aPendingPickOpenDoesNotBecomeAnAutomaticOpenWhenTheExternalFlagClears() throws Exception {
        try (var f = new Fixture(8)) {
            f.openClock(50);
            f.adapter("allowExternalRequest", new Class<?>[0]);
            f.sendOpen(MaterialRequest.Source.PICK_BLOCK);
            f.request("setExternalRequestAllowed", new Class<?>[]{boolean.class}, false);
            f.stopWork();
            f.receiveOpen();
            assertFalse(f.player.closed);
            assertSame(f.menu, f.player.containerMenu);
            assertEquals(1, f.clicks().size());
        }
    }

    @Test void aLaterManualRequestCannotUntrackAnInFlightPrinterWithdrawal() throws Exception {
        try (var f = new Fixture(8)) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
            f.openClock(50);
            f.sendOpen();
            f.adapter("allowExternalRequest", new Class<?>[0]);
            f.receiveOpen();
            assertEquals(ContainerInput.SWAP, f.clicks().getLast().containerInput());
            f.stopWork();
            f.menu.getSlot(0).set(ItemStack.EMPTY);
            f.player.inventory.setItem(2, new ItemStack(Items.STONE, 64));
            f.content(f.contents(), ItemStack.EMPTY);
            assertTrue(f.player.closed);
            Object storage = get(f.adapter, f.adapter.getClass(), "orderedStorage");
            var entries = (List<?>) get(storage, storage.getClass(), "trackedItems");
            assertEquals(1, entries.size(), "The acknowledged printer stack must still be returned in order");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"available", "mainOnly", "noFreeSlot", "occupied", "changedBox"})
    void printingCanRecoverItsDisplacedPersonalStackWhenThereIsRoom(String outcome) throws Exception {
        try (var f = new Fixture(8)) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
            f.openClock(50);
            var repeater = new ItemStack(Items.REPEATER, 7);
            var reserve = new ItemStack(Items.STONE, 1);
            f.player.inventory.setItem(2, repeater.copy());
            for (int slot = 9; slot < 36; slot++) f.player.inventory.setItem(slot, new ItemStack(Items.DIAMOND_PICKAXE));

            f.sendOpen();
            f.receiveOpen();
            assertEquals(ContainerInput.SWAP, f.clicks().getLast().containerInput());
            assertEquals(2, f.clicks().getLast().buttonNum());
            f.menu.getSlot(0).set(repeater.copy());
            f.player.inventory.setItem(2, new ItemStack(Items.STONE, 64));
            f.player.inventory.setItem(8, QuickShulkerQueryFixture.box(repeater.copy()));
            f.content(f.contents(), ItemStack.EMPTY);
            assertSame(f.player.inventoryMenu, f.player.containerMenu);

            var storage = get(f.adapter, f.adapter.getClass(), "orderedStorage");
            var entries = (List<?>) get(storage, storage.getClass(), "trackedItems");
            assertEquals(1, entries.size());
            var loan = entries.getFirst();
            var origin = get(loan, loan.getClass(), "origin");
            assertTrue(ItemStack.matches(repeater, (ItemStack) get(loan, loan.getClass(), "displaced")));

            boolean parkInMain = outcome.equals("mainOnly");
            boolean noFreeSlot = outcome.equals("noFreeSlot");
            int reserveSlot = parkInMain ? 10 : 2;
            int recoveryHotbar = parkInMain ? 2 : 3;
            f.player.inventory.setItem(2, reserve.copy());
            if (parkInMain) f.player.inventory.setItem(reserveSlot, ItemStack.EMPTY);
            if (!parkInMain && !noFreeSlot) configuredSlots("3,4");
            set(f.requests, f.requests.getClass(), "shulkerCooldown", 0);
            int previousClicks = f.clicks().size();
            var wanted = MaterialRequest.single(42, Items.REPEATER, 1, MaterialRequest.Source.PRINT);
            var reservation = (MaterialReservation) f.adapter("request", new Class<?>[]{MaterialRequest.class}, wanted);
            if (noFreeSlot) {
                assertEquals(MaterialReservation.State.UNAVAILABLE, reservation.state());
                assertEquals(previousClicks, f.clicks().size(), "Do not open a box with no eligible free slot");
                return;
            }
            assertEquals(MaterialReservation.State.PENDING, reservation.state(), "The tracked counterpart is the only source");
            assertEquals(previousClicks + 1, f.clicks().size());
            assertEquals(44, f.clicks().getLast().slotNum());

            var reopened = new ShulkerBoxMenu(8, f.player.inventory);
            reopened.getSlot(outcome.equals("changedBox") ? 1 : 0).set(repeater.copy());
            if (outcome.equals("occupied")) f.player.inventory.setItem(3, new ItemStack(Items.DIRT));
            f.player.containerMenu = reopened;
            f.adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, reopened.containerId, reopened.getType());
            f.content(reopened, reopened.getItems(), ItemStack.EMPTY);
            if (!outcome.equals("available") && !parkInMain) {
                assertEquals(previousClicks + 1, f.clicks().size(), "Do not take from a changed menu or into an occupied slot");
                assertTrue(ItemStack.matches(repeater, (ItemStack) get(loan, loan.getClass(), "displaced")));
                assertTrue(ItemStack.matches(reserve, f.player.inventory.getItem(2)));
                if (outcome.equals("changedBox")) assertSame(reopened, f.player.containerMenu);
                return;
            }

            if (parkInMain) {
                int parkingSlot = reopened.findSlot(f.player.inventory, reserveSlot).orElseThrow();
                var parking = f.clicks().getLast();
                assertEquals(previousClicks + 2, f.clicks().size());
                assertEquals(reopened.containerId, parking.containerId());
                assertEquals(ContainerInput.SWAP, parking.containerInput());
                assertEquals(parkingSlot, parking.slotNum());
                assertEquals(recoveryHotbar, parking.buttonNum());

                f.player.inventory.setItem(reserveSlot, reserve.copy());
                f.bridge("onSlotUpdate", new Class<?>[]{int.class, int.class, ItemStack.class},
                        reopened.containerId, parkingSlot, reserve.copy());
                assertEquals(previousClicks + 2, f.clicks().size(), "The parking click must confirm both slots");
                assertEquals(2, get(loan, loan.getClass(), "playerInventorySlot"));
                f.player.inventory.setItem(recoveryHotbar, ItemStack.EMPTY);
                f.content(reopened, reopened.getItems(), ItemStack.EMPTY);
                assertEquals(reserveSlot, get(loan, loan.getClass(), "playerInventorySlot"));
            }

            var recovery = f.clicks().getLast();
            assertEquals(previousClicks + (parkInMain ? 3 : 2), f.clicks().size());
            assertEquals(reopened.containerId, recovery.containerId());
            assertEquals(ContainerInput.SWAP, recovery.containerInput());
            assertEquals(0, recovery.slotNum());
            assertEquals(recoveryHotbar, recovery.buttonNum());
            assertTrue(ItemStack.matches(repeater, (ItemStack) get(loan, loan.getClass(), "displaced")),
                    "Sending the click must not settle the loan");
            reopened.getSlot(0).set(ItemStack.EMPTY);
            f.player.inventory.setItem(recoveryHotbar, repeater.copy());
            f.player.inventory.setItem(8, QuickShulkerQueryFixture.box());
            f.content(reopened, reopened.getItems(), ItemStack.EMPTY);

            assertSame(f.player.inventoryMenu, f.player.containerMenu);
            assertEquals(MaterialReservation.State.AVAILABLE,
                    ((MaterialReservation) f.adapter("status", new Class<?>[]{MaterialRequest.class}, wanted)).state());
            assertTrue(ItemStack.matches(reserve, f.player.inventory.getItem(reserveSlot)), "Keep the last borrowed block in the inventory");
            assertTrue(ItemStack.matches(repeater, f.player.inventory.getItem(recoveryHotbar)));
            assertEquals(List.of(loan), entries, "Recovering personal supplies must not create a new borrowed stack");
            assertEquals(reserveSlot, get(loan, loan.getClass(), "playerInventorySlot"));
            assertSame(origin, get(loan, loan.getClass(), "origin"));
            assertTrue(((ItemStack) get(loan, loan.getClass(), "displaced")).isEmpty());
            assertEquals(true, declared(origin, "matchesCarriedBox", new Class<?>[]{LocalPlayer.class}, f.player));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aLegacyUntypedOpenKeepsTheExternalPermissionItHadWhenSent(boolean manual) throws Exception {
        try (var f = new Fixture(8)) {
            f.openClock(50);
            f.request("setExternalRequestAllowed", new Class<?>[]{boolean.class}, manual);
            f.request("requestItem", new Class<?>[]{Item.class}, Items.STONE);
            assertEquals(true, f.request("switchItem", new Class<?>[0]));
            assertEquals(1, f.clicks().size());
            f.request("setExternalRequestAllowed", new Class<?>[]{boolean.class}, !manual);
            f.stopWork();
            f.receiveOpen();
            assertEquals(!manual, f.player.closed);
            assertEquals(1, f.clicks().size());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"differentBox", "expired", "newWorld"})
    void aCancelledOpeningDoesNotCloseAnUnownedMenu(String cause) throws Exception {
        try (var f = new Fixture(8)) {
            var clock = f.openClock(50);
            f.sendOpen();
            f.stopWork();
            f.adapter("tick", new Class<?>[0]);
            switch (cause) {
                case "differentBox" -> f.menu.getSlot(0).set(new ItemStack(Items.DIAMOND));
                case "expired" -> {
                    clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
                    f.adapter("tick", new Class<?>[0]);
                }
                case "newWorld" -> f.client.level = allocate(BedrockOrderedStorageBoundaryTest.Level.class);
            }
            f.receiveOpen();
            assertSame(f.menu, f.player.containerMenu);
            assertFalse(f.player.closed);
            assertEquals(1, f.clicks().size());
            assertFalse((boolean) f.adapter("isOpenHandler", new Class<?>[0]));
        }
    }

    @Test void lateOpeningContentsCannotClaimOrCloseTheManualMenuThatReplacedTheCandidate() throws Exception {
        try (var f = new Fixture(8)) {
            var clock = f.openClock(50);
            f.sendOpen();
            f.adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, 7, MenuType.SHULKER_BOX);
            f.player.containerMenu = f.menu;
            var manual = new ShulkerBoxMenu(8, f.player.inventory);
            f.player.containerMenu = manual;
            clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
            f.content(f.contents(), ItemStack.EMPTY);
            f.adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, 8, MenuType.SHULKER_BOX);
            f.bridge("onInventoryContent", new Class<?>[]{int.class, List.class, ItemStack.class}, 8, f.contents(), ItemStack.EMPTY);
            assertSame(manual, f.player.containerMenu);
            assertFalse(f.player.closed);
            assertFalse((boolean) f.adapter("isOpenHandler", new Class<?>[0]));
            assertEquals(1, f.clicks().size());
        }
    }

    @Test void aCandidateScreenPresentedAfterTheDeadlineIsNeverSuppressed() throws Exception {
        try (var f = new Fixture(8)) {
            var clock = f.openClock(50);
            f.sendOpen();
            f.adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, 7, MenuType.SHULKER_BOX);
            f.player.containerMenu = f.menu;
            var screen = allocate(net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen.class);
            set(screen, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, "menu", f.menu);
            clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
            assertEquals(false, f.request("shouldSuppressContainerScreen",
                    new Class<?>[]{net.minecraft.client.gui.screens.Screen.class}, screen));
            assertSame(f.menu, f.player.containerMenu);
            assertEquals(1, f.clicks().size());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"level", "connection", "noReply"})
    void anUnansweredOpenEndsWithoutClaimingAWindowInAnotherScope(String change) throws Exception {
        try (var f = new Fixture(8)) {
            var clock = f.openClock(-1);
            f.sendOpen();
            if (change.equals("level")) f.client.level = allocate(BedrockOrderedStorageBoundaryTest.Level.class);
            else if (change.equals("connection")) {
                var replacement = allocate(CapturedConnection.class);
                replacement.packets = new ArrayList<>();
                replacement.beforeSend = packet -> { };
                set(f.player, LocalPlayer.class, "connection", replacement);
            } else {
                clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
                f.adapter("tick", new Class<?>[0]);
            }
            f.receiveOpen();
            assertEquals(1, f.clicks().size());
            assertFalse((boolean) f.adapter("isOpenHandler", new Class<?>[0]));
            assertFalse(f.player.closed);
            assertSame(f.menu, f.player.containerMenu);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void extractionCompletesOnTheSecondAuthoritativeSlotInEitherOrder(boolean targetFirst) throws Exception {
        try (var f = new Fixture(false)) {
            int first = targetFirst ? 56 : 0;
            int second = targetFirst ? 0 : 56;
            f.slot(first, first == 0 ? ItemStack.EMPTY : new ItemStack(Items.STONE, 64));
            assertFalse(f.player.closed);
            assertTrue(f.leased.get());
            assertEquals(1, f.clicks().size());
            f.slot(second, second == 0 ? ItemStack.EMPTY : new ItemStack(Items.STONE, 64));
            assertTrue(f.player.closed, "Both authoritative slots should finish without the next client tick");
            assertFalse(f.leased.get());
            assertFalse(f.switchGuard.isWaiting(), "An acknowledged extraction must not start another prediction wait");
            assertEquals(2, f.player.inventory.getSelectedSlot());
            assertEquals(1, f.connection.packets.stream().filter(ServerboundSetCarriedItemPacket.class::isInstance).count());
            f.slot(second, second == 0 ? ItemStack.EMPTY : new ItemStack(Items.STONE, 64));
            assertEquals(2, f.connection.packets.size(), "Duplicate acknowledgements cannot repeat completion");
        }
    }

    @Test void clearingConfirmationImmediatelyStartsOnlyOneExtraction() throws Exception {
        try (var f = new Fixture(true)) {
            assertEquals(27, f.clicks().getFirst().slotNum());
            f.slot(27, new ItemStack(Items.DIRT, 32));
            assertEquals(1, f.clicks().size());
            f.slot(56, ItemStack.EMPTY);
            assertEquals(2, f.clicks().size(), "The accepted clear sends extraction before another tick");
            assertEquals(0, f.clicks().getLast().slotNum());
            assertFalse(f.player.closed);
            assertTrue(f.leased.get());
            f.slot(0, ItemStack.EMPTY);
            assertFalse(f.player.closed, "The previous clear acknowledgement cannot confirm the new extraction");
            f.slot(56, new ItemStack(Items.STONE, 64));
            assertTrue(f.player.closed);
            assertFalse(f.leased.get());
            assertEquals(2, f.clicks().size());
        }
    }

    @Test void temporarilyRemovedCarriedBoxKeepsItsReturnOriginAfterExtraction() throws Exception {
        try (var f = new Fixture(true)) {
            Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
            f.player.inventory.setItem(35, ItemStack.EMPTY);

            f.slot(27, new ItemStack(Items.DIRT, 32));
            f.slot(56, ItemStack.EMPTY);
            f.slot(0, ItemStack.EMPTY);
            f.slot(56, new ItemStack(Items.STONE, 64));
            assertTrue(f.player.closed);
            f.player.inventory.setItem(35, QuickShulkerQueryFixture.box());
            var storage = get(f.adapter, f.adapter.getClass(), "orderedStorage");
            var entry = ((List<?>) get(storage, storage.getClass(), "trackedItems")).getFirst();
            var origin = get(entry, entry.getClass(), "origin");
            assertNotNull(origin, "Closing the plugin menu must keep the confirmed source box for orderly return");
            assertEquals(true, declared(origin, "matchesCarriedBox", new Class<?>[]{LocalPlayer.class}, f.player));
        }
    }

    @Test void fullSnapshotConfirmsBothSwapSlotsBeforeTheNextClickAndCannotConfirmThatClick() throws Exception {
        try (var f = new Fixture(true)) {
            var contents = f.contents();
            contents.set(27, new ItemStack(Items.DIRT, 32));
            contents.set(56, ItemStack.EMPTY);
            f.menu.initializeContents(1, contents, ItemStack.EMPTY);
            var read = new boolean[contents.size()];
            List<ItemStack> audited = new AbstractList<>() {
                @Override public int size() { return contents.size(); }
                @Override public ItemStack get(int index) { read[index] = true; return contents.get(index); }
            };
            f.connection.beforeSend = packet -> {
                assertTrue(read[27] && read[56], "Both ends of the pending swap must precede the next click");
            };
            f.content(audited, ItemStack.EMPTY);
            if (!QuickShulkerDiagnostics.enabled()) {
                for (int i = 0; i < read.length; i++) assertEquals(i == 27 || i == 56, read[i], "Snapshot slot " + i);
            }
            assertEquals(2, f.clicks().size());
            assertEquals(0, f.clicks().getLast().slotNum());
            assertFalse(f.player.closed);
            assertTrue(f.leased.get());
            f.connection.beforeSend = packet -> { };
            f.slot(0, ItemStack.EMPTY);
            assertFalse(f.player.closed);
            f.slot(56, new ItemStack(Items.STONE, 64));
            assertTrue(f.player.closed);
        }
    }

    @Test void fullSnapshotCanFinishExtractionWithoutWaitingForTick() throws Exception {
        try (var f = new Fixture(false)) {
            var contents = f.contents();
            contents.set(0, ItemStack.EMPTY);
            contents.set(56, new ItemStack(Items.STONE, 64));
            f.menu.initializeContents(1, contents, ItemStack.EMPTY);
            f.content(contents, ItemStack.EMPTY);
            assertTrue(f.player.closed);
            assertFalse(f.leased.get());
            assertEquals(1, f.clicks().size());
        }
    }

    @Test void truncatedSnapshotCannotConfirmExtractionEvenIfItContainsBothSwapSlots() throws Exception {
        try (var f = new Fixture(false)) {
            var contents = f.contents();
            contents.set(0, ItemStack.EMPTY);
            contents.set(56, new ItemStack(Items.STONE, 64));
            f.menu.initializeContents(1, contents, ItemStack.EMPTY);
            f.content(contents.subList(0, 57), ItemStack.EMPTY);
            assertFalse(f.player.closed);
            f.content(contents, ItemStack.EMPTY);
            assertTrue(f.player.closed);
        }
    }

    @Test void nonemptyCursorBlocksProgressUntilItsAuthoritativeEmptyUpdate() throws Exception {
        try (var f = new Fixture(true)) {
            f.menu.setCarried(new ItemStack(Items.STICK));
            f.slot(27, new ItemStack(Items.DIRT, 32));
            f.slot(56, ItemStack.EMPTY);
            assertEquals(1, f.clicks().size());
            assertTrue(f.leased.get());
            f.menu.setCarried(ItemStack.EMPTY);
            f.bridge("onSlotUpdate", new Class<?>[]{int.class, int.class, ItemStack.class}, -1, -1, ItemStack.EMPTY);
            assertEquals(2, f.clicks().size());
            assertFalse(f.player.closed);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"quick", "work"})
    void disableBeforeReplyDrainsWithoutStartingExtraction(String feature) throws Exception {
        try (var f = new Fixture(true)) {
            f.slot(27, new ItemStack(Items.DIRT, 32));
            if (feature.equals("quick")) Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            else Configs.Core.WORK_SWITCH.setBooleanValue(false);
            f.slot(56, ItemStack.EMPTY);
            assertTrue((boolean) f.request("isCancelling", new Class<?>[0]));
            assertFalse(f.player.closed);
            assertTrue(f.leased.get());
            assertEquals(2, f.clicks().size());
            assertEquals(ContainerInput.PICKUP, f.clicks().getLast().containerInput());
            assertEquals(-1, f.clicks().getLast().slotNum(), "Only the existing cancellation resync may be sent");
            f.content(f.contents(), ItemStack.EMPTY);
            assertTrue(f.player.closed);
            assertFalse(f.leased.get());
            assertEquals(1, f.clicks().stream().filter(p -> p.containerInput() == ContainerInput.SWAP).count());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"menu", "connection"})
    void aReusedContainerIdCannotFinishTheOldTransferEvenOnTick(String changed) throws Exception {
        try (var f = new Fixture(false)) {
            if (changed.equals("menu")) f.player.containerMenu = new ShulkerBoxMenu(7, f.player.inventory);
            else {
                var other = allocate(CapturedConnection.class);
                other.packets = new ArrayList<>(); other.beforeSend = packet -> { };
                set(f.player, LocalPlayer.class, "connection", other);
            }
            f.slot(0, ItemStack.EMPTY);
            f.slot(56, new ItemStack(Items.STONE, 64));
            f.adapter("tick", new Class<?>[0]);
            assertFalse(f.player.closed, "Menu id equality is not ownership");
            assertEquals(1, f.connection.packets.size());
        }
    }

    @Test void externalPickRequestCanCompleteWhileWorkIsOffAndOrderlyStorageIsOff() throws Exception {
        try (var f = new Fixture(true)) {
            f.adapter("allowExternalRequest", new Class<?>[0]);
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            f.slot(27, new ItemStack(Items.DIRT, 32));
            f.slot(56, ItemStack.EMPTY);
            assertEquals(2, f.clicks().size());
            f.slot(0, ItemStack.EMPTY);
            f.slot(56, new ItemStack(Items.STONE, 64));
            assertTrue(f.player.closed);
            assertFalse(f.leased.get());
            assertEquals(64, f.player.inventory.getItem(2).getCount());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"quick", "work", "orderly", "external_work"})
    void disabledPendingRestoreFinishesOnItsOpeningSnapshotWithoutStartingAPlan(String feature) throws Exception {
        try (var f = new Fixture(false, true)) {
            if (feature.equals("quick")) Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            else if (feature.equals("orderly")) Configs.Placement.STORE_ORDERLY.setBooleanValue(false);
            else {
                if (feature.equals("external_work")) f.adapter("allowExternalRequest", new Class<?>[0]);
                Configs.Core.WORK_SWITCH.setBooleanValue(false);
            }
            f.content(f.contents(), ItemStack.EMPTY);
            assertEquals(0, f.connection.packets.size(), "Disabling before initial contents cannot start a return click");
            assertFalse((boolean) f.adapter("hasPendingRequest", new Class<?>[0]), "The cancelled opening must not retain a pending restore");
            assertFalse(f.leased.get());
            assertEquals(64, f.player.inventory.getItem(2).getCount());
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2})
    void extractionWaitsForAnAlreadySentIdleReturnBeforeOpeningAnotherBox(int delivered) throws Exception {
        var oldMode = Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue();
        int oldCloseScreen = ModLoadUtils.closeScreen;
        try (var f = new Fixture(false, true)) {
            Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(QuickShulkerModeType.CLICK_SLOT);
            f.client.level = allocate(BedrockOrderedStorageBoundaryTest.Level.class);
            f.player.containerMenu = f.player.inventoryMenu;
            f.player.inventory.setItem(34, QuickShulkerQueryFixture.box(new ItemStack(Items.SEA_LANTERN, 64)));
            var wanted = MaterialRequest.single(31, Items.SEA_LANTERN, 2, MaterialRequest.Source.PRINT);
            var reservation = (MaterialReservation) f.adapter("request", new Class<?>[]{MaterialRequest.class}, wanted);
            assertEquals(MaterialReservation.State.PENDING, reservation.state());
            assertTrue(f.clicks().isEmpty(), "The idle return is already opening a different box");
            assertFalse((boolean) f.adapter("isOpenHandler", new Class<?>[0]));

            f.player.containerMenu = f.menu;
            f.content(f.contents(), ItemStack.EMPTY);
            assertEquals(ContainerInput.SWAP, f.clicks().getFirst().containerInput());
            var returned = f.contents();
            returned.set(0, new ItemStack(Items.STONE, 64));
            returned.set(56, ItemStack.EMPTY);
            if (delivered > 0) returned.set(f.menu.findSlot(f.player.inventory, 12).orElseThrow(),
                    new ItemStack(Items.SEA_LANTERN, delivered));
            f.menu.initializeContents(1, returned, ItemStack.EMPTY);
            f.content(returned, ItemStack.EMPTY);
            assertTrue(f.player.closed);
            f.adapter("tick", new Class<?>[0]);
            if (delivered < wanted.minimumCount()) {
                assertEquals(2, f.clicks().size());
                assertEquals(ContainerInput.PICKUP, f.clicks().getLast().containerInput());
                assertEquals(34, f.clicks().getLast().slotNum(), "The queued material request must resume");
            } else {
                assertEquals(1, f.clicks().size(), "The return snapshot already supplied both sea lanterns");
                var available = (MaterialReservation) f.adapter("status", new Class<?>[]{MaterialRequest.class}, wanted);
                assertEquals(MaterialReservation.State.AVAILABLE, available.state());
            }
        } finally {
            Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(oldMode);
            ModLoadUtils.closeScreen = oldCloseScreen;
        }
    }

    @Test void rejectingAnUnrelatedReturnMenuPreservesQueuedExtractionAndTrackedItems() throws Exception {
        var oldMode = Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue();
        int oldCloseScreen = ModLoadUtils.closeScreen;
        try (var f = new Fixture(false, true)) {
            Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(QuickShulkerModeType.CLICK_SLOT);
            f.client.level = allocate(BedrockOrderedStorageBoundaryTest.Level.class);
            f.player.containerMenu = f.player.inventoryMenu;
            var otherBox = QuickShulkerQueryFixture.box(new ItemStack(Items.SEA_LANTERN, 64));
            set(f.player, net.minecraft.world.entity.player.Player.class, "abilities",
                    new net.minecraft.world.entity.player.Abilities());
            f.player.inventory.setItem(34, otherBox);
            var otherBorrowed = new ItemStack(Items.DIRT);
            f.player.inventory.setItem(4, otherBorrowed);
            var storage = get(f.adapter, f.adapter.getClass(), "orderedStorage");
            invoke(storage.getClass(), storage, "newItem",
                    new Class<?>[]{ItemStack.class, ItemStack.class, int.class, int.class, int.class},
                    otherBorrowed, otherBox, 1, 34, 4);
            var entries = (List<?>) get(storage, storage.getClass(), "trackedItems");
            var original = entries.getFirst();
            var wanted = MaterialRequest.single(42, Items.SEA_LANTERN, 1, MaterialRequest.Source.PRINT);
            var reservation = (MaterialReservation) f.adapter("request", new Class<?>[]{MaterialRequest.class}, wanted);
            assertEquals(MaterialReservation.State.PENDING, reservation.state());

            f.player.containerMenu = f.menu;
            f.menu.getSlot(0).set(new ItemStack(Items.GRAVEL));
            f.content(f.contents(), ItemStack.EMPTY);
            f.adapter("tick", new Class<?>[0]);
            assertFalse(f.player.closed);
            assertTrue(f.clicks().isEmpty(), "Do not click the unrelated menu");
            assertEquals(MaterialReservation.State.PENDING,
                    ((MaterialReservation) f.adapter("status", new Class<?>[]{MaterialRequest.class}, wanted)).state(),
                    "Rejecting a return must not consume the waiting extraction");
            assertEquals(2, entries.size());
            assertTrue(((Set<?>) get(original, original.getClass(), "attemptedShulkerMenuSlots")).contains(35));

            f.player.containerMenu = f.player.inventoryMenu;
            f.adapter("tick", new Class<?>[0]);
            assertEquals(1, f.clicks().size());
            assertEquals(34, f.clicks().getFirst().slotNum(), "Resume extraction from the other box");
        } finally {
            Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(oldMode);
            ModLoadUtils.closeScreen = oldCloseScreen;
        }
    }

    static final class CapturedConnection extends Connection {
        java.util.function.Consumer<Packet<?>> beforeSend;
        @Override public void send(Packet<?> packet) { beforeSend.accept(packet); super.send(packet); }
    }

    static final class ActivePlayer extends Player {
        @Override public boolean isAlive() { return true; }
    }

    static final class Fixture implements AutoCloseable {
        final Object oldClient = get(null, Minecraft.class, "instance");
        final boolean oldQuick = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        final boolean oldWork = Configs.Core.WORK_SWITCH.getBooleanValue();
        final boolean oldOrderly = Configs.Placement.STORE_ORDERLY.getBooleanValue();
        final int oldCloseScreen = ModLoadUtils.closeScreen;
        final fi.dy.masa.malilib.config.IConfigOptionListEntry oldMode = Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue();
        final String oldSlots;
        final Minecraft client = allocate(Minecraft.class);
        final InventorySwitchGuard switchGuard = new InventorySwitchGuard(client, () -> 0L);
        final Player player = allocate(ActivePlayer.class);
        final CapturedConnection connection = allocate(CapturedConnection.class);
        final AtomicBoolean leased = new AtomicBoolean();
        final ProductionLoader loader = new ProductionLoader();
        final Object adapter;
        final Object requests;
        final AbstractContainerMenu menu;

        Fixture(boolean clearing) throws Exception { this(clearing, false); }

        Fixture(boolean clearing, boolean restoring) throws Exception { this(clearing, restoring, 35); }

        Fixture(boolean clearing, boolean restoring, int sourceInventorySlot) throws Exception {
            this(clearing, restoring, sourceInventorySlot, false);
        }

        Fixture(int unopenedBoxSlot) throws Exception { this(false, false, unopenedBoxSlot, true); }

        private Fixture(boolean clearing, boolean restoring, int sourceInventorySlot, boolean beforeOpen) throws Exception {
            connection.packets = new ArrayList<>(); connection.beforeSend = packet -> { };
            set(player, LocalPlayer.class, "connection", connection);
            var equipment = new PlayerEquipment(player);
            player.inventory = new Inventory(player, equipment);
            set(player, net.minecraft.world.entity.player.Player.class, "inventory", player.inventory);
            set(player, net.minecraft.world.entity.player.Player.class, "abilities", new net.minecraft.world.entity.player.Abilities());
            set(player, net.minecraft.world.entity.LivingEntity.class, "equipment", equipment);
            set(player, net.minecraft.world.entity.player.Player.class, "inventoryMenu", new InventoryMenu(player.inventory, true, player));
            menu = new ShulkerBoxMenu(7, player.inventory);
            menu.slots.get(0).set(new ItemStack(Items.STONE, 64));
            player.inventory.setItem(sourceInventorySlot, QuickShulkerQueryFixture.box(new ItemStack(Items.STONE, 64)));
            if (clearing) player.inventory.setItem(2, new ItemStack(Items.DIRT, 32));
            player.containerMenu = menu;
            client.player = player;
            client.gameMode = allocate(MultiPlayerGameMode.class);
            set(client, Minecraft.class, "gameDirectory", new java.io.File("."));
            set(null, Minecraft.class, "instance", client);
            oldSlots = fi.dy.masa.litematica.config.Configs.Generic.PICK_BLOCKABLE_SLOTS.getStringValue();
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Placement.STORE_ORDERLY.setBooleanValue(false);
            configuredSlots("3");
            ActionPort port = (ActionPort) Proxy.newProxyInstance(ActionPort.class.getClassLoader(), new Class<?>[]{ActionPort.class}, (proxy, method, args) -> {
                if (method.getName().equals("tryAcquire")) { leased.set(true); return true; }
                if (method.getName().equals("releaseOwner")) { leased.set(false); return null; }
                return method.getReturnType() == boolean.class ? false : null;
            });
            Class<?> adapterType = loader.loadClass(BASE + "integration.quickshulker.QuickShulkerAdapter");
            adapter = adapterType.getConstructor(ActionPort.class).newInstance(port);
            requests = get(adapter, adapterType, "requests");
            Class<?> runtimeType = loader.loadClass(BASE + "runtime.PrinterRuntime");
            Object runtime = allocate(runtimeType);
            set(runtime, runtimeType, "quickShulkerAdapter", adapter);
            set(runtime, runtimeType, "inventorySwitchGuard", switchGuard);
            loader.loadClass(BASE + "runtime.RuntimeAccess").getMethod("install", runtimeType).invoke(null, runtime);
            if (beforeOpen) {
                player.containerMenu = player.inventoryMenu;
                client.level = allocate(BedrockOrderedStorageBoundaryTest.Level.class);
                Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(QuickShulkerModeType.CLICK_SLOT);
                return;
            }
            set(requests, requests.getClass(), "automatedContainerId", 7);
            set(requests, requests.getClass(), "isOpenHandler", true);
            set(requests, requests.getClass(), "shulkerInventoryMenuSlot",
                    sourceInventorySlot < 9 ? 36 + sourceInventorySlot : sourceInventorySlot);
            Object session = get(requests, requests.getClass(), "containerSession");
            declared(session, "begin", new Class<?>[]{ItemStack.class, boolean.class}, player.inventory.getItem(sourceInventorySlot), false);
            declared(session, "opened", new Class<?>[]{int.class, MenuType.class}, 7, MenuType.SHULKER_BOX);
            assertEquals(true, declared(session, "confirm", new Class<?>[]{int.class, List.class, ItemStack.class}, 7, contents(), ItemStack.EMPTY));
            declared(session, "bindOwnedMenu", new Class<?>[]{Minecraft.class}, client);
            var acquire = adapterType.getDeclaredMethod("acquireResources"); acquire.setAccessible(true); acquire.invoke(adapter);
            if (restoring) {
                Configs.Placement.STORE_ORDERLY.setBooleanValue(true);
                set(requests, requests.getClass(), "isOpenHandler", false);
                set(requests, requests.getClass(), "automatedContainerId", -1);
                menu.slots.get(0).set(ItemStack.EMPTY);
                player.inventory.setItem(2, new ItemStack(Items.STONE, 64));
                ItemStack box = QuickShulkerQueryFixture.box();
                player.inventory.setItem(35, box);
                Object storage = get(adapter, adapterType, "orderedStorage");
                invoke(storage.getClass(), storage, "newItem", new Class<?>[]{ItemStack.class, ItemStack.class, int.class, int.class, int.class},
                        new ItemStack(Items.STONE, 64), box, 0, 35, 2);
                var entries = (List<?>) get(storage, storage.getClass(), "trackedItems");
                Object restore = get(storage, storage.getClass(), "restoreSession");
                declared(restore, "schedule", new Class<?>[]{Object.class}, entries.getFirst());
                declared(restore, "beginContainerWait", new Class<?>[]{int.class}, 40);
                declared(session, "begin", new Class<?>[]{ItemStack.class, boolean.class}, box, false);
                adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, 7, MenuType.SHULKER_BOX);
                assertEquals(0, clicks().size());
            } else {
                request("requestItem", new Class<?>[]{Item.class}, Items.STONE);
                request("switchInv", new Class<?>[0]);
                assertEquals(1, clicks().size(), "Fixture must start a real unpredicted transfer");
            }
        }

        AtomicLong openClock(int latency) throws Exception {
            var id = UUID.randomUUID();
            player.setUUID(id);
            var info = allocate(PlayerInfo.class);
            set(info, PlayerInfo.class, "latency", latency);
            set(connection, ClientPacketListener.class, "playerInfoMap", latency < 0 ? java.util.Map.of() : java.util.Map.of(id, info));
            var now = new AtomicLong(TimeUnit.SECONDS.toNanos(57));
            set(requests, requests.getClass(), "nanoTime", (LongSupplier) now::get);
            return now;
        }

        void sendOpen() throws Exception {
            this.sendOpen(MaterialRequest.Source.PRINT);
        }

        void sendOpen(MaterialRequest.Source source) throws Exception {
            var wanted = MaterialRequest.single(41, Items.STONE, 1, source);
            var reservation = (MaterialReservation) adapter("request", new Class<?>[]{MaterialRequest.class}, wanted);
            assertEquals(MaterialReservation.State.PENDING, reservation.state());
            var open = clicks().getFirst();
            assertEquals(0, open.containerId());
            assertEquals(44, open.slotNum());
            assertEquals(1, open.buttonNum());
            assertEquals(ContainerInput.PICKUP, open.containerInput());
        }

        void stopWork() throws Exception {
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            leased.set(false); // The action broker releases old leases first at the epoch boundary.
            adapter("onEpochChanged", new Class<?>[]{RuntimeEvent.EpochChanged.class},
                    new RuntimeEvent.EpochChanged(RuntimeEpoch.INITIAL, RuntimeEpoch.INITIAL.next(), "work_switch_off"));
        }

        void receiveOpen() throws Exception {
            adapter("onContainerOpen", new Class<?>[]{int.class, MenuType.class}, 7, MenuType.SHULKER_BOX);
            player.containerMenu = menu;
            content(contents(), ItemStack.EMPTY);
        }

        List<ServerboundContainerClickPacket> clicks() {
            return connection.packets.stream().filter(ServerboundContainerClickPacket.class::isInstance)
                    .map(ServerboundContainerClickPacket.class::cast).toList();
        }
        ArrayList<ItemStack> contents() {
            return new ArrayList<>(menu.slots.stream().map(slot -> slot.getItem().copy()).toList());
        }
        void slot(int slot, ItemStack stack) throws Exception {
            menu.slots.get(slot).set(stack);
            bridge("onSlotUpdate", new Class<?>[]{int.class, int.class, ItemStack.class}, 7, slot, stack);
        }
        void content(List<ItemStack> contents, ItemStack cursor) throws Exception {
            content(menu, contents, cursor);
        }
        void content(AbstractContainerMenu target, List<ItemStack> contents, ItemStack cursor) throws Exception {
            bridge("onInventoryContent", new Class<?>[]{int.class, List.class, ItemStack.class}, target.containerId, contents, cursor);
        }
        Object bridge(String method, Class<?>[] types, Object... args) throws Exception {
            return invoke(loader.loadClass(BASE + "utils.mods.QuickShulkerBridge"), null, method, types, args);
        }
        Object adapter(String method, Class<?>[] types, Object... args) throws Exception { return invoke(adapter.getClass(), adapter, method, types, args); }
        Object request(String method, Class<?>[] types, Object... args) throws Exception { return invoke(requests.getClass(), requests, method, types, args); }
        @Override public void close() throws Exception {
            configuredSlots(oldSlots);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuick);
            Configs.Core.WORK_SWITCH.setBooleanValue(oldWork);
            Configs.Placement.STORE_ORDERLY.setBooleanValue(oldOrderly);
            Configs.Placement.QUICK_SHULKER_MODE.setOptionListValue(oldMode);
            ModLoadUtils.closeScreen = oldCloseScreen;
            set(null, Minecraft.class, "instance", oldClient);
        }
    }

    private static Object invoke(Class<?> type, Object target, String method, Class<?>[] types, Object... args) throws Exception {
        try {
            var call = type.getMethod(method, types);
            call.setAccessible(true);
            return call.invoke(target, args);
        }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            if (error.getCause() instanceof Error cause) throw cause;
            throw error;
        }
    }
    private static Object declared(Object target, String method, Class<?>[] types, Object... args) throws Exception {
        var call = target.getClass().getDeclaredMethod(method, types);
        call.setAccessible(true);
        return call.invoke(target, args);
    }
    private static void configuredSlots(String value) {
        fi.dy.masa.litematica.config.Configs.Generic.PICK_BLOCKABLE_SLOTS.setValueFromString(value);
        fi.dy.masa.litematica.util.InventoryUtils.setPickBlockableSlots(value);
    }

    private static final String BASE = "me.aleksilassila.litematica.printer.";
    /** Isolates static client/runtime holders; only the unavailable Mixin invoker is replaced. */
    private static final class ProductionLoader extends ClassLoader {
        private static final Set<String> EXTRA = Set.of("runtime.RuntimeAccess", "runtime.PrinterRuntime",
                "utils.InventoryUtils", "utils.mods.QuickShulkerBridge", "utils.mods.ShulkerUtils");
        ProductionLoader() { super(ConfirmationAdvanceTest.class.getClassLoader()); }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            boolean isolated = name.startsWith(BASE) && (EXTRA.contains(name.substring(BASE.length()))
                    || name.startsWith(BASE + "integration.quickshulker."));
            if (!isolated || name.startsWith(ConfirmationAdvanceTest.class.getName())) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    try (var input = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (input == null) throw new ClassNotFoundException(name);
                        var node = new ClassNode(); new ClassReader(input).accept(node, 0);
                        for (var method : node.methods) for (var instruction : method.instructions) {
                            if (instruction instanceof MethodInsnNode call && call.owner.endsWith("/InventoryUtilsAccessor")
                                    && (call.name.equals("canPickToSlot") || call.name.equals("getPICK_BLOCKABLE_SLOTS"))) {
                                call.owner = Type.getInternalName(QuickShulkerQueryFixture.class); call.itf = false;
                            }
                        }
                        var writer = new ClassWriter(0); node.accept(writer);
                        byte[] bytes = writer.toByteArray(); type = defineClass(name, bytes, 0, bytes.length);
                    } catch (java.io.IOException error) { throw new ClassNotFoundException(name, error); }
                }
                if (resolve) resolveClass(type);
                return type;
            }
        }
    }
}
//#endif
