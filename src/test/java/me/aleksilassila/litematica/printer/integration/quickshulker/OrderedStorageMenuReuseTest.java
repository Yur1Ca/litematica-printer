//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class OrderedStorageMenuReuseTest {
    private enum Source { SAME_BOX, DIFFERENT_SLOT, REPLACEMENT_IN_SAME_SLOT }
    private enum Replacement { REMOVED, DIFFERENT_COLOR, DIFFERENT_CONTENTS }

    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aTrenchVariantReturnsToItsOriginalSlot(boolean exactPatchIsEmpty) throws Exception {
        var workMode = Configs.Core.WORK_MODE.getOptionListValue();
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try (var f = new Fixture()) {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.MINE);
            f.storage.reset();
            f.player.inventory.clearContent();
            f.player.containerMenu = f.player.inventoryMenu;
            var unsuitable = new ItemStack(Items.OAK_SLAB, 32);
            var suitable = new ItemStack(Items.OAK_SLAB, 16);
            (exactPatchIsEmpty ? unsuitable : suitable).set(DataComponents.BLOCK_STATE,
                    BlockItemStateProperties.EMPTY.with(SlabBlock.WATERLOGGED, exactPatchIsEmpty));
            var before = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            before.set(4, unsuitable);
            before.set(11, suitable);
            int hotbar = 2;
            f.borrow(before, 11, 10, hotbar);
            assertEquals(1, f.tracked().size());
            assertEquals(11, f.tracked().getFirst().sourceContainerSlot);

            f.player.inventory.getItem(hotbar).shrink(1);
            f.level.tick = 10;
            f.storage.onMainHandUse(f.player, false);
            f.level.tick += 101;
            f.adapter.tick();
            f.opened = new ShulkerBoxMenu(8, f.player.inventory);
            f.opened.getSlot(4).set(unsuitable.copy());
            f.player.containerMenu = f.opened;
            f.adapter.onContainerOpen(8, MenuType.SHULKER_BOX);
            f.reply(f.opened, 1, f.snapshot(), ItemStack.EMPTY);
            f.confirmSwap(11, hotbar);
            var contents = fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(f.player.inventory.getItem(10), 27);
            assertTrue(ItemStack.matches(unsuitable, contents.get(4)));
            var remainder = suitable.copyWithCount(15);
            assertTrue(ItemStack.matches(remainder, contents.get(11)));
            assertTrue(f.tracked().isEmpty());
        } finally {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
            Configs.Core.WORK_MODE.setOptionListValue(workMode);
        }
    }

    @Test void pressureBatchChecksEachRemainderOnceAndKeepsTheSamePriority() throws Exception {
        try (var f = new MaterialSelectionFixture()) {
            var entries = new ArrayList<OrderedStorageEntry>();
            var borrowed = new ItemStack(Items.DIRT, 16);
            for (int slot : new int[] {8, 0, 6, 1, 4, 3, 5, 2, 7, 9}) {
                var stack = slot == 1 ? new ItemStack(Items.STONE, 16) : borrowed.copy();
                if (slot != 9) f.player.getInventory().setItem(slot, stack);
                long lastUse = slot == 7 ? 190 : slot == 6 ? 30 : 10;
                entries.add(new OrderedStorageEntry(stack, ItemStack.EMPTY, slot, 10, slot, lastUse));
            }
            var visits = new AtomicInteger();
            var candidates = new AbstractList<OrderedStorageEntry>() {
                @Override public int size() { return entries.size(); }
                @Override public OrderedStorageEntry get(int index) {
                    visits.incrementAndGet();
                    return entries.get(index);
                }
                @Override public OrderedStorageEntry remove(int index) { return entries.remove(index); }
            };
            int initialCount = candidates.size();

            var picked = OrderedStoragePolicy.pressureBatch(f.player, candidates, Set.of(Items.STONE), 200, Set::of);

            assertEquals(List.of(2, 3, 4, 5, 8), picked.stream().map(entry -> entry.playerInventorySlot).toList());
            assertEquals(initialCount, visits.get(), "Each candidate is visited once");
        }
    }

    @Test void openedPressureBoxChecksEachRemainingDestinationOnce() throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            f.player.inventory.clearContent();
            f.player.containerMenu = f.player.inventoryMenu;
            var contents = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            contents.set(4, new ItemStack(Items.PISTON, 32));
            contents.set(18, new ItemStack(Items.REDSTONE_TORCH, 16));
            contents.set(22, new ItemStack(Items.GLASS, 16));
            f.borrow(contents, 4, 10, 2);
            contents.set(4, ItemStack.EMPTY);
            f.borrow(contents, 18, 10, 3);
            contents.set(18, ItemStack.EMPTY);
            f.borrow(contents, 22, 10, 4);

            var entries = f.tracked();
            var first = entries.getFirst();
            assertNotNull(first.origin);
            assertEquals(3, entries.size());
            assertTrue(entries.stream().allMatch(entry -> entry.origin == first.origin));
            var menu = new ShulkerBoxMenu(5, f.player.inventory);
            var last = menu.getSlot(22);
            var visits = new AtomicInteger();
            menu.slots.set(22, new Slot(last.container, last.getContainerSlot(), last.x, last.y) {
                @Override public boolean mayPlace(ItemStack stack) {
                    visits.incrementAndGet();
                    return last.mayPlace(stack);
                }
            });

            assertEquals(entries, first.origin.pressureBatch(first, entries, f.player, menu, 200, 40, Set.of()));
            assertEquals(1, visits.get());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void movingPrintKeepsIdleRemaindersAvailable(boolean queuedBeforeMoving) throws Exception {
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var working = Configs.Core.WORK_MODE.getOptionListValue();
        try (var f = new Fixture()) {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            f.arrangeTwoBorrowedStacks(Source.SAME_BOX, false);
            f.level.tick = 200;
            var position = new Vec3(0.5, 65, 20.5);
            CancelledSwapLifecycleTest.set(f.player, Entity.class, "position", position);
            f.player.tickCount = 20;
            f.player.xo = position.x;
            f.player.yo = position.y;
            f.player.zo = position.z;
            if (queuedBeforeMoving) {
                ModLoadUtils.closeScreen = 1;
                assertTrue(f.storage.maintainOrderlyStorage());
                assertTrue(f.storage.hasPendingRestore());
                assertFalse(f.storage.isWaitingForRestoreContainer());
                ModLoadUtils.closeScreen = 0;
            }
            f.player.zo = position.z + 0.216;

            f.adapter.tick();
            assertTrue(f.connection.packets.isEmpty(), "Moving print must not open a box for an idle return");
            assertFalse(f.storage.hasPendingRestore());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
            assertEquals(2, f.tracked().size());

            f.player.zo = position.z;
            f.player.yo = position.y - 0.25;
            f.adapter.tick();
            assertTrue(f.connection.packets.isEmpty(), "Vertical movement also postpones the idle return");

            f.player.yo = position.y;
            f.adapter.tick();
            assertEquals(10, f.click(0).slotNum(), "Ordinary idle returns resume when the player stops moving");
            f.player.zo = position.z + 2;
            f.adapter.tick();
            assertTrue(f.storage.isWaitingForRestoreContainer(), "Moving again preserves the sent open");
            f.acceptReturnMenu();
            f.confirmSwap(4, 2);
            f.confirmSwap(18, 3);
            assertTrue(f.player.closed);
            assertTrue(f.tracked().isEmpty());
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(working);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
        }
    }

    @Test void idleReturnKeepsTheLastLoosePrintReserveWhileWorkIsOn() throws Exception {
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var working = Configs.Core.WORK_MODE.getOptionListValue();
        boolean reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        int limit = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        boolean enabled = Configs.Core.WORK_SWITCH.getBooleanValue();
        try (var f = new MaterialSelectionFixture()) {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            var stack = new ItemStack(Items.STONE);
            f.player.getInventory().setItem(2, stack);
            var borrowed = new OrderedStorageEntry(stack, ItemStack.EMPTY, 8, 10, 2, 0);
            var entries = List.of(borrowed);
            assertNull(OrderedStoragePolicy.selectRestoreCandidate(f.player, entries, java.util.Set.of(), 150, 40, false, true));
            assertSame(borrowed, OrderedStoragePolicy.selectRestoreCandidate(f.player, entries, java.util.Set.of(), 150, 40, false, false),
                    "A withdrawal for a different material can still free space under inventory pressure");
            f.player.getInventory().setItem(12, stack.copy());
            assertSame(borrowed, OrderedStoragePolicy.selectRestoreCandidate(f.player, entries, java.util.Set.of(), 150, 40, false, true),
                    "The other loose stone covers the reserve");
            f.player.getInventory().setItem(12, ItemStack.EMPTY);
            Configs.Core.WORK_SWITCH.setBooleanValue(false);
            assertSame(borrowed, OrderedStoragePolicy.selectRestoreCandidate(f.player, entries, java.util.Set.of(), 150, 40, false, true));
        } finally {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
            Configs.Core.WORK_MODE.setOptionListValue(working);
            Configs.Core.WORK_SWITCH.setBooleanValue(enabled);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(limit);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(reserve);
        }
    }

    @ParameterizedTest @ValueSource(ints = {6, 10})
    void nativePickFallbackProtectsTheCounterpartOfAnOrderedSwap(int boxSlot) throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            var before = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            before.set(4, new ItemStack(Items.PISTON, 32));
            f.player.inventory.setItem(2, new ItemStack(Items.COPPER_BLOCK, 16));
            f.borrow(before, 4, boxSlot, 2);

            assertTrue(f.adapter.protectsStoredCounterpart(Items.COPPER_BLOCK));
            assertFalse(f.adapter.protectsStoredCounterpart(Items.PISTON));
            Configs.Placement.STORE_ORDERLY.setBooleanValue(false);
            assertFalse(f.adapter.protectsStoredCounterpart(Items.COPPER_BLOCK));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void personalStockMergedIntoABorrowedStackStaysInThePlayerInventory(boolean opening) throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            var before = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            before.set(4, new ItemStack(Items.PISTON, 16));
            f.borrow(before, 4, 10, 2);
            f.level.tick = 200;
            if (opening) f.adapter.tick();
            f.player.inventory.getItem(2).grow(32);
            if (opening) f.acceptReturnMenu();
            else f.adapter.tick();
            assertEquals(opening ? 1 : 0, f.connection.packets.size(), "A merged stack cannot authorize a return click");
            assertTrue(f.tracked().isEmpty());
            assertEquals(48, f.player.inventory.getItem(2).getCount());
            f.player.inventory.getItem(2).shrink(40);
            f.level.tick += 120;
            f.adapter.tick();
            assertEquals(opening ? 1 : 0, f.connection.packets.size(), "The eight remaining items have unknown ownership");
        }
    }

    @Test void warehouseFallbackCountsOnlyBoxSlotsThatCanActuallyBeWithdrawn() throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            var before = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            before.set(4, new ItemStack(Items.PISTON, 32));
            before.set(6, new ItemStack(Items.COPPER_BLOCK, 8));
            f.player.inventory.setItem(2, new ItemStack(Items.COPPER_BLOCK, 16));
            f.borrow(before, 4, 10, 2);
            var stock = new CarriedShulkerStock();
            var copper = new net.minecraft.world.item.Item[]{Items.COPPER_BLOCK};
            assertNull(stock.find(f.player, copper, 8, f.storage), "the displaced 16 belong to the outstanding exchange");
            assertEquals(Items.COPPER_BLOCK, stock.find(f.player, copper, 7, f.storage));
            f.storage.reset();
            assertEquals(Items.COPPER_BLOCK, stock.find(f.player, copper, 8, f.storage),
                    "releasing protection changes usable stock with the same carried box component");
        }
    }

    @Test void fullBoxRestoresTheBorrowedStackAndItsOriginalHotbarContents() throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            var before = new ArrayList<>(Collections.nCopies(27, new ItemStack(Items.STONE, 64)));
            before.set(4, new ItemStack(Items.PISTON, 32));
            f.player.inventory.setItem(2, new ItemStack(Items.COPPER_BLOCK, 16));
            f.borrow(before, 4, 10, 2);
            ItemStack sourceBox = f.player.inventory.getItem(10);
            var awaitingReturn = OrderedStorageStacks.snapshotShulker(sourceBox);
            assertEquals(1 << 4, f.storage.reservedSourceSlots(10, sourceBox, awaitingReturn));
            assertEquals(0, f.storage.reservedSourceSlots(11, sourceBox, awaitingReturn));
            f.player.inventory.getItem(2).shrink(1);
            f.level.tick = 200;
            f.adapter.tick();
            assertEquals(10, f.click(0).slotNum());
            f.opened = new ShulkerBoxMenu(7, f.player.inventory);
            f.player.containerMenu = f.opened;
            f.adapter.onContainerOpen(7, MenuType.SHULKER_BOX);
            var contents = OrderedStorageStacks.snapshotShulker(f.player.inventory.getItem(10));
            for (int i = 0; i < 27; i++) f.opened.getSlot(i).set(contents.get(i));
            f.reply(f.opened, 1, f.snapshot(), ItemStack.EMPTY);
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertTrue(ItemStack.matches(new ItemStack(Items.COPPER_BLOCK, 16), f.player.inventory.getItem(2)));
            assertTrue(ItemStack.matches(new ItemStack(Items.PISTON, 31), f.opened.getSlot(4).getItem()));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void idleReturnsKeepTheSameMenuAndUseBothOriginalSlots(boolean saveBoxOnClose) throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.SAME_BOX);
            f.reply(f.opened, f.opened.getStateId(), f.snapshot(), ItemStack.EMPTY);
            f.adapter.tick();
            assertEquals(2, f.connection.packets.size(), "A stale snapshot cannot start the next return");
            assertFalse(f.player.closed);
            var firstReply = f.swapResult(4, 2);
            if (saveBoxOnClose) {
                int carriedBox = f.opened.findSlot(f.player.inventory, 10).orElseThrow();
                firstReply.set(carriedBox, f.player.inventory.getItem(10).copy());
            }
            f.reply(f.opened, f.opened.getStateId() + 1, firstReply, ItemStack.EMPTY);
            assertSame(f.opened, f.player.containerMenu);
            f.assertExclusion();
            f.confirmSwap(18, 3);
            assertTrue(f.player.closed);
            assertEquals(3, f.connection.packets.size(), "One open and one swap for each stack");
            assertTrue(f.tracked().isEmpty());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
            assertEquals(32, f.opened.getSlot(4).getItem().getCount());
            assertEquals(16, f.opened.getSlot(18).getItem().getCount());
        }
    }

    @Test void fullInventoryIdleExchangeReturnsBothRemaindersInOneOpen() throws Exception {
        try (var f = new Fixture()) {
            f.storage.reset();
            for (int slot = 0; slot < 36; slot++) {
                f.player.inventory.setItem(slot, new ItemStack(Items.COPPER_BLOCK, 16));
            }
            var contents = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            contents.set(4, new ItemStack(Items.PISTON, 32));
            contents.set(18, new ItemStack(Items.REDSTONE_TORCH, 16));
            f.borrow(contents, 4, 10, 2);
            contents.set(4, new ItemStack(Items.COPPER_BLOCK, 16));
            f.borrow(contents, 18, 10, 3);
            f.level.tick = 200;
            f.adapter.tick();
            assertEquals(10, f.click(0).slotNum());
            f.opened = new ShulkerBoxMenu(7, f.player.inventory);
            f.player.containerMenu = f.opened;
            f.adapter.onContainerOpen(7, MenuType.SHULKER_BOX);
            var box = OrderedStorageStacks.snapshotShulker(f.player.inventory.getItem(10));
            for (int i = 0; i < box.size(); i++) f.opened.getSlot(i).set(box.get(i));
            f.reply(f.opened, 1, f.snapshot(), ItemStack.EMPTY);
            f.confirmSwap(4, 2);
            assertFalse(f.player.closed);
            f.confirmSwap(18, 3);
            assertTrue(f.player.closed);
            assertEquals(3, f.connection.packets.size());
            assertTrue(f.tracked().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(ints = {40, 200})
    void pressureTriggeredReturnsYieldEvenAfterTheIdleDelay(int tick) throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.SAME_BOX, true, tick);
            assertTrue(f.session().isPressureRecoveryActive());
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size());
            assertEquals(1, f.tracked().size());
            assertEquals(16, f.player.inventory.getItem(3).getCount());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
            f.level.tick++;
            f.adapter.tick();
            assertEquals(2, f.connection.packets.size(), "Printing gets its next work tick");
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void blockedPrintUsesOneOpenForSafeRemaindersAndKeepsRequestedMaterial(boolean protectSecond) throws Exception {
        var previousMode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var previousWorkMode = Configs.Core.WORK_MODE.getOptionListValue();
        try (var f = new Fixture()) {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            f.arrangeTwoBorrowedStacks(Source.SAME_BOX, true);
            var requests = (QuickShulkerRequestController) CancelledSwapLifecycleTest.get(f.adapter, QuickShulkerAdapter.class, "requests");
            requests.requestItem(protectSecond ? Items.REDSTONE_TORCH : Items.GLASS);
            f.level.tick = 100;
            assertTrue(f.storage.tryRestoreForBlockedPrintWithdrawal());
            f.acceptReturnMenu();
            f.confirmSwap(4, 2);
            if (!protectSecond) {
                assertFalse(f.player.closed);
                f.confirmSwap(18, 3);
            }
            assertTrue(f.player.closed);
            assertEquals(protectSecond ? 2 : 3, f.connection.packets.size(), "One box open followed by eligible original-slot swaps");
            assertEquals(protectSecond ? 1 : 0, f.tracked().size());
        } finally {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousMode);
            Configs.Core.WORK_MODE.setOptionListValue(previousWorkMode);
        }
    }

    @ParameterizedTest @CsvSource({"BEDROCK,SINGLE,false", "BEDROCK,SINGLE,true", "PRINTER,SINGLE,false",
            "PRINTER,SINGLE,true", "BEDROCK,MULTI,false", "BEDROCK,MULTI,true", "PRINTER,MULTI,false", "PRINTER,MULTI,true"})
    void lowSpaceWaitsForABatchUnlessAWithdrawalNeedsSpace(PrintModeType mode, WorkingModeType workMode, boolean withdrawal) throws Exception {
        var previousMode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var previousWorkMode = Configs.Core.WORK_MODE.getOptionListValue();
        boolean print = Configs.Core.PRINT.getBooleanValue(), bedrock = Configs.Hotkeys.BEDROCK.getBooleanValue();
        try (var f = new Fixture()) {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
            Configs.Core.WORK_MODE.setOptionListValue(workMode);
            Configs.Core.PRINT.setBooleanValue(mode == PrintModeType.PRINTER);
            Configs.Hotkeys.BEDROCK.setBooleanValue(mode == PrintModeType.BEDROCK);
            f.arrangeTwoBorrowedStacks(Source.SAME_BOX, true);
            f.level.tick = 50;
            f.adapter.tick();
            assertTrue(f.connection.packets.isEmpty());
            if (withdrawal) {
                assertTrue(f.storage.tryRestoreForInventoryPressure());
            } else {
                f.level.tick = 100;
                f.adapter.tick();
            }
            assertEquals(1, f.connection.packets.size());
            f.acceptReturnMenu();
            f.confirmSwap(4, 2);
            if (!withdrawal) {
                assertFalse(f.player.closed);
                f.confirmSwap(18, 3);
            }
            assertTrue(f.player.closed);
            assertEquals(withdrawal ? 1 : 0, f.tracked().size());
        } finally {
            Configs.Core.PRINT.setBooleanValue(print);
            Configs.Hotkeys.BEDROCK.setBooleanValue(bedrock);
            Configs.Core.WORK_MODE.setOptionListValue(previousWorkMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousMode);
        }
    }

    @ParameterizedTest @EnumSource(Replacement.class)
    void changingTheCarriedBoxInTheFirstSwapReplyStopsTheNextReturn(Replacement replacement) throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.SAME_BOX);
            var reply = f.swapResult(4, 2);
            int carriedBox = f.opened.findSlot(f.player.inventory, 10).orElseThrow();
            reply.set(carriedBox, switch (replacement) {
                case REMOVED -> ItemStack.EMPTY;
                case DIFFERENT_COLOR -> new ItemStack(Items.RED_SHULKER_BOX);
                case DIFFERENT_CONTENTS -> QuickShulkerQueryFixture.box(new ItemStack(Items.DIAMOND));
            });
            f.reply(f.opened, f.opened.getStateId() + 1, reply, ItemStack.EMPTY);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size(), "A changed carried box cannot receive a follow-up swap");
            assertEquals(1, f.tracked().size());
            assertEquals(16, f.player.inventory.getItem(3).getCount());
            assertTrue(f.opened.getSlot(18).getItem().isEmpty());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
        }
    }

    @Test void aNewPrinterRequestYieldsTheMenuAfterTheCurrentSwap() throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.SAME_BOX);
            var requests = f.runtime.materialRequests();
            var reservation = requests.request(Items.DIAMOND, MaterialRequest.Source.PRINT);
            assertEquals(MaterialReservation.State.PENDING, reservation.state());
            assertTrue(requests.isBusy());
            f.assertExclusion();
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size());
            assertEquals(1, f.tracked().size());
            assertEquals(16, f.player.inventory.getItem(3).getCount());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
        }
    }

    @Test void identicalLookingBoxesInDifferentInventorySlotsKeepSeparateReturns() throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.DIFFERENT_SLOT);
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size());
            assertEquals(1, f.tracked().size());
            assertTrue(f.opened.getSlot(18).getItem().isEmpty());
            assertEquals(16, f.player.inventory.getItem(3).getCount());

            f.level.tick += 2;
            f.adapter.tick();
            assertEquals(3, f.connection.packets.size());
            assertEquals(11, f.click(2).slotNum(), "Open the second physical box");
        }
    }

    @Test void replacingAnEmptyBoxAtTheSameSlotDoesNotLinkEarlierBorrowedMaterial() throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.REPLACEMENT_IN_SAME_SLOT);
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size());
            assertEquals(1, f.tracked().size());
            assertTrue(f.opened.getSlot(18).getItem().isEmpty());
            assertEquals(16, f.player.inventory.getItem(3).getCount());
        }
    }

    @Test void disablingOrderlyWithTheFirstSwapInFlightNeverStartsTheSecond() throws Exception {
        try (var f = new Fixture()) {
            f.borrowAndOpen(Source.SAME_BOX);
            Configs.Placement.STORE_ORDERLY.setBooleanValue(false);
            f.adapter.tick();
            f.assertExclusion();
            assertFalse(f.player.closed);
            f.confirmSwap(4, 2);
            assertTrue(f.player.closed);
            assertEquals(2, f.connection.packets.size());
            assertEquals(16, f.player.inventory.getItem(3).getCount());
            assertTrue(f.opened.getSlot(18).getItem().isEmpty());
            assertFalse(f.broker.isResourceHeld(ResourceLease.INVENTORY));
        }
    }

    static class Fixture extends BedrockOrderedStorageBoundaryTest.Fixture {
        ShulkerBoxMenu opened;

        Fixture() throws Exception {
            CancelledSwapLifecycleTest.set(runtime, PrinterRuntime.class, "materialRequests",
                    new MaterialRequestCoordinator(List.of(adapter)));
        }

        void borrowAndOpen(Source source) throws Exception {
            borrowAndOpen(source, false, 200);
        }

        void borrowAndOpen(Source source, boolean pressure, int tick) throws Exception {
            arrangeTwoBorrowedStacks(source, pressure);
            level.tick = tick;
            if (pressure && tick == 40) {
                level.tick = 39;
                adapter.tick();
                assertFalse(storage.tryRestoreForInventoryPressure());
                assertTrue(connection.packets.isEmpty(), "Recently borrowed printing material stays available even with one free slot");
                level.tick = tick;
            }
            if (pressure) assertTrue(storage.tryRestoreForInventoryPressure());
            adapter.tick();
            assertEquals(1, connection.packets.size());
            assertEquals(10, click(0).slotNum());
            acceptReturnMenu();
            assertEquals(2, connection.packets.size());
        }

        void arrangeTwoBorrowedStacks(Source source, boolean pressure) throws Exception {
            storage.reset();
            player.containerMenu = player.inventoryMenu;
            player.inventory.setItem(9, ItemStack.EMPTY);
            var pistons = new ItemStack(Items.PISTON, 32);
            var torches = new ItemStack(Items.REDSTONE_TORCH, 16);
            var beforeFirst = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            beforeFirst.set(4, pistons);
            if (source == Source.SAME_BOX) beforeFirst.set(18, torches);
            borrow(beforeFirst, 4, 10, 2);
            var beforeSecond = new ArrayList<>(Collections.nCopies(27, ItemStack.EMPTY));
            beforeSecond.set(18, torches);
            borrow(beforeSecond, 18, source == Source.DIFFERENT_SLOT ? 11 : 10, 3);
            if (pressure) {
                // Leave one empty slot to exercise the emergency pressure threshold.
                for (int slot = 0; slot < 36; slot++) {
                    if (slot != 13 && player.inventory.getItem(slot).isEmpty()) {
                        player.inventory.setItem(slot, new ItemStack(Items.STONE, 64));
                    }
                }
            }
        }

        void acceptReturnMenu() {
            opened = new ShulkerBoxMenu(7, player.inventory);
            player.containerMenu = opened;
            adapter.onContainerOpen(7, MenuType.SHULKER_BOX);
            reply(opened, 1, snapshot(), ItemStack.EMPTY);
        }

        void borrow(List<ItemStack> before, int originalSlot, int boxSlot, int hotbarSlot) throws Exception {
            var box = QuickShulkerQueryFixture.box(before.toArray(ItemStack[]::new));
            player.inventory.setItem(boxSlot, box.copy());
            var menu = new ShulkerBoxMenu(5 + hotbarSlot, player.inventory);
            player.containerMenu = menu;
            var session = (QuickShulkerContainerSession) CancelledSwapLifecycleTest.get(
                    storage, OrderedStorageController.class, "containerSession");
            session.begin(box, true);
            session.opened(menu.containerId, MenuType.SHULKER_BOX);
            for (int i = 0; i < before.size(); i++) menu.getSlot(i).set(before.get(i).copy());
            assertTrue(session.confirm(menu.containerId,
                    menu.slots.stream().map(slot -> slot.getItem().copy()).toList(), ItemStack.EMPTY));
            session.bindOwnedMenu(client);
            menu.clicked(originalSlot, hotbarSlot, ContainerInput.SWAP, player);
            player.inventory.getItem(boxSlot).set(DataComponents.CONTAINER, ItemContainerContents.fromItems(
                    menu.slots.subList(0, 27).stream().map(slot -> slot.getItem().copy()).toList()));
            storage.newItem(before.get(originalSlot), box, originalSlot,
                    player.inventoryMenu.findSlot(player.inventory, boxSlot).orElseThrow(), hotbarSlot);
            session.reset();
            player.containerMenu = player.inventoryMenu;
        }

        ServerboundContainerClickPacket click(int index) {
            return assertInstanceOf(ServerboundContainerClickPacket.class, connection.packets.get(index));
        }

        List<ItemStack> snapshot() {
            return opened.slots.stream().map(slot -> slot.getItem().copy()).toList();
        }

        void confirmSwap(int originalSlot, int hotbarSlot) {
            reply(opened, opened.getStateId() + 1, swapResult(originalSlot, hotbarSlot), ItemStack.EMPTY);
        }

        List<ItemStack> swapResult(int originalSlot, int hotbarSlot) {
            var packet = click(connection.packets.size() - 1);
            assertEquals(opened.containerId, packet.containerId());
            assertEquals(ContainerInput.SWAP, packet.containerInput());
            assertEquals(originalSlot, packet.slotNum());
            assertEquals(hotbarSlot, packet.buttonNum());
            var items = new ArrayList<>(snapshot());
            int source = opened.findSlot(player.inventory, hotbarSlot).orElseThrow();
            Collections.swap(items, originalSlot, source);
            var box = items.get(opened.findSlot(player.inventory, 10).orElseThrow());
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items.subList(0, 27)));
            return items;
        }
    }
}
//#endif
