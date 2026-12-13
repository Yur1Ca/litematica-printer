//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import fi.dy.masa.litematica.world.ChunkSchematic;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collection;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.FeatureLifecycle;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.handler.TickContext;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintWorkflowScheduler;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.printer.action.PlacementPolicy;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The first real residual USE must not wait behind unrelated cold source classification. */
class PrintReadyResidualFastPathTest {
    private static final List<BlockPos> RESIDUALS = List.of(BlockPos.ZERO,
            new BlockPos(3, 0, 0), new BlockPos(6, 0, 0));

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void confirmedDiodeCanBeAdjustedBeforeItsPlacementCooldown(boolean comparator) throws Exception {
        var pos = BlockPos.ZERO;
        int previousCooldown = Configs.Placement.PLACE_COOLDOWN.getIntegerValue();
        try (var f = new FastPathFixture(0, new PrinterBox(pos, pos))) {
            Configs.Placement.PLACE_COOLDOWN.setIntegerValue(8);
            var placed = (comparator ? Blocks.COMPARATOR : Blocks.REPEATER).defaultBlockState();
            var required = comparator
                    ? placed.setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT)
                    : placed.setValue(BlockStateProperties.DELAY, 2);
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            chunks.get(0L).getSections()[4].setBlockState(0, 0, 0, required);
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            blocks.put(pos.below(), Blocks.STONE.defaultBlockState());
            f.client.player.getInventory().setItem(0, new ItemStack(placed.getBlock().asItem(), 1));
            f.targets.invalidateCandidates();
            f.targets.deferUntil(pos, 0L);
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(1, f.dispatch.hits.size(), "The initial device placement must be sent by the real handler");
            var hud = f.runtime.hudStats();
            assertTrue(hud.isPrintPlacementPending(pos));
            blocks.put(pos, placed);
            assertTrue(f.handler.isBlockPosOnCooldown(pos), "Client prediction alone cannot begin the adjustment");
            hud.confirmBlockUpdate(pos, placed);
            assertTrue(hud.isPrintPlacementPending(pos), "An uncorrelated block update cannot settle the pending USE");
            hud.reconcilePrintPrediction(pos, f.dispatch.hits.size(), placed);
            hud.acknowledgeBlockAction(f.dispatch.hits.size());
            assertFalse(f.handler.isBlockPosOnCooldown(pos), "An authoritative placed diode can immediately be adjusted");
            assertEquals(8, f.runtime.cooldownUtils().getRemainingCooldown(f.client.level, "print", pos));

            // Live state can invalidate the exemption even before another confirmation reaches the tracker.
            blocks.put(pos, Blocks.AIR.defaultBlockState());
            assertTrue(f.handler.isBlockPosOnCooldown(pos));
            blocks.put(pos, placed.setValue(BlockStateProperties.HORIZONTAL_FACING,
                    placed.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite()));
            assertTrue(f.handler.isBlockPosOnCooldown(pos));
            blocks.put(pos, placed);
            hud.confirmBlockUpdate(pos, placed);

            // Simulate the consumed placement item and the packet router's wake for the actual adjustment.
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.runtime.scanEngine().invalidate(pos);
            f.targets.wake(pos);
            f.scanTick.invoke(f.scanFixture, 11L);
            f.tick(11L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(2, f.dispatch.hits.size());
            assertEquals(pos, f.dispatch.hits.getLast().getBlockPos());
            assertTrue(hud.isPrintPlacementPending(pos));
            assertTrue(f.handler.isBlockPosOnCooldown(pos), "The adjustment has its own normal cooldown");
            var poweredBeforeAdjustment = placed.setValue(BlockStateProperties.POWERED, true);
            blocks.put(pos, poweredBeforeAdjustment);
            hud.confirmBlockUpdate(pos, poweredBeforeAdjustment);
            assertTrue(f.handler.isBlockPosOnCooldown(pos), "A power change cannot authorize a new adjustment");
            f.runtime.scanEngine().invalidate(pos);
            f.targets.wake(pos);
            for (int i = 0; i < 9; i++) f.runtime.cooldownUtils().tick();
            assertEquals(0, f.runtime.cooldownUtils().getRemainingCooldown(f.client.level, "print", pos));
            f.scanTick.invoke(f.scanFixture, 24L);
            f.tick(24L);
            hud.tick();
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(2, f.dispatch.hits.size(), "The printer must not click again while the first adjustment is pending");
            assertTrue(hud.isPrintPlacementPending(pos));

            var poweredAfterAdjustment = required.setValue(BlockStateProperties.POWERED, true);
            blocks.put(pos, poweredAfterAdjustment);
            hud.confirmBlockUpdate(pos, poweredAfterAdjustment);
            hud.reconcilePrintPrediction(pos, f.dispatch.hits.size(), poweredAfterAdjustment);
            hud.acknowledgeBlockAction(f.dispatch.hits.size());
            assertFalse(hud.isPrintPlacementPending(pos), "The actual mode or delay update completes the adjustment");
        } finally {
            Configs.Placement.PLACE_COOLDOWN.setIntegerValue(previousCooldown);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"unconfirmed", "confirmed", "prepared", "inventoryRecovery", "handLease",
            "reentered", "comparatorReentered"})
    void aConfirmedRepeaterContinuationRunsBeforeAddingANewWithdrawal(String scenario) throws Exception {
        BlockPos missing = BlockPos.ZERO;
        BlockPos diode = new BlockPos(3, 0, 0);
        try (var f = new FastPathFixture(0, new PrinterBox(missing, diode))) {
            boolean comparator = scenario.equals("comparatorReentered");
            var placed = (comparator ? Blocks.COMPARATOR : Blocks.REPEATER).defaultBlockState();
            var goal = comparator ? placed.setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT)
                    : placed.setValue(BlockStateProperties.DELAY, 4);
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(missing.getX(), 0, 0, Blocks.GLASS.defaultBlockState());
            section.setBlockState(diode.getX(), 0, 0, goal);
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            blocks.put(diode.below(), Blocks.STONE.defaultBlockState());
            blocks.put(diode, placed);
            f.client.player.getInventory().clearContent();
            f.targets.invalidateCandidates();
            f.targets.deferUntil(missing, 0L);
            f.targets.deferUntil(diode, 0L);
            f.tick(10L);
            var hud = f.runtime.hudStats();
            hud.trackExpectedBlockState(HudStatsManager.Mode.PRINT, diode, goal, null, true);
            boolean acknowledged = !scenario.equals("unconfirmed");
            boolean reentered = comparator || scenario.equals("reentered");
            if (reentered) f.handler.reach = pos -> !pos.equals(diode);
            if (acknowledged) hud.confirmBlockUpdate(diode, placed);

            long dispatchTick = reentered ? 40L : 11L;
            f.scanTick.invoke(f.scanFixture, dispatchTick);
            f.tick(dispatchTick);
            if (reentered) {
                hud.tick();
                assertNull(hud.confirmedDeviceTarget(diode), "The short-lived cooldown exemption expired outside reach");
                f.handler.reach = pos -> true;
            }
            f.handler.prepareIteration();
            boolean prepared = scenario.equals("prepared");
            if (prepared) {
                f.client.player.getInventory().setItem(0, new ItemStack(Items.GLASS, 2));
                f.targets.waitForHandSwitch(missing, 10L, 31L);
                f.targets.resumeHandSwitch(11L, receipt -> receipt == 31L);
            }
            var precedingUses = new ArrayList<Integer>();
            f.onRequest = () -> precedingUses.add(f.dispatch.hits.size());
            boolean inventoryRecovery = scenario.equals("inventoryRecovery");
            boolean handLease = scenario.equals("handLease");
            if (inventoryRecovery) {
                var sync = f.runtime.inventorySwitchGuard().printInventory();
                var moved = new ItemStack(Items.DIRT, 2);
                f.client.player.getInventory().setItem(2, moved);
                sync.recordSwap(9, ItemStack.EMPTY, 2, moved, true);
                sync.observeInventorySlot(2, ItemStack.EMPTY);
                assertTrue(sync.isConflicted());
                var channel = new EmbeddedChannel();
                try {
                    set(f.transport, Connection.class, "channel", channel);
                    f.handler.runIteration(f.scope);
                    assertEquals(HudStatus.WAITING_ITEM_SYNC, hud.snapshot(HudStatsManager.Mode.PRINT).lastReason());
                    assertTrue(f.runtime.actionBroker().isResourceHeld(ResourceLease.CONTAINER));
                    assertTrue(f.dispatch.hits.isEmpty());
                    assertTrue(precedingUses.isEmpty());
                    var menu = f.client.player.inventoryMenu;
                    sync.observeContent(menu.containerId, menu.getItems(), ItemStack.EMPTY);
                    InventoryRecoveryFence.received(f.transport);
                    sync.onRuntimeEvent(new RuntimeEvent.InventorySynchronized(f.transport));
                    assertFalse(sync.isConflicted());
                    assertFalse(f.runtime.actionBroker().isResourceHeld(ResourceLease.CONTAINER));
                } finally {
                    channel.finishAndReleaseAll();
                }
            } else if (handLease) {
                assertTrue(f.runtime.actionBroker().tryAcquire("test", EnumSet.of(ResourceLease.MAIN_HAND), 1_000_000_000L));
                f.handler.runIteration(f.scope);
                assertTrue(f.dispatch.hits.isEmpty());
                assertTrue(precedingUses.isEmpty());
                f.runtime.actionBroker().releaseOwner("test");
            }
            if (inventoryRecovery || handLease) {
                f.scanTick.invoke(f.scanFixture, 12L);
                f.tick(12L);
                f.handler.prepareIteration();
            }
            f.handler.runIteration(f.scope);

            if (prepared) {
                assertEquals(missing, f.dispatch.hits.getFirst().getBlockPos(),
                        "A previous withdrawal or hand switch keeps its first consumer");
                assertTrue(precedingUses.isEmpty());
            } else if (acknowledged) {
                assertEquals(List.of(diode), f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList());
                assertFalse(precedingUses.contains(0), "A new material request must not run first");
            } else {
                assertEquals(List.of(0), precedingUses, "An unconfirmed device must not delay retrieval");
                assertTrue(f.dispatch.hits.isEmpty(), "Client prediction alone cannot authorize a continuation");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ready", "prepared", "noSnapshot", "outOfReach", "scopeChanged", "disabled", "epochChanged",
            "wireReady", "wireWorldChanged", "wireExpired", "wireConnectionsChanged"})
    void aRecoveryReceiptCanOnlyResumeTheConfirmedDeviceWithinItsLastReachTick(String scenario) throws Exception {
        BlockPos diode = new BlockPos(3, 0, 0);
        BlockPos prepared = diode.east();
        boolean hasPreparedTarget = scenario.equals("prepared");
        boolean work = Configs.Core.WORK_SWITCH.getBooleanValue();
        var workingMode = Configs.Core.WORK_MODE.getOptionListValue();
        var feature = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var channel = new EmbeddedChannel();
        try (var f = new FastPathFixture(0, new PrinterBox(diode, hasPreparedTarget ? prepared : diode))) {
            //#if MC > 260100
            //$$ set(f.client, net.minecraft.client.Minecraft.class, "gui", f.allocate(net.minecraft.client.gui.Gui.class));
            //#endif
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            assertEquals(1, Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue());
            boolean wire = scenario.startsWith("wire");
            var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
            var side = RedstoneSide.SIDE;
            var placed = wire ? dot.setValue(BlockStateProperties.NORTH_REDSTONE, side)
                    .setValue(BlockStateProperties.EAST_REDSTONE, side).setValue(BlockStateProperties.SOUTH_REDSTONE, side)
                    .setValue(BlockStateProperties.WEST_REDSTONE, side) : Blocks.REPEATER.defaultBlockState();
            var goal = wire ? dot : placed.setValue(BlockStateProperties.DELAY, 2);
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            chunks.get(0L).getSections()[4].setBlockState(diode.getX(), 0, 0, goal);
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            blocks.put(diode, placed);
            blocks.put(diode.below(), Blocks.STONE.defaultBlockState());
            f.client.player.getInventory().clearContent();
            f.handler.reach = pos -> f.client.level.getGameTime() <= 11L;
            f.targets.invalidateCandidates();

            f.tick(10L);
            var hud = f.runtime.hudStats();
            hud.trackExpectedBlockState(HudStatsManager.Mode.PRINT, diode, goal, null, true);
            hud.confirmBlockUpdate(diode, placed);
            f.scanTick.invoke(f.scanFixture, 11L);
            f.tick(11L);
            f.handler.prepareIteration();
            f.handler.playerInteractionBox.set(f.scope);
            set(f.transport, Connection.class, "channel", channel);
            var sync = f.runtime.inventorySwitchGuard().printInventory();
            var moved = new ItemStack(Items.DIRT, 2);
            f.client.player.getInventory().setItem(2, moved);
            sync.recordSwap(9, ItemStack.EMPTY, 2, moved, true);
            sync.placed(150);
            sync.observeInventorySlot(2, ItemStack.EMPTY);
            if (hasPreparedTarget) {
                chunks.get(0L).getSections()[4].setBlockState(prepared.getX(), 0, 0, Blocks.DIRT.defaultBlockState());
                f.targets.waitForHandSwitch(prepared, 10L, 1L);
                f.targets.resumeHandSwitch(11L, receipt -> receipt == 1L);
            }

            f.handler.runIteration(f.scope);
            assertTrue(f.runtime.actionBroker().isResourceHeld(ResourceLease.CONTAINER));
            assertTrue(f.dispatch.hits.isEmpty());
            if (!scenario.equals("noSnapshot")) {
                var menu = f.client.player.inventoryMenu;
                sync.observeContent(menu.containerId, menu.getItems(), ItemStack.EMPTY);
            }
            sync.onRuntimeEvent(new RuntimeEvent.BlockActionAcknowledged(f.transport, 150));
            assertTrue(sync.isConflicted(), "An owned recovery still needs its ordered receipt");
            InventoryRecoveryFence.received(f.transport);
            sync.onRuntimeEvent(new RuntimeEvent.InventorySynchronized(f.transport));
            assertFalse(f.runtime.actionBroker().isResourceHeld(ResourceLease.CONTAINER));
            if (scenario.equals("outOfReach")) f.handler.reach = pos -> !pos.equals(diode);
            if (scenario.equals("disabled")) Configs.Core.WORK_SWITCH.setBooleanValue(false);
            if (scenario.equals("epochChanged")) {
                sync.onRuntimeEvent(new RuntimeEvent.EpochChanged(RuntimeEpoch.INITIAL, RuntimeEpoch.INITIAL.next(), "test"));
            }
            ClientLevel level = f.client.level;
            if (scenario.equals("scopeChanged")) f.client.level = null;
            if (scenario.equals("wireWorldChanged")) f.client.level = f.allocate(level.getClass());
            if (scenario.equals("wireExpired")) {
                f.scanTick.invoke(f.scanFixture, 12L);
                f.tick(12L);
            }
            if (scenario.equals("wireConnectionsChanged")) blocks.put(diode, dot.setValue(BlockStateProperties.EAST_REDSTONE, side));
            try {
                // The packet callback drains after the recovery event and its lease release.
                sync.runRecoveryContinuation();
                sync.runRecoveryContinuation();
            } finally {
                f.client.level = level;
            }

            var expected = scenario.equals("ready") || scenario.equals("wireReady") || hasPreparedTarget
                    ? List.of(diode) : List.<BlockPos>of();
            assertEquals(expected, f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList());
            assertEquals(expected.size(), f.transport.packets.stream().filter(ServerboundUseItemOnPacket.class::isInstance).count());
            f.scanTick.invoke(f.scanFixture, 12L);
            f.tick(12L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(expected.size(), f.dispatch.hits.size(), "The target is beyond reach on the following tick");
        } finally {
            channel.finishAndReleaseAll();
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(feature);
            Configs.Core.WORK_MODE.setOptionListValue(workingMode);
            Configs.Core.WORK_SWITCH.setBooleanValue(work);
        }
    }

    @ParameterizedTest
    @CsvSource({"true,0,3", "true,1,0", "false,0,0"})
    void aReservedLastBlockYieldsToLooseMaterialUnlessTheMainInventoryHasSurplus(
            boolean reserve, int extraStone, int expectedX) throws Exception {
        int oldCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        try (var f = new FastPathFixture(7, new PrinterBox(0, 0, 0, 6, 0, 0))) {
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(reserve);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            var inventory = f.client.player.getInventory();
            inventory.setItem(0, new ItemStack(Items.STONE, 1));
            inventory.setItem(9, new ItemStack(Items.GLASS, 2));
            if (extraStone > 0) inventory.setItem(10, new ItemStack(Items.STONE, extraStone));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
            section.setBlockState(3, 0, 0, Blocks.GLASS.defaultBlockState());
            f.handler.prepareIteration();
            f.targets.invalidateCandidates();
            var queue = (me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue)
                    get(f.targets, PrintTargetScheduler.class, "sortedTargets");
            queue.requeue(BlockPos.ZERO);
            queue.requeue(new BlockPos(3, 0, 0));
            var ready = f.targets.readyOrdinaryTargets(1).iterator();
            BlockPos expected = new BlockPos(expectedX, 0, 0);
            assertEquals(expected, f.targets.peekReadyTarget(1));
            assertEquals(expected, ready.next());
        } finally {
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(oldCount);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void synchronousMissingMaterialKnowsItsExactPlacementConsumerOnlyDuringDispatch(boolean piston) throws Exception {
        try (var f = new FastPathFixture(1, new PrinterBox(BlockPos.ZERO, BlockPos.ZERO))) {
            f.client.player.tickCount = 20;
            f.client.player.xo = f.client.player.getX() - .2;
            f.client.player.zo = f.client.player.getZ();
            f.client.player.getInventory().clearContent();
            f.client.player.getInventory().setItem(0, new ItemStack(Items.FEATHER));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var block = piston ? Blocks.PISTON : Blocks.GLASS;
            var material = block.asItem();
            chunks.get(0L).getSections()[4].setBlockState(0, 0, 0, block.defaultBlockState());
            f.onRequest = () -> {
                assertTrue(f.handler.isExecutingPlacementMaterial(material));
                assertFalse(f.handler.isExecutingPlacementMaterial(Items.STONE));
            };
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10L);
            f.handler.prepareIteration();
            assertFalse(f.handler.isExecutingPlacementMaterial(material));
            f.handler.runIteration(f.scope);
            assertEquals(1, f.missingRequests);
            assertFalse(f.handler.isExecutingPlacementMaterial(material), "A remembered action cannot authorize another provider");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"air", "piston", "pistonRetry", "pistonBuffered", "repeaterSetting",
            "hopper", "stairs", "wetStairs", "door", "orderedLever"})
    void openOrdinaryWithdrawalFindsUnbufferedSuppliesAtTheNativeReachEdge(String device) throws Exception {
        boolean work = Configs.Core.WORK_SWITCH.getBooleanValue();
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try (var f = new FastPathFixture(0, new PrinterBox(0, 0, 0, 15, 2, 15))) {
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(me.aleksilassila.litematica.printer.enums.PrintModeType.PRINTER);
            Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.setBooleanValue(true);
            f.installWaterPlayer();
            var player = f.client.player;
            player.getInventory().setItem(40, ItemStack.EMPTY);
            var origin = new BlockPos(8, 0, 8);
            set(player, Entity.class, "position", new Vec3(8.5, 0, 8.5));
            set(player, Entity.class, "blockPosition", origin);
            player.tickCount = 20;
            player.xo = 8.3;
            player.zo = 8.5;
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            boolean lever = device.equals("orderedLever");
            var originBlock = lever ? Blocks.LEVER : Blocks.STONE;
            section.setBlockState(8, 0, 8, originBlock.defaultBlockState());
            section.setBlockState(13, 0, 8, Blocks.GLASS.defaultBlockState());
            section.setBlockState(8, 1, 8, Blocks.DIRT.defaultBlockState());
            var neighbor = switch (device) {
                case "piston", "pistonRetry", "pistonBuffered" -> Blocks.PISTON;
                case "repeaterSetting" -> Blocks.REPEATER;
                case "hopper" -> Blocks.HOPPER;
                case "stairs", "wetStairs" -> Blocks.OAK_STAIRS;
                case "door" -> Blocks.OAK_DOOR;
                default -> Blocks.AIR;
            };
            boolean guideStock = device.equals("hopper") || device.equals("stairs");
            boolean unknown = device.equals("wetStairs") || neighbor == Blocks.OAK_DOOR;
            if (guideStock || unknown) section.setBlockState(10, 0, 8, Blocks.PISTON.defaultBlockState());
            var required = neighbor.defaultBlockState();
            if (device.equals("wetStairs")) required = required.setValue(BlockStateProperties.WATERLOGGED, true);
            if (device.equals("repeaterSetting")) {
                @SuppressWarnings("unchecked")
                var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
                blocks.put(origin.east(), required);
                required = required.setValue(BlockStateProperties.DELAY, 2);
            }
            section.setBlockState(9, 0, 8, required);
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10L);
            f.handler.prepareIteration();
            f.targets.invalidateCandidates();
            var queue = (me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue)
                    get(f.targets, PrintTargetScheduler.class, "sortedTargets");
            queue.requeue(origin);
            assertEquals(origin, f.targets.readyOrdinaryTargets(10).iterator().next());
            assertTrue(f.handler.additionalMaterialsInOpenBox().isEmpty(), "An active withdrawal is required");
            f.targets.waitForMaterial(origin, 10, true, new net.minecraft.world.item.Item[]{originBlock.asItem()});
            if (lever) {
                assertEquals(Set.of(Items.LEVER, Items.GLASS, Items.DIRT), f.handler.movingReturnDemand(Items.LEVER));
                assertTrue(f.handler.upcomingOrdinaryMaterials().isEmpty());
                assertTrue(f.handler.additionalMaterialsInOpenBox().isEmpty());
                section.setBlockState(8, 0, 8, Blocks.AIR.defaultBlockState());
                assertNull(f.handler.movingReturnDemand(Items.LEVER));
                return;
            }
            boolean orderedRetry = device.equals("pistonRetry");
            boolean orderedBuffered = device.equals("pistonBuffered");
            if (orderedRetry) f.targets.deferUntil(origin.east(), 14L);
            if (orderedBuffered) queue.requeue(origin.east());
            assertEquals(orderedBuffered ? 1 : 0, queue.pendingTargetCount());
            var glass = origin.east(5);
            f.reads.clear();
            f.handler.movingReturnDemand(Items.STONE);
            int protectionReads = f.reads.getOrDefault(glass, 0);
            assertEquals(!unknown, protectionReads > 0, "Protection can stop at the first unknown requirement");
            assertEquals(orderedRetry || orderedBuffered || guideStock || unknown ? List.of() : List.of(Items.GLASS),
                    f.handler.upcomingOrdinaryMaterials(), "An ordered retry still fences additional supplies");
            assertEquals(protectionReads, f.reads.getOrDefault(glass, 0));
            var sameBoxMaterials = switch (device) {
                case "piston", "pistonRetry", "pistonBuffered" -> Set.of(Items.GLASS, Items.PISTON);
                default -> Set.of(Items.GLASS);
            };
            assertEquals(sameBoxMaterials, Set.copyOf(f.handler.additionalMaterialsInOpenBox()),
                    "An open box can supply same-layer placements without supplying a repeater setting change");
            int boxReads = f.reads.getOrDefault(glass, 0);
            assertTrue(unknown ? boxReads > protectionReads : boxReads == protectionReads,
                    "Only a partial demand needs a scan when the box has room");
            assertEquals(guideStock ? Set.of() : sameBoxMaterials, Set.copyOf(f.handler.additionalMaterialsInOpenBox(true)),
                    "Reclaiming space near a guided placement does not draw speculative stock");
            var protectedMaterials = switch (device) {
                case "piston", "pistonRetry", "pistonBuffered" -> Set.of(Items.STONE, Items.GLASS, Items.DIRT, Items.PISTON);
                case "repeaterSetting" -> Set.of(Items.STONE, Items.GLASS, Items.DIRT, Items.REPEATER);
                case "hopper", "stairs" -> Set.of(Items.STONE, Items.GLASS, Items.DIRT, Items.PISTON, neighbor.asItem());
                case "wetStairs", "door" -> null;
                default -> Set.of(Items.STONE, Items.GLASS, Items.DIRT);
            };
            assertEquals(protectedMaterials, f.handler.movingReturnDemand(Items.STONE));
            assertEquals(boxReads, f.reads.getOrDefault(glass, 0), "All later callers reuse the result");
            assertEquals(orderedBuffered ? 1 : 0, queue.pendingTargetCount(),
                    "Shopping must not insert predicted targets into the execution queue");
            if (orderedRetry) assertEquals(Set.of(origin, origin.east()), Set.copyOf(f.targets.retainedTargets()));
        } finally {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
            Configs.Core.WORK_SWITCH.setBooleanValue(work);
        }
    }

    @Test void aMovingWithdrawalOffersAllNearbyMaterialsBeforeTheBoxChoosesItsBatch() throws Exception {
        boolean work = Configs.Core.WORK_SWITCH.getBooleanValue();
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try (var f = new FastPathFixture(0, new PrinterBox(0, 0, 0, 15, 0, 15))) {
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(me.aleksilassila.litematica.printer.enums.PrintModeType.PRINTER);
            Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.setBooleanValue(true);
            f.installWaterPlayer();
            var player = f.client.player;
            var origin = new BlockPos(8, 0, 8);
            set(player, Entity.class, "position", new Vec3(8.5, 0, 8.5));
            set(player, Entity.class, "blockPosition", origin);
            player.tickCount = 20;
            player.xo = 8.3;
            player.zo = 8.5;

            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(8, 0, 8, Blocks.STONE.defaultBlockState());
            var palette = BuiltInRegistries.BLOCK.stream().filter(block -> {
                String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
                return path.endsWith("_wool") || path.endsWith("_concrete");
            }).iterator();
            var materials = new HashSet<net.minecraft.world.item.Item>();
            for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(5, 0, 5), new BlockPos(10, 0, 10))) {
                if (pos.equals(origin) || !palette.hasNext()) continue;
                Block block = palette.next();
                section.setBlockState(pos.getX(), 0, pos.getZ(), block.defaultBlockState());
                materials.add(block.asItem());
            }
            assertEquals(32, materials.size());
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10L);
            f.handler.prepareIteration();
            f.targets.invalidateCandidates();
            f.targets.waitForMaterial(origin, 10, true, new net.minecraft.world.item.Item[]{Items.STONE});

            assertEquals(materials, Set.copyOf(f.handler.upcomingOrdinaryMaterials()));
        } finally {
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(mode);
            Configs.Core.WORK_SWITCH.setBooleanValue(work);
        }
    }

    @ParameterizedTest @CsvSource({"false,2,3", "false,1,0", "true,1,0", "true,2,3"})
    void aFreshGroupUsesCarriedSurplusBeforeOpeningABox(boolean perStack, int looseCount, int expectedX) throws Exception {
        boolean oldMode = Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
        int oldCount = Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue();
        int oldThroughput = Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
        try (var f = new FastPathFixture(0, new PrinterBox(0, 0, 0, 6, 0, 0))) {
            Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(0);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(1);
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(perStack);
            var inventory = f.client.player.getInventory();
            inventory.setItem(0, new ItemStack(perStack ? Items.GLASS : Items.FEATHER));
            inventory.setItem(10, new ItemStack(Items.GLASS, looseCount));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
            section.setBlockState(3, 0, 0, Blocks.GLASS.defaultBlockState());
            f.handler.prepareIteration();
            f.targets.invalidateCandidates();
            var queue = (me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue)
                    get(f.targets, PrintTargetScheduler.class, "sortedTargets");
            queue.requeue(BlockPos.ZERO);
            queue.requeue(new BlockPos(3, 0, 0));
            var ready = f.targets.readyOrdinaryTargets(1).iterator();
            assertEquals(expectedX, f.targets.peekReadyTarget(1).getX());
            assertEquals(expectedX, ready.next().getX());
        } finally {
            Configs.Print.PRINT_RESERVE_PER_STACK.setBooleanValue(oldMode);
            Configs.Print.PRINT_RESERVE_ITEM_COUNT.setIntegerValue(oldCount);
            Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(oldThroughput);
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void operationHistoryAndNextPreviewCanBeUsedIndependently(boolean historyOn, boolean previewOn) throws Exception {
        boolean oldHighlights = Configs.Highlight.ENABLED.getBooleanValue();
        boolean oldPreview = Configs.Highlight.NEXT_ENABLED.getBooleanValue();
        boolean oldWork = Configs.Core.WORK_SWITCH.getBooleanValue();
        var oldMode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var oldWorkingMode = Configs.Core.WORK_MODE.getOptionListValue();
        try (var f = new FastPathFixture(4096, new PrinterBox(0, 0, 0, 15, 15, 15))) {
            Configs.Highlight.ENABLED.setBooleanValue(historyOn);
            Configs.Highlight.NEXT_ENABLED.setBooleanValue(previewOn);
            Configs.Core.WORK_SWITCH.setBooleanValue(true);
            Configs.Core.WORK_MODE.setOptionListValue(me.aleksilassila.litematica.printer.enums.WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(me.aleksilassila.litematica.printer.enums.PrintModeType.PRINTER);
            var trace = new me.aleksilassila.litematica.printer.render.OperationHighlights();
            set(f.runtime, PrinterRuntime.class, "operationHighlights", trace);
            f.handler.playerInteractionBox.set(f.scope);
            f.dispatchFirstResidual();
            var operations = trace.snapshot(5000);
            assertEquals(historyOn, !operations.isEmpty());
            if (historyOn) assertEquals(me.aleksilassila.litematica.printer.enums.HighlightType.PLACE, operations.getFirst().type());
            var preview = f.handler.nextIterationPreview();
            if (!previewOn) {
                assertNull(preview);
                return;
            }
            assertNotNull(preview);
            assertTrue(preview.knownTarget());
            assertEquals(RESIDUALS.get(1), preview.pos(), "Preview must match the next ready round, not a cold refill duplicate");
            int reads = f.reads.values().stream().mapToInt(Integer::intValue).sum();
            int pending = f.targets.pendingTargetCount();
            for (int repeat = 0; repeat < 1000; repeat++) assertEquals(preview, f.handler.nextIterationPreview());
            assertEquals(reads, f.reads.values().stream().mapToInt(Integer::intValue).sum());
            assertEquals(pending, f.targets.pendingTargetCount());
            set(f.client.player, Entity.class, "position", new Vec3(1.5, 0, 0.5));
            assertNull(f.handler.nextIterationPreview());
            set(f.client.player, Entity.class, "position", new Vec3(0.5, 0, 0.5));
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(me.aleksilassila.litematica.printer.enums.PrintModeType.MINE);
            assertNull(f.handler.nextIterationPreview());
        } finally {
            Configs.Highlight.ENABLED.setBooleanValue(oldHighlights);
            Configs.Highlight.NEXT_ENABLED.setBooleanValue(oldPreview);
            Configs.Core.WORK_SWITCH.setBooleanValue(oldWork);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldMode);
            Configs.Core.WORK_MODE.setOptionListValue(oldWorkingMode);
        }
    }

    @Test void threeReadyResidualsDispatchBeforeColdRangeReadsRegardlessOfScopeSize() throws Exception {
        int smallReads;
        try (var f = new FastPathFixture(7, new PrinterBox(0, 0, 0, 6, 0, 0))) {
            f.dispatchFirstResidual();
            smallReads = f.dispatch.unrelatedReadsBeforeFirstUse;
        }
        try (var f = new FastPathFixture(4096, new PrinterBox(0, 0, 0, 15, 15, 15))) {
            f.dispatchFirstResidual();

            assertEquals(smallReads, f.dispatch.unrelatedReadsBeforeFirstUse,
                    "Increasing the cold source cannot add unrelated world reads before the same cached action");
            assertEquals(0, f.dispatch.unrelatedReadsBeforeFirstUse,
                    "Three known ready residuals must execute without a cold prefetch first");
            assertTrue(f.unrelatedReads() > f.dispatch.unrelatedReadsBeforeFirstUse,
                    "The actual stopIteration hook still replenishes after dispatch");
        }
    }

    @Test void aDuePistonRecheckCanDispatchANewlyDiscoveredBlockInTheSameTick() throws Exception {
        try (var f = new FastPathFixture(2, new PrinterBox(0, 0, 0, 1, 0, 0))) {
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            var piston = Blocks.STICKY_PISTON.defaultBlockState();
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(0, 0, 0, piston.setValue(BlockStateProperties.EXTENDED, true));
            section.setBlockState(1, 0, 0, Blocks.COBBLESTONE.defaultBlockState());
            blocks.put(BlockPos.ZERO, piston.setValue(BlockStateProperties.EXTENDED, false));
            f.targets.invalidateCandidates();
            f.scanTick.invoke(f.scanFixture, 5L);
            f.tick(5L);
            f.handler.prepareIteration();
            assertFalse(f.handler.canIterationBlockPos(BlockPos.ZERO));
            assertEquals(List.of(BlockPos.ZERO), f.targets.retainedTargets());

            f.scanTick.invoke(f.scanFixture, 9L);
            f.tick(9L);
            f.handler.runIteration(f.scope);
            assertEquals(List.of(BlockPos.ZERO.east()), f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList());
            assertTrue(f.runtime.hudStats().isPrintPlacementPending(BlockPos.ZERO.east()));
            assertEquals(List.of(BlockPos.ZERO), f.targets.retainedTargets());
        }
    }

    @Test void threeMissingRoseBushesDispatchBeforeReadingTheAlreadyMatchingField() throws Exception {
        int smallReads;
        try (var f = new FastPathFixture(7, new PrinterBox(0, 1, 0, 6, 2, 0), true)) {
            f.dispatchFirstResidual();
            smallReads = f.dispatch.unrelatedReadsBeforeFirstUse;
        }
        try (var f = new FastPathFixture(512, new PrinterBox(0, 1, 0, 15, 2, 15), true)) {
            f.dispatchFirstResidual();

            assertEquals(smallReads, f.dispatch.unrelatedReadsBeforeFirstUse,
                    "Three missing rose bushes cannot be delayed by a larger already matching field");
            assertEquals(0, f.dispatch.unrelatedReadsBeforeFirstUse);
            assertEquals(Items.ROSE_BUSH, f.client.player.getMainHandItem().getItem());
            assertTrue(f.unrelatedReads() > 0, "The matching field remains available to post-execution scanning");
        }
    }

    @Test void aFailedReadyPrefixCannotStarveTheLastThreeTargetsAcrossExpensiveGuideSlices() throws Exception {
        int previousWork = Configs.Core.WORK_PER_TICK.getIntegerValue();
        try (var f = new FastPathFixture(4096, new PrinterBox(0, 0, 0, 15, 15, 15))) {
            Configs.Core.WORK_PER_TICK.setIntegerValue(256);
            List<BlockPos> round = new ArrayList<>();
            for (int y = 0; y < 4; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                round.add(new BlockPos(x, y, z));
            round.sort(f.runtime.scanEngine().targetComparator("print_sorted"));
            List<BlockPos> executable = round.subList(1021, 1024);
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            f.targets.invalidateCandidates();
            f.actionNeighborhood.clear();
            for (BlockPos pos : round) {
                section.setBlockState(pos.getX(), pos.getY(), pos.getZ(), executable.contains(pos)
                        ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.TORCH.defaultBlockState());
                f.targets.deferUntil(pos, 0L);
                f.actionNeighborhood.add(pos);
                for (Direction direction : Direction.values()) f.actionNeighborhood.add(pos.relative(direction));
            }
            Object cache = field(f.scanFixture, f.scanFixture.getClass(), "cache");
            Object budget = field(cache, cache.getClass(), "budget");
            // Real guide reads consume deterministic virtual planning time, independent of JVM warmup.
            set(budget, budget.getClass(), "nanoClock", (LongSupplier) () ->
                    f.reads.values().stream().mapToLong(Integer::longValue).sum() * 10_000L);
            for (long now = 10; now < 50 && f.dispatch.hits.size() < 3; now++) {
                f.scanTick.invoke(f.scanFixture, now);
                f.tick(now);
                f.unrelatedReadsAtIterationStart = f.unrelatedReads();
                f.handler.runIteration(f.scope);
            }

            assertEquals(executable, f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList(),
                    "Every initial ready target gets its turn before newly due failed-prefix retries begin another round");
            assertEquals(0, f.dispatch.unrelatedReadsBeforeFirstUse,
                    "The cached tail still dispatches before this tick's unrelated cold range reads");
        } finally {
            Configs.Core.WORK_PER_TICK.setIntegerValue(previousWork);
        }
    }

    @Test void aCompletedRetryRoundGivesTheWarmFreshTailAnExecutionTurn() throws Exception {
        int previousWork = Configs.Core.WORK_PER_TICK.getIntegerValue();
        try (var f = new FastPathFixture(4096, new PrinterBox(0, 0, 0, 15, 15, 15))) {
            Configs.Core.WORK_PER_TICK.setIntegerValue(256);
            List<BlockPos> executable = List.of(new BlockPos(0, 4, 0), new BlockPos(3, 4, 0), new BlockPos(6, 4, 0));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            f.targets.invalidateCandidates();
            f.actionNeighborhood.clear();
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                BlockPos pos = new BlockPos(x, y, z);
                if (y < 4) {
                    section.setBlockState(x, y, z, Blocks.TORCH.defaultBlockState());
                    f.targets.deferUntil(pos, 0L);
                    f.actionNeighborhood.add(pos);
                    for (Direction direction : Direction.values()) f.actionNeighborhood.add(pos.relative(direction));
                } else if (executable.contains(pos)) {
                    section.setBlockState(x, y, z, Blocks.COBBLESTONE.defaultBlockState());
                    f.actionNeighborhood.add(pos);
                    for (Direction direction : Direction.values()) f.actionNeighborhood.add(pos.relative(direction));
                } else blocks.put(pos, section.getBlockState(x, y, z));
            }
            Object cache = field(f.scanFixture, f.scanFixture.getClass(), "cache");
            Object budget = field(cache, cache.getClass(), "budget");
            set(budget, budget.getClass(), "nanoClock", (LongSupplier) () ->
                    f.reads.values().stream().mapToLong(Integer::longValue).sum() * 10_000L);
            boolean warmed = false;
            for (long now = 10; now < 90 && f.dispatch.hits.size() < 3; now++) {
                f.scanTick.invoke(f.scanFixture, now);
                f.tick(now);
                f.unrelatedReadsAtIterationStart = f.unrelatedReads();
                f.handler.runIteration(f.scope);
                warmed |= f.targets.pendingTargetCount() > 1024;
            }

            assertTrue(warmed, "The real post-execution refill must first discover warm work outside the retry set");
            assertEquals(new HashSet<>(executable), new HashSet<>(f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList()),
                    "Continuously due blocked retries cannot monopolize the separate warm fresh buffer");
            assertEquals(3, f.dispatch.hits.size());
            assertEquals(0, f.dispatch.unrelatedReadsBeforeFirstUse,
                    "A warm fresh action still precedes unrelated cold scanning in its dispatch tick");
        } finally {
            Configs.Core.WORK_PER_TICK.setIntegerValue(previousWork);
        }
    }

    @Test void anEarlierWarmTargetKeepsItsGlobalRankAheadOfALaterRetry() throws Exception {
        try (var f = new FastPathFixture(7, new PrinterBox(0, 0, 0, 6, 0, 0))) {
            f.targets.invalidateCandidates();
            f.targets.deferUntil(new BlockPos(6, 0, 0), 0L);
            var fresh = (me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue)
                    get(f.targets, PrintTargetScheduler.class, "sortedTargets");
            fresh.requeue(BlockPos.ZERO);

            f.dispatchFirstResidual();

            assertEquals(0, f.dispatch.unrelatedReadsBeforeFirstUse);
        }
    }

    @Test void unsupportedWaterloggedPrefixStillPlacesEverySlabBody() throws Exception {
        int oldWork = Configs.Core.WORK_PER_TICK.getIntegerValue();
        boolean oldIce = Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        boolean oldSkip = Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue();
        try (var f = new FastPathFixture(8, new PrinterBox(0, 0, 0, 7, 0, 0))) {
            Configs.Core.WORK_PER_TICK.setIntegerValue(256);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(false);
            f.installWaterPlayer();
            f.client.player.getInventory().setItem(0, new ItemStack(Items.OAK_SLAB, 64));
            f.client.player.getInventory().setItem(1, new ItemStack(Items.ICE, 64));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            BlockState drySlab = Blocks.OAK_SLAB.defaultBlockState();
            BlockState wetSlab = drySlab.setValue(BlockStateProperties.WATERLOGGED, true);
            for (int x = 0; x < 8; x++) section.setBlockState(x, 0, 0, x < 7 ? wetSlab : drySlab);
            WorldSchematic schematic = (WorldSchematic) field(f.scanFixture, f.scanFixture.getClass(), "schematic");
            assertEquals(wetSlab, schematic.getBlockState(BlockPos.ZERO));
            assertEquals(drySlab, schematic.getBlockState(new BlockPos(7, 0, 0)));
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            // Discover the mixed workset through the real cold source, without seeded ready targets.
            f.targets.invalidateCandidates();
            var workflows = (PrintWorkflowScheduler) get(f.handler, PrintHandler.class, "printTasks");
            for (long now = 10; now < 42 && f.dispatch.hits.size() < 8; now++) {
                f.scanTick.invoke(f.scanFixture, now);
                f.tick(now);
                f.handler.prepareIteration();
                int sentBefore = f.dispatch.hits.size();
                f.handler.runIteration(f.scope);
                assertTrue(f.dispatch.hits.size() - sentBefore <= 1, "The real one-action-per-tick limit stays intact");
                for (int index = sentBefore; index < f.dispatch.hits.size(); index++) {
                    assertEquals(Items.OAK_SLAB, f.client.player.getMainHandItem().getItem(),
                            "Waiting for water support must place the slab body through the ordinary guide and executor");
                    BlockPos placed = f.dispatch.hits.get(index).getBlockPos();
                    blocks.put(placed, drySlab);
                    f.runtime.hudStats().confirmBlockUpdate(placed, drySlab);
                }
            }

            assertEquals(List.of(BlockPos.ZERO, new BlockPos(1, 0, 0), new BlockPos(2, 0, 0), new BlockPos(3, 0, 0),
                            new BlockPos(4, 0, 0), new BlockPos(5, 0, 0), new BlockPos(6, 0, 0), new BlockPos(7, 0, 0)),
                    f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList(),
                    "All seven unsupported waterlogged bodies and the following dry slab must send ordinary USE");
            assertEquals(0, workflows.pendingTaskCount(), "Manual water must not remain as pending workflow work");
            assertFalse(workflows.hasActiveWorkflow());
            for (int x = 0; x < 8; x++) {
                assertEquals(drySlab, f.client.level.getBlockState(new BlockPos(x, 0, 0)));
                assertTrue(f.client.level.getBlockState(new BlockPos(x, -1, 0)).isAir());
            }
            assertEquals(8, f.transport.packets.stream().filter(ServerboundUseItemOnPacket.class::isInstance).count());
            assertTrue(f.transport.packets.stream().noneMatch(ServerboundPlayerActionPacket.class::isInstance),
                    "Placing the dry bodies while water support is absent must not send any mining action");
        } finally {
            Configs.Core.WORK_PER_TICK.setIntegerValue(oldWork);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(oldIce);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(oldSkip);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void waterWithoutClickableFaceYieldsUntilANeighbourBecomesClickable(boolean nextNeedsIce) throws Exception {
        boolean oldIce = Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        boolean oldSkip = Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue();
        BlockPos first = BlockPos.ZERO, next = first.east(3);
        try (var f = new FastPathFixture(8, new PrinterBox(first, next))) {
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(false);
            f.installWaterPlayer();
            f.client.player.getInventory().setItem(0, new ItemStack(nextNeedsIce ? Items.ICE : Items.OAK_SLAB, 64));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            var dry = Blocks.OAK_SLAB.defaultBlockState();
            var wet = dry.setValue(BlockStateProperties.WATERLOGGED, true);
            section.setBlockState(0, 0, 0, wet);
            section.setBlockState(3, 0, 0, nextNeedsIce ? wet : dry);
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(f.client.level, f.client.level.getClass(), "world");
            // Water underneath permits breaking ice into a source but offers no face for placing the ice.
            for (Direction side : Direction.values()) blocks.put(first.relative(side), Blocks.AIR.defaultBlockState());
            blocks.put(first, Blocks.WATER.defaultBlockState().setValue(BlockStateProperties.LEVEL, 1));
            blocks.put(first.below(), Blocks.WATER.defaultBlockState());
            blocks.put(next, Blocks.AIR.defaultBlockState());
            blocks.put(next.below(), Blocks.STONE.defaultBlockState());
            WorldSchematic schematic = SchematicWorldHandler.getSchematicWorld();
            var tasks = (PrintWorkflowScheduler) get(f.handler, PrintHandler.class, "printTasks");
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10L);
            f.handler.prepareIteration();
            f.targets.invalidateCandidates();
            var head = new SchematicBlockContext(f.client, f.client.level, schematic, first);
            var ice = tasks.buildAction(head);
            assertTrue(ice.hasAction());
            assertNull(ice.action().getValidSide(f.client.level, first));
            tasks.onActionDeferred(head);
            if (nextNeedsIce) {
                var tail = new SchematicBlockContext(f.client, f.client.level, schematic, next);
                assertTrue(tasks.buildAction(tail).hasAction());
                tasks.onActionDeferred(tail);
            } else {
                f.targets.deferUntil(next, 0);
            }
            f.scanTick.invoke(f.scanFixture, 11L);
            f.tick(11L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(List.of(nextNeedsIce ? next.below() : next),
                    f.dispatch.hits.stream().map(BlockHitResult::getBlockPos).toList());

            BlockPos support = first.west();
            blocks.put(support, Blocks.STONE.defaultBlockState());
            f.client.player.getInventory().setItem(0, new ItemStack(Items.ICE, 64));
            f.runtime.events().publish(new me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent.BlockUpdated(
                    support.getX(), support.getY(), support.getZ()));
            f.scanTick.invoke(f.scanFixture, 12L);
            f.tick(12L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(2, f.dispatch.hits.size());
            assertEquals(support, f.dispatch.hits.getLast().getBlockPos());
        } finally {
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(oldIce);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(oldSkip);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void occupiedWaterCellYieldsToNeighbourAndRetriesWhenThePlacementShapeIsClear(boolean finalStair) throws Exception {
        boolean oldIce = Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        boolean oldSkip = Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue();
        var water = BuiltInRegistries.FLUID.wrapAsHolder(net.minecraft.world.level.material.Fluids.WATER);
        var originalTags = water.tags().toList();
        var first = BlockPos.ZERO;
        var next = first.east(3);
        try (var f = new FastPathFixture(8, new PrinterBox(first, next))) {
            WaterSupportRegressionTest.WaterFixture.bindTags(water, List.of(net.minecraft.tags.FluidTags.WATER));
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(true);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(false);
            f.installWaterPlayer();
            var wet = Blocks.QUARTZ_STAIRS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true)
                    .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
            var item = finalStair ? Items.QUARTZ_STAIRS : Items.ICE;
            f.client.player.getInventory().setItem(0, new ItemStack(item, 8));
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(0, 0, 0, wet);
            section.setBlockState(3, 0, 0, wet);
            var world = f.client.level;
            @SuppressWarnings("unchecked")
            var blocks = (Map<BlockPos, BlockState>) field(world, world.getClass(), "world");
            var current = Blocks.WATER.defaultBlockState().setValue(BlockStateProperties.LEVEL, finalStair ? 0 : 1);
            for (var pos : List.of(first, next)) {
                blocks.put(pos, current);
                blocks.put(pos.below(), Blocks.STONE.defaultBlockState());
            }
            var body = f.allocate(net.minecraft.world.entity.decoration.ArmorStand.class);
            body.blocksBuilding = true;
            body.setBoundingBox(new net.minecraft.world.phys.AABB(.2, .1, .65, .8, .9, .95));
            set(world, world.getClass(), "occupant", body);
            var tasks = (PrintWorkflowScheduler) get(f.handler, PrintHandler.class, "printTasks");
            for (var pos : List.of(first, next)) {
                var ctx = new SchematicBlockContext(f.client, world, SchematicWorldHandler.getSchematicWorld(), pos);
                tasks.buildAction(ctx);
                tasks.onActionDeferred(ctx);
            }
            f.scanTick.invoke(f.scanFixture, 11L);
            f.tick(11L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(1, f.dispatch.hits.size());
            assertEquals(next, f.dispatch.hits.getFirst().getBlockPos().atY(0));
            assertFalse(f.runtime.hudStats().isPrintPlacementPending(first));

            // North-facing bottom stairs leave the upper south half empty; ice requires the whole cell clear.
            body.setBoundingBox(finalStair ? new net.minecraft.world.phys.AABB(.2, .65, .65, .8, .95, .95)
                    : new net.minecraft.world.phys.AABB(5, .1, 0, 5.6, 1.9, .6));
            f.scanTick.invoke(f.scanFixture, 12L);
            f.tick(12L);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            assertEquals(2, f.dispatch.hits.size());
            assertEquals(first, f.dispatch.hits.getLast().getBlockPos().atY(0));
            assertTrue(f.runtime.hudStats().isPrintPlacementPending(first));
        } finally {
            WaterSupportRegressionTest.WaterFixture.bindTags(water, originalTags);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(oldIce);
            Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(oldSkip);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"pig", "sheep", "player", "drop", "aboveSlab"})
    void ordinaryConstructionSkipsOnlyEntitiesInsideItsPlacementShape(String occupant) throws Exception {
        BlockPos first = BlockPos.ZERO, next = first.east(3);
        try (var f = new FastPathFixture(0, new PrinterBox(first, next))) {
            f.installWaterPlayer();
            boolean blocked = !occupant.equals("drop") && !occupant.equals("aboveSlab");
            var goal = occupant.equals("pig") ? Blocks.QUARTZ_BLOCK : Blocks.QUARTZ_SLAB;
            @SuppressWarnings("unchecked")
            var chunks = (Map<Long, ChunkSchematic>) field(f.scanFixture, f.scanFixture.getClass(), "chunks");
            var section = chunks.get(0L).getSections()[4];
            section.setBlockState(0, 0, 0, goal.defaultBlockState());
            section.setBlockState(3, 0, 0, Blocks.COBBLESTONE.defaultBlockState());
            Entity entity = switch (occupant) {
                case "pig" -> f.allocate(net.minecraft.world.entity.animal.pig.Pig.class);
                case "player" -> f.client.player;
                case "drop" -> f.allocate(net.minecraft.world.entity.item.ItemEntity.class);
                default -> f.allocate(net.minecraft.world.entity.animal.sheep.Sheep.class);
            };
            if (entity == f.client.player) {
                set(f.client.player.connection, net.minecraft.client.multiplayer.ClientPacketListener.class, "playerInfoMap", new java.util.HashMap<>());
            }
            entity.blocksBuilding = !occupant.equals("drop");
            entity.setBoundingBox(new net.minecraft.world.phys.AABB(.2, occupant.equals("aboveSlab") ? .6 : .1, .2, .8, .95, .8));
            set(f.client.level, f.client.level.getClass(), "occupant", entity);
            f.client.player.getInventory().setItem(0, new ItemStack(blocked ? Items.COBBLESTONE : goal.asItem(), 16));
            f.targets.invalidateCandidates();
            f.targets.deferUntil(first, 0);
            if (blocked) f.targets.deferUntil(next, 0);
            f.scanTick.invoke(f.scanFixture, 10L);
            f.tick(10);
            f.handler.prepareIteration();
            f.handler.runIteration(f.scope);
            if (blocked) {
                assertEquals(0, f.missingRequests, "The blocked position must not request its box");
                assertEquals(List.of(next), f.dispatch.hits.stream().map(hit -> hit.getBlockPos().atY(0)).toList());
                assertFalse(f.runtime.hudStats().isPrintPlacementPending(first));
                long lastOccupiedTick = 13L;
                f.scanTick.invoke(f.scanFixture, lastOccupiedTick);
                f.tick(lastOccupiedTick);
                f.handler.prepareIteration();
                f.handler.runIteration(f.scope);
                assertEquals(0, f.missingRequests);
                assertEquals(1, f.dispatch.hits.size(), "An occupied cell must not consume placement or initiate a retrieval");
                assertTrue(f.targets.retainedTargets().contains(first), "The occupied cell must remain queued for retry");
                entity.setBoundingBox(new net.minecraft.world.phys.AABB(8, 0, 0, 9, 1, 1));
                f.client.player.getInventory().setItem(0, new ItemStack(goal.asItem(), 16));
                // The held cobblestone can take the first action. Allow four ticks from the observed obstruction.
                for (long now = lastOccupiedTick + 1; now <= lastOccupiedTick + 4
                        && !f.runtime.hudStats().isPrintPlacementPending(first); now++) {
                    f.scanTick.invoke(f.scanFixture, now);
                    f.tick(now);
                    f.handler.prepareIteration();
                    f.handler.runIteration(f.scope);
                }
            }
            assertTrue(f.runtime.hudStats().isPrintPlacementPending(first), "Vacated cells and non-blocking entities allow normal placement");
            assertEquals(first, f.dispatch.hits.getLast().getBlockPos().atY(0));
        }
    }

    private static final class CachedPrintHandler extends PrintHandler {
        private Predicate<BlockPos> reach = pos -> true;
        CachedPrintHandler(PrinterRuntime runtime) { super(runtime); }
        void prepareIteration() { this.updateVariables(TickContext.capture()); this.preprocess(); }
        @Override protected List<PrinterBox> getScanSourceBoxes(PrinterBox box) { return List.of(box); }
        @Override protected java.util.function.Predicate<BlockPos> createScanReachPredicate() { return this::canReachIterationPosition; }
        @Override protected java.util.function.Predicate<BlockPos> createSelectionRangePredicate() { return this::isInSelectionRange; }
        @Override protected boolean canReachIterationPosition(BlockPos pos) { return this.reach.test(pos); }
        @Override protected boolean isInSelectionRange(BlockPos pos) { return true; }
        @Override protected boolean isSchematicBlock(BlockPos pos) { return true; }
    }

    private static final class CountedDispatch extends TestGameMode {
        FastPathFixture fixture;
        int unrelatedReadsBeforeFirstUse = -1;
        @Override public InteractionResult litematica_printer$useItemOn(boolean prediction, InteractionHand hand,
                                                                      BlockHitResult hit) {
            assertTrue(prediction);
            assertEquals(InteractionHand.MAIN_HAND, hand);
            if (this.hits.isEmpty()) this.unrelatedReadsBeforeFirstUse =
                    fixture.unrelatedReads() - fixture.unrelatedReadsAtIterationStart;
            this.hits.add(hit);
            var packet = new ServerboundUseItemOnPacket(hand, hit, this.hits.size());
            fixture.connection.send(packet);
            // JUnit does not transform the Connection mixin; observe the emitted original USE.
            NetworkUtils.observeUseItemOn(fixture.transport, packet);
            return InteractionResult.FAIL;
        }
    }

    private static final class FastPathFixture extends Fixture {
        int missingRequests;
        Runnable onRequest = () -> {};
        final boolean oldSorted = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue();
        final boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        final boolean oldReserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        final boolean oldPrecision = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
        final boolean oldQuick = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        final Field schematicField = SchematicWorldHandler.class.getDeclaredField("world");
        final Object oldSchematic;
        final AutoCloseable scanFixture;
        final Method scanTick;
        final Map<BlockPos, Integer> reads;
        final Set<BlockPos> actionNeighborhood = new HashSet<>();
        final Holder<Block> farmland = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.FARMLAND);
        final List<TagKey<Block>> oldFarmlandTags = farmland.tags().toList();
        final List<BlockPos> residuals;
        final PrinterBox scope;
        final CachedPrintHandler handler;
        final PrintTargetScheduler targets;
        final CountedDispatch dispatch;
        int unrelatedReadsAtIterationStart;

        FastPathFixture(int sourceCount, PrinterBox scope) throws Exception {
            this(sourceCount, scope, false);
        }

        @SuppressWarnings("unchecked")
        FastPathFixture(int sourceCount, PrinterBox scope, boolean roses) throws Exception {
            this.scope = scope;
            this.residuals = roses ? RESIDUALS.stream().map(BlockPos::above).toList() : RESIDUALS;
            Class<?> type = Class.forName("me.aleksilassila.litematica.printer.handler.scan.ScanIntegrationFixture");
            var constructor = type.getDeclaredConstructor(int.class);
            constructor.setAccessible(true);
            Object scan = constructor.newInstance(roses ? 0 : sourceCount);
            scanFixture = (AutoCloseable) scan;
            scanTick = type.getDeclaredMethod("tick", long.class);
            scanTick.setAccessible(true);
            ClientLevel world = (ClientLevel) field(scan, type, "level");
            reads = (Map<BlockPos, Integer>) field(world, world.getClass(), "reads");
            WorldSchematic schematic = (WorldSchematic) field(scan, type, "schematic");
            if (roses) {
                List<TagKey<Block>> soilTags = new ArrayList<>(this.oldFarmlandTags);
                if (!soilTags.contains(BlockTags.SUPPORTS_VEGETATION)) soilTags.add(BlockTags.SUPPORTS_VEGETATION);
                this.bindFarmlandTags(soilTags);
                var chunks = (Map<Long, ChunkSchematic>) field(scan, type, "chunks");
                var section = chunks.get(0L).getSections()[4];
                var blocks = (Map<BlockPos, BlockState>) field(world, world.getClass(), "world");
                BlockState lower = Blocks.ROSE_BUSH.defaultBlockState()
                        .setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
                BlockState upper = lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
                for (int z = scope.minZ; z <= scope.maxZ; z++) {
                    for (int x = scope.minX; x <= scope.maxX; x++) {
                        BlockPos pos = new BlockPos(x, 1, z);
                        section.setBlockState(x, 1, z, lower);
                        section.setBlockState(x, 2, z, upper);
                        blocks.put(pos.below(), Blocks.FARMLAND.defaultBlockState());
                        if (!this.residuals.contains(pos)) {
                            blocks.put(pos, lower);
                            blocks.put(pos.above(), upper);
                        }
                    }
                }
                assertTrue(lower.canSurvive(world, this.residuals.getFirst()),
                        "Headless vegetation tags must permit the actual rose on its farmland support");
            }
            var engineMethod = type.getDeclaredMethod("engine");
            engineMethod.setAccessible(true);
            ScanEngine engine = (ScanEngine) engineMethod.invoke(scan);
            client.level = world;
            set(world, Level.class, "dimension", Level.OVERWORLD);
            set(client.player, Entity.class, "level", world);
            set(client.player, Entity.class, "position", new Vec3(0.5, 0, 0.5));
            set(client.player, Entity.class, "blockPosition", BlockPos.ZERO);
            client.player.getInventory().setItem(0, new ItemStack(roses ? Items.ROSE_BUSH : Items.COBBLESTONE, 64));
            InventoryUtils.setSelectedSlot(client.player.getInventory(), 0);
            dispatch = allocate(CountedDispatch.class);
            dispatch.fixture = this;
            dispatch.hits = new ArrayList<>();
            client.gameMode = dispatch;
            this.installCachedClient(Reference.class.getDeclaredField("MINECRAFT"));
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(true);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(false);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            schematicField.setAccessible(true);
            oldSchematic = schematicField.get(SchematicWorldHandler.INSTANCE);
            schematicField.set(SchematicWorldHandler.INSTANCE, schematic);
            FeatureLifecycle lifecycle = new FeatureLifecycle();
            var actions = new ActionBroker(() -> RuntimeEpoch.INITIAL, () -> lifecycle,
                    new ActionManager(source -> new PlacementPolicy(() -> -1, false, false)));
            InventoryProvider unavailable = new InventoryProvider() {
                @Override public String id() { return "residual-fast-path"; }
                @Override public MaterialReservation request(MaterialRequest request) {
                    missingRequests++;
                    onRequest.run();
                    return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
                }
            };
            set(runtime, PrinterRuntime.class, "timing", RuntimeTiming.disabled());
            set(runtime, PrinterRuntime.class, "scanEngine", engine);
            set(runtime, PrinterRuntime.class, "actionBroker", actions);
            set(runtime, PrinterRuntime.class, "cooldownUtils", new CooldownUtils());
            set(runtime, PrinterRuntime.class, "missingMaterials", new MissingMaterialTracker());
            set(runtime, PrinterRuntime.class, "inventoryAvailability", new InventoryAvailabilityTracker());
            set(runtime, PrinterRuntime.class, "litematica", new LitematicaAdapter());
            set(runtime, PrinterRuntime.class, "materialRequests", new MaterialRequestCoordinator(List.of(unavailable)));
            handler = new CachedPrintHandler(runtime);
            targets = (PrintTargetScheduler) get(handler, PrintHandler.class, "targets");
            targets.setSortedMode(true);
            for (BlockPos pos : this.residuals) {
                targets.deferUntil(pos, 0L);
                actionNeighborhood.add(pos);
                for (Direction direction : Direction.values()) actionNeighborhood.add(pos.relative(direction));
            }
        }

        void dispatchFirstResidual() throws Exception {
            scanTick.invoke(scanFixture, 10L);
            tick(10L);
            handler.runIteration(scope);

            assertEquals(1, dispatch.hits.size(), "The actual runner must dispatch one real USE through its unchanged action limit");
            assertEquals(this.residuals.getFirst(), dispatch.hits.getFirst().getBlockPos());
            assertEquals(1, transport.packets.stream().filter(ServerboundUseItemOnPacket.class::isInstance).count());
            assertTrue(runtime.hudStats().isPrintPlacementPending(this.residuals.getFirst()),
                    "Actual sent ownership must keep its original confirmation path");
        }

        void installWaterPlayer() throws Exception {
            var previous = client.player;
            var player = allocate(WaterSupportRegressionTest.WaterPlayer.class);
            player.inventory = previous.getInventory();
            set(player, Player.class, "inventory", player.inventory);
            set(player, Player.class, "inventoryMenu", previous.inventoryMenu);
            set(player, Player.class, "abilities", previous.getAbilities());
            set(player, LocalPlayer.class, "connection", connection);
            set(player, Entity.class, "level", client.level);
            set(player, Entity.class, "position", previous.position());
            set(player, Entity.class, "blockPosition", BlockPos.ZERO);
            set(player, Entity.class, "eyeHeight", 1.5F);
            player.containerMenu = player.inventoryMenu;
            client.player = player;
            set(client.level, ClientLevel.class, "environmentAttributes", EnvironmentAttributeSystem.builder()
                    .addConstantLayer(EnvironmentAttributes.WATER_EVAPORATES, value -> false).build());
        }

        int unrelatedReads() {
            return reads.entrySet().stream().filter(entry -> !actionNeighborhood.contains(entry.getKey()))
                    .mapToInt(Map.Entry::getValue).sum();
        }

        private void bindFarmlandTags(Collection<TagKey<Block>> tags) throws Exception {
            var method = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
            method.setAccessible(true);
            method.invoke(this.farmland, tags);
        }

        @Override public void close() throws Exception {
            this.bindFarmlandTags(this.oldFarmlandTags);
            schematicField.set(SchematicWorldHandler.INSTANCE, oldSchematic);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(oldSorted);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(oldReserve);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(oldPrecision);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuick);
            scanFixture.close();
            super.close();
        }
    }

    private static Object field(Object target, Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
//#endif
