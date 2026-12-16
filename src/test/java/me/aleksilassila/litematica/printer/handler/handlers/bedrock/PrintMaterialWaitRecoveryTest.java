//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.handler.handlers.print.FallingPlacementTracker;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerAdapter;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerRequestController;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real executor may become ready without any increase in per-item inventory totals. */
class PrintMaterialWaitRecoveryTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void unrelatedGainsPreserveMaterialWaitsAndMatchingGainsWakeTheOriginalTarget() throws Exception {
        try (var f = new MaterialFixture()) {
            var loop = get(f.handler, FeatureModuleBase.class, "runtimeLoop");
            var inventoryChanged = loop.getClass().getDeclaredMethod("wakeForInventoryChange");
            inventoryChanged.setAccessible(true);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(false);
            f.availability.tick(f.client.player);
            inventoryChanged.invoke(loop);
            f.advance(1);
            assertEquals(List.of(TARGET), f.handler.positions());
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            f.handler.execute();
            assertEquals(1, f.handler.getPendingIterationWorkCount());

            f.client.player.getInventory().setItem(1, new ItemStack(Items.DIRT));
            f.availability.tick(f.client.player);
            inventoryChanged.invoke(loop);
            f.advance(2);
            assertTrue(f.handler.positions().isEmpty());
            assertEquals(1, f.handler.getPendingIterationWorkCount(), "Dirt must preserve the stone wait");

            long beforeDelivery = f.availability.gainRevision();
            f.client.player.getInventory().setItem(0, new ItemStack(Items.STONE));
            f.client.player.getInventory().setItem(3, new ItemStack(Items.SAND));
            f.availability.tick(f.client.player);
            assertTrue(f.availability.gainedSince(new Item[]{Items.SAND}, beforeDelivery));
            f.client.player.getInventory().setItem(2, new ItemStack(Items.GRAVEL));
            f.availability.tick(f.client.player);
            inventoryChanged.invoke(loop);
            f.advance(3);
            assertEquals(List.of(TARGET), f.handler.positions(), "A slower module must still observe the stone gain");
        }
    }

    @Test void aNewQuickShulkerMakesItsContentsAvailableBeforeTheFallback() throws Exception {
        boolean oldQuick = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        try (var f = new MaterialFixture()) {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            f.availability.tick(f.client.player);
            long before = f.availability.gainRevision();
            ItemStack box = new ItemStack(Items.SHULKER_BOX);
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE))));
            f.client.player.getInventory().setItem(0, box);
            f.availability.tick(f.client.player);
            assertTrue(f.availability.gainedSince(new Item[]{Items.STONE}, before));
            assertFalse(f.availability.gainedSince(new Item[]{Items.DIRT}, before));
        } finally {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuick);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyingAHotbarSlotResumesAnEmptyHandClickBeforeItsRetryDeadline(boolean wire) throws Exception {
        try (var f = new MaterialFixture()) {
            f.waitForEmptyHandClick(wire);
            long gain = f.availability.gainRevision();

            f.client.player.getInventory().setItem(1, ItemStack.EMPTY);
            f.sampleInventoryChange();
            f.advance(2);

            assertEquals(gain, f.availability.gainRevision(), "An empty slot is not a material gain");
            assertEquals(List.of(TARGET), f.handler.positions());
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            f.handler.execute();
            assertEquals(1, f.queueAttempts);
            assertEquals(0, f.providerRequests);
        }
    }

    @Test void unrelatedStockDoesNotWakeAnEmptyHandClick() throws Exception {
        try (var f = new MaterialFixture()) {
            f.waitForEmptyHandClick(false);

            f.client.player.getInventory().setItem(1, new ItemStack(Items.DIRT));
            f.sampleInventoryChange();
            f.advance(2);
            assertTrue(f.handler.positions().isEmpty(), "A gained item did not free a slot");

            f.runtime.events().publish(new RuntimeEvent.MaterialAvailabilityChanged());
            f.advance(3);
            assertTrue(f.handler.positions().isEmpty(), "Warehouse stock did not free a slot");
            assertEquals(0, f.providerRequests);
        }
    }

    @Test void onlyAnActualCarriedBoxStockGainWakesTheMatchingMaterial() throws Exception {
        boolean oldQuick = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        try (var f = new MaterialFixture()) {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            var inv = f.client.player.getInventory();
            var first = new ItemStack(Items.BLUE_SHULKER_BOX);
            var second = new ItemStack(Items.BLUE_SHULKER_BOX);
            first.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.ICE, 8))));
            second.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE, 4))));
            inv.setItem(9, first);
            inv.setItem(10, second);
            f.availability.tick(f.client.player);
            long before = f.availability.gainRevision();
            for (int tick = 0; tick < 30; tick++) f.availability.tick(f.client.player);
            inv.setItem(9, second);
            inv.setItem(10, first);
            f.availability.tick(f.client.player);
            first.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.ICE, 2))));
            f.availability.tick(f.client.player);
            assertEquals(before, f.availability.gainRevision(), "Idle ticks, moving same-colour boxes and consuming ice are not gains");

            Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            f.availability.tick(f.client.player);
            first.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.ICE, 32))));
            f.availability.tick(f.client.player);
            assertEquals(before, f.availability.gainRevision(), "A disabled source must not wake print targets");
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);
            f.availability.tick(f.client.player);
            assertTrue(f.availability.gainedSince(new Item[]{Items.ICE}, before));
            assertFalse(f.availability.gainedSince(new Item[]{Items.COBBLESTONE}, before));

            long enabled = f.availability.gainRevision();
            inv.setItem(11, new ItemStack(Items.ICE, 4));
            f.availability.tick(f.client.player);
            assertTrue(f.availability.gainedSince(new Item[]{Items.ICE}, enabled));
            long beforeReturn = f.availability.gainRevision();
            inv.setItem(11, ItemStack.EMPTY);
            first.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.ICE, 36))));
            f.availability.tick(f.client.player);
            assertEquals(beforeReturn, f.availability.gainRevision(), "Returning loose leftovers must not wake the same wait");
        } finally {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuick);
        }
    }

    @Test void providerStockWakesMaterialWaitsWithoutDiscardingBufferedOrWorldBlockedWork() throws Exception {
        try (var f = new MaterialFixture()) {
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(true);
            f.advance(1);
            var targets = (PrintTargetScheduler) get(f.handler, PrintHandler.class, "targets");
            var sorted = (SortedSchematicTargetQueue) get(targets, PrintTargetScheduler.class, "sortedTargets");
            BlockPos ready = TARGET.below(), worldBlocked = TARGET.above();
            sorted.requeue(ready);
            targets.deferUntil(worldBlocked, 10);
            targets.waitForMaterial(TARGET, 1, false, new Item[]{Items.STONE});

            f.runtime.events().publish(new RuntimeEvent.MaterialAvailabilityChanged());

            var round = targets.readyOrdinaryTargets(2).iterator();
            assertEquals(ready, round.next());
            assertEquals(TARGET, round.next());
            assertFalse(round.hasNext());
            assertTrue(targets.retainedTargets().contains(worldBlocked));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void newInventorySpaceWakesOnlyWithdrawalsBlockedBySpace(boolean sorted) throws Exception {
        var quickShulker = Configs.Placement.QUICK_SHULKER;
        boolean oldQuickShulker = quickShulker.getBooleanValue();
        try (var f = new MaterialFixture()) {
            quickShulker.setBooleanValue(true);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(sorted);
            var inventory = f.client.player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                if (InventoryUtils.isMaterialSlot(slot)) inventory.setItem(slot, new ItemStack(Items.IRON_PICKAXE));
            }
            var box = new ItemStack(Items.SHULKER_BOX);
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(
                    List.of(new ItemStack(Items.STONE, 8), new ItemStack(Items.GLASS, 8))));
            inventory.setItem(9, box);
            f.sampleInventoryChange();
            f.advance(1);
            var targets = (PrintTargetScheduler) get(f.handler, PrintHandler.class, "targets");
            var missing = TARGET.above();
            targets.waitForMaterial(TARGET, 1, false, new Item[]{Items.STONE});
            targets.waitForMaterial(missing, 1, false, new Item[]{Items.GLASS});
            f.rememberSpaceBlock(Items.STONE);
            long before = f.availability.gainRevision();

            inventory.setItem(40, ItemStack.EMPTY);
            f.sampleInventoryChange();
            f.advance(2);
            assertFalse(targets.readyOrdinaryTargets(2).iterator().hasNext(), "The offhand is not a box withdrawal destination");

            inventory.setItem(35, ItemStack.EMPTY);
            f.sampleInventoryChange();
            f.advance(3);
            assertEquals(before, f.availability.gainRevision());
            var ready = targets.readyOrdinaryTargets(3).iterator();
            assertTrue(ready.hasNext(), "The box-backed wait should resume as soon as the main slot becomes available");
            assertEquals(TARGET, ready.next());
            assertFalse(ready.hasNext(), "Box stock alone does not justify interrupting the other material wait");
        } finally {
            quickShulker.setBooleanValue(oldQuickShulker);
        }
    }

    @Test void loweringTheReserveWithoutAnInventoryGainCannotParkAnOrdinaryTargetForever() throws Exception {
        try (var f = new MaterialFixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(16);
            f.client.player.getInventory().setItem(0, new ItemStack(Items.STONE, 16));
            InventoryUtils.setSelectedSlot(f.client.player.getInventory(), 0);
            f.availability.tick(f.client.player);
            long gain = f.availability.gainRevision();
            f.advance(1);
            assertEquals(List.of(TARGET), f.handler.positions());
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            f.handler.execute();
            assertEquals(0, f.queueAttempts, "The reserve guard must still reject consumption of the last reserved items");
            assertTrue(f.handler.getPendingIterationWorkCount() > 0);

            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(0);
            f.availability.tick(f.client.player);
            assertEquals(gain, f.availability.gainRevision(), "Changing a reserve cannot masquerade as inventory gain");
            f.advance(2);
            assertTrue(f.handler.positions().isEmpty());
            f.wake(TARGET.below());
            f.advance(6);
            assertTrue(f.handler.positions().isEmpty(), "Neighbour traffic must not turn material waits into hot retries");
            f.advance(21);

            assertEquals(List.of(TARGET), f.handler.positions(), "A bounded slow material recheck must recover without movement, a gain or a world event");
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            assertSame(f.client, f.handler.getContext().client, "The headless action context must use this fixture's singleton client");
            f.handler.execute();
            assertEquals(1, f.queueAttempts, "The real executor must progress after the reserve becomes satisfiable: "
                    + f.runtime.hudStats().snapshot(me.aleksilassila.litematica.printer.handler.HudStatsManager.Mode.PRINT).lastReason());
            assertEquals(16, f.client.player.getMainHandItem().getCount(), "The boundary fixture does not predict material consumption");
        }
    }

    @Test void aPendingProviderAndPredictedSlotConfirmationResumeWithoutANetMaterialGain() throws Exception {
        try (var f = new MaterialFixture()) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(false);
            f.client.player.getInventory().setItem(0, new ItemStack(Items.STONE, 16));
            InventoryUtils.setSelectedSlot(f.client.player.getInventory(), 0);
            f.availability.tick(f.client.player);
            long gain = f.availability.gainRevision();
            f.advance(1);
            f.providerPending = true;
            f.requests.request(Items.STONE, MaterialRequest.Source.PRINT);
            f.runtime.inventorySwitchGuard().markSwitchIfNeeded(Items.STONE);
            assertTrue(f.runtime.inventorySwitchGuard().isWaiting(), "A same-tick matching hand is still only a predicted slot change");
            assertEquals(List.of(TARGET), f.handler.positions());
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            assertTrue(f.handler.execute(), "A busy provider's PENDING result really stops this printer iteration");
            assertEquals(0, f.queueAttempts);

            f.providerPending = false;
            f.requests.tick();
            f.advance(2);
            f.availability.tick(f.client.player);
            assertFalse(f.runtime.inventorySwitchGuard().isWaiting());
            assertFalse(f.requests.isBusy());
            assertEquals(gain, f.availability.gainRevision(), "Slot confirmation and provider completion do not imply a material gain");

            assertEquals(List.of(TARGET), f.handler.positions(), "An active retrieval wait must get a next-tick retry after it completes");
            assertTrue(f.handler.canIterationBlockPos(TARGET));
            assertSame(f.client, f.handler.getContext().client, "The headless action context must use this fixture's singleton client");
            f.handler.execute();
            assertEquals(1, f.queueAttempts, "The recovered provider must reach the action boundary: "
                    + f.runtime.hudStats().snapshot(me.aleksilassila.litematica.printer.handler.HudStatsManager.Mode.PRINT).lastReason());
        }
    }

    private static final class WaitingPrintHandler extends PrintHandler {
        private boolean firstOffer = true;
        WaitingPrintHandler(PrinterRuntime runtime) { super(runtime); }
        List<BlockPos> positions() {
            var result = new java.util.ArrayList<BlockPos>();
            for (BlockPos pos : super.getIterationPositions(new PrinterBox(TARGET))) result.add(pos);
            return result;
        }
        boolean execute() {
            var skip = new AtomicReference<>(false);
            super.executeIteration(TARGET, skip);
            return skip.get();
        }
        void prepareTick() { super.preprocess(); }
        @Override protected List<PrinterBox> getScanSourceBoxes(PrinterBox box) { return List.of(box); }
        @Override protected boolean canReachIterationPosition(BlockPos pos) { return true; }
        @Override protected boolean isInSelectionRange(BlockPos pos) { return true; }
        @Override protected Iterable<BlockPos> getCachedFilteredIterationPositions(
                PrinterBox box, ScanIntent intent, Predicate<BlockPos> predicate) {
            if (!this.firstOffer) return List.of();
            this.firstOffer = false;
            return predicate.test(TARGET) ? List.of(TARGET) : List.of();
        }
    }

    private static final class TimedLevel extends TestLevel {
        long now;
        @Override public long getGameTime() { return this.now; }
    }

    private static final class MaterialFixture extends Fixture {
        final boolean oldSorted = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue();
        final boolean oldReserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        final int oldReserveCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        final boolean oldPrecision = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
        final boolean oldRenderHolding = Configs.Core.RENDER_ONLY_HOLDING_ITEMS.getBooleanValue();
        final boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        final boolean oldNoteTuning = Configs.Print.NOTE_BLOCK_TUNING.getBooleanValue();
        final Field schematicField = SchematicWorldHandler.class.getDeclaredField("world");
        final Object oldSchematic;
        final TimedLevel world;
        final WaitingPrintHandler handler;
        final InventoryAvailabilityTracker availability = new InventoryAvailabilityTracker();
        final MaterialRequestCoordinator requests;
        boolean providerPending;
        int queueAttempts;
        int providerRequests;

        MaterialFixture() throws Exception {
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(false);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(false);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            world = allocate(TimedLevel.class);
            world.blocks = new HashMap<>();
            set(world, Level.class, "isClientSide", true);
            set(world, Level.class, "dimension", Level.OVERWORLD);
            client.level = world;
            set(client.player, Entity.class, "level", world);
            set(client, Minecraft.class, "gui", allocate(Gui.class));
            var schematic = allocate(WaterSupportRegressionTest.Schematic.class);
            schematic.states = new HashMap<>();
            schematic.states.put(TARGET, Blocks.STONE.defaultBlockState());
            schematicField.setAccessible(true);
            oldSchematic = schematicField.get(SchematicWorldHandler.INSTANCE);
            schematicField.set(SchematicWorldHandler.INSTANCE, schematic);
            InventoryProvider unavailable = new InventoryProvider() {
                @Override public String id() { return "material-wait-recheck"; }
                @Override public MaterialReservation request(MaterialRequest request) {
                    providerRequests++;
                    return new MaterialReservation(request.token(), providerPending
                            ? MaterialReservation.State.PENDING : MaterialReservation.State.UNAVAILABLE);
                }
                @Override public MaterialReservation status(MaterialRequest request) { return this.request(request); }
            };
            requests = new MaterialRequestCoordinator(List.of(unavailable));
            var cooldowns = new CooldownUtils();
            var missing = new MissingMaterialTracker();
            var adapter = new LitematicaAdapter();
            set(runtime, PrinterRuntime.class, "timing", RuntimeTiming.disabled());
            set(runtime, PrinterRuntime.class, "scanEngine", new ScanEngine(() -> RuntimeEpoch.INITIAL, () -> world, new ScanCache()));
            set(runtime, PrinterRuntime.class, "actionBroker", new ActionBroker(() -> RuntimeEpoch.INITIAL, () -> null, null));
            set(runtime, PrinterRuntime.class, "cooldownUtils", cooldowns);
            set(runtime, PrinterRuntime.class, "missingMaterials", missing);
            set(runtime, PrinterRuntime.class, "inventoryAvailability", availability);
            set(runtime, PrinterRuntime.class, "litematica", adapter);
            set(runtime, PrinterRuntime.class, "materialRequests", requests);
            handler = new WaitingPrintHandler(runtime);
            ActionPort boundary = (ActionPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ActionPort.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("queueClick")) { queueAttempts++; return true; }
                        if (method.getName().equals("sendQueue")) return ActionPort.SendResult.INTERACTION_REJECTED;
                        return method.getReturnType() == boolean.class ? false : null;
                    });
            set(handler, PrintHandler.class, "placementExecutor", new PrintPlacementExecutor(boundary, cooldowns,
                    runtime.inventorySwitchGuard(), runtime.hudStats(), missing, adapter, new FallingPlacementTracker(), requests,
                    new FluidContainment()));
        }

        void waitForEmptyHandClick(boolean wire) throws Exception {
            var schematic = (WaterSupportRegressionTest.Schematic) SchematicWorldHandler.getSchematicWorld();
            if (wire) {
                var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
                this.world.blocks.put(TARGET, dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                        .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                        .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                        .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE));
                schematic.states.put(TARGET, dot);
            } else {
                Configs.Print.NOTE_BLOCK_TUNING.setBooleanValue(true);
                var note = Blocks.NOTE_BLOCK.defaultBlockState();
                this.world.blocks.put(TARGET, note);
                schematic.states.put(TARGET, note.cycle(NoteBlock.NOTE));
            }
            var inventory = this.client.player.getInventory();
            InventoryUtils.setSelectedSlot(inventory, 0);
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                if (InventoryUtils.isMaterialSlot(slot)) inventory.setItem(slot, new ItemStack(Items.STONE));
            }
            this.sampleInventoryChange();
            this.advance(1);
            assertEquals(List.of(TARGET), this.handler.positions());
            assertTrue(this.handler.canIterationBlockPos(TARGET));
            this.handler.execute();
            assertEquals(0, this.queueAttempts);
            assertEquals(0, this.providerRequests);
        }

        @SuppressWarnings("unchecked")
        void rememberSpaceBlock(Item item) throws Exception {
            var quickShulker = new QuickShulkerAdapter(this.runtime.actionBroker());
            set(this.runtime, PrinterRuntime.class, "quickShulkerAdapter", quickShulker);
            var controller = get(quickShulker, QuickShulkerAdapter.class, "requests");
            ((Set<Item>) get(controller, QuickShulkerRequestController.class, "printSpaceWaits")).add(item);
        }

        void sampleInventoryChange() throws Exception {
            this.availability.tick(this.client.player);
            var loop = get(this.handler, FeatureModuleBase.class, "runtimeLoop");
            var changed = loop.getClass().getDeclaredMethod("wakeForInventoryChange");
            changed.setAccessible(true);
            changed.invoke(loop);
        }

        void advance(long now) throws Exception { world.now = now; tick(now); handler.prepareTick(); }
        void wake(BlockPos pos) throws Exception {
            var targets = (me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler)
                    get(handler, PrintHandler.class, "targets");
            targets.wake(pos);
        }
        @Override public void close() throws Exception {
            schematicField.set(SchematicWorldHandler.INSTANCE, oldSchematic);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(oldSorted);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(oldReserve);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(oldReserveCount);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(oldPrecision);
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS.setBooleanValue(oldRenderHolding);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
            Configs.Print.NOTE_BLOCK_TUNING.setBooleanValue(oldNoteTuning);
            super.close();
        }
    }
}
//#endif
