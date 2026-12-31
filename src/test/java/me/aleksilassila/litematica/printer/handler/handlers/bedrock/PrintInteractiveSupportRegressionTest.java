//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.handlers.print.FallingPlacementTracker;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.integration.inventory.InventoryProvider;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerAdapter;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real Guide -> Executor -> ActionManager -> outbound click, with an interactive support. */
class PrintInteractiveSupportRegressionTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 0);
    private static final BlockPos BUTTON = TARGET.south();

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(strings = {"normal", "onlyNatural", "changedHand", "spare"})
    void survivalPersistentLeafRejectsCreativeNaturalOverride(String scenario) throws Exception {
        try (var f = new ClickFixture(Blocks.STONE.defaultBlockState())) {
            f.move(-2);
            f.level.blocks.put(TARGET.below(), Blocks.STONE.defaultBlockState());
            f.schematic.states.put(TARGET, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
            var natural = new ItemStack(Items.OAK_LEAVES);
            natural.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(LeavesBlock.PERSISTENT, false));
            var normal = new ItemStack(Items.OAK_LEAVES);
            normal.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Garden"));
            var request = MaterialRequest.single(1, Items.OAK_LEAVES, 1, MaterialRequest.Source.PRINT);
            assertFalse(request.acceptsStack(natural));
            assertTrue(request.acceptsStack(normal));
            assertTrue(MaterialRequest.pick(2, natural).acceptsStack(natural));
            var inventory = f.client.player.getInventory();
            inventory.setItem(0, scenario.equals("onlyNatural") || scenario.equals("spare") ? natural : normal);
            if (scenario.equals("changedHand")) f.beforeSend = () -> inventory.setItem(0, natural);
            if (scenario.equals("spare")) inventory.setItem(1, normal);
            f.attempt();
            if (scenario.equals("normal") || scenario.equals("spare")) {
                assertEquals(1, f.dispatch.hits.size());
                assertNull(f.client.player.getMainHandItem().get(DataComponents.BLOCK_STATE));
            } else {
                assertTrue(f.dispatch.hits.isEmpty());
                if (scenario.equals("onlyNatural")) assertEquals(1, f.materialRequests);
            }
        }
    }

    @Test void movingFartherAwayCannotReplaceSafeGroundWithTheButtonBehindTheGhost() throws Exception {
        try (var f = new ClickFixture(Blocks.STONE_BUTTON.defaultBlockState())) {
            f.level.blocks.put(TARGET.below(), Blocks.STONE.defaultBlockState());
            f.move(0.5D);
            f.execute();
            assertEquals(TARGET.below(), f.dispatch.hits.get(0).getBlockPos());
            assertEquals(Direction.UP, f.dispatch.hits.get(0).getDirection());
            assertFalse(f.dispatch.shiftFlagAtUse.get(0));

            f.resetCapture();
            f.move(-20.0D);
            f.execute();
            assertEquals(TARGET.below(), f.dispatch.hits.get(0).getBlockPos(),
                    "A view-preferred button must not outrank an available noninteractive support");
            assertEquals(Direction.UP, f.dispatch.hits.get(0).getDirection());
            assertFalse(f.dispatch.shiftFlagAtUse.get(0));
        }
    }

    @Test void floorLeverWaitsForItsSupportToEnterReach() throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            f.client.player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(4.5D);
            var support = TARGET.below();
            f.level.blocks.put(support, Blocks.STONE.defaultBlockState());
            f.schematic.states.put(TARGET, Blocks.LEVER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE,
                            net.minecraft.world.level.block.state.properties.AttachFace.FLOOR));
            f.client.player.getInventory().setItem(0, new ItemStack(Items.LEVER, 4));

            set(f.client.player, Entity.class, "position", new Vec3(0.5, 67, -3.5));
            assertTrue(ConfigUtils.canInteracted(TARGET));
            assertFalse(f.client.player.isWithinBlockInteractionRange(support, 1.0D));
            f.attempt();
            assertTrue(f.dispatch.hits.isEmpty(), "An unreachable support must not receive a placement packet");

            set(f.client.player, Entity.class, "position", new Vec3(0.5, 67, -2.0));
            assertTrue(f.client.player.isWithinBlockInteractionRange(support, 1.0D));
            f.attempt();
            assertEquals(1, f.dispatch.hits.size());
            var hit = f.dispatch.hits.getFirst();
            assertEquals(support, hit.getBlockPos());
            assertEquals(Direction.UP, hit.getDirection());
            assertEquals(TARGET, f.serverPlacementPosition(hit));
        }
    }

    @Test void reachableSupportCanReplaceAnOutOfRangePreferredSide() throws Exception {
        try (var f = new ClickFixture(Blocks.STONE_BUTTON.defaultBlockState())) {
            f.client.player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(4.5D);
            f.level.blocks.put(TARGET.below(), Blocks.STONE.defaultBlockState());
            set(f.client.player, Entity.class, "position", new Vec3(0.5, 67, 4.5));
            assertTrue(ConfigUtils.canInteracted(TARGET));
            assertFalse(f.client.player.isWithinBlockInteractionRange(TARGET.below(), 1.0D));
            assertTrue(f.client.player.isWithinBlockInteractionRange(BUTTON, 1.0D));

            f.attempt();
            assertEquals(1, f.dispatch.hits.size());
            var hit = f.dispatch.hits.getFirst();
            assertEquals(BUTTON, hit.getBlockPos());
            assertEquals(TARGET, f.serverPlacementPosition(hit));
            assertTrue(f.dispatch.shiftFlagAtUse.getFirst());
        }
    }

    @Test void repeaterContinuesOnlyAfterTheExpectedIntermediateDelayIsConfirmed() throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var first = Blocks.REPEATER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST);
            var second = first.setValue(BlockStateProperties.DELAY, 2);
            var goal = first.setValue(BlockStateProperties.DELAY, 4);
            var stats = f.runtime.hudStats();
            f.schematic.states.put(TARGET, goal);
            f.level.blocks.put(TARGET, first);
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.bindSchematic();
            f.move(2.5D);

            f.attempt();
            assertEquals(1, f.dispatch.hits.size());
            assertTrue(stats.isPrintPlacementPending(TARGET));
            f.level.blocks.put(TARGET, second);
            assertNull(stats.confirmedDeviceTarget(TARGET), "Local prediction cannot authorize another click");

            stats.confirmBlockUpdate(TARGET, first.setValue(BlockStateProperties.POWERED, true));
            assertTrue(stats.isPrintPlacementPending(TARGET), "Power at the old delay is not the click's result");
            stats.confirmBlockUpdate(TARGET, second);
            assertFalse(stats.isPrintPlacementPending(TARGET));
            assertSame(goal, stats.confirmedDeviceTarget(TARGET), "An authoritative next delay releases the next step");
            assertTrue(stats.matchesConfirmedDeviceState(TARGET, second.setValue(BlockStateProperties.LOCKED, true)));
            assertFalse(stats.matchesConfirmedDeviceState(TARGET, first));

            f.attempt();
            assertEquals(2, f.dispatch.hits.size());
            stats.confirmBlockUpdate(TARGET, second);
            assertTrue(stats.isPrintPlacementPending(TARGET), "A duplicate receipt cannot release the new click");
            var third = first.setValue(BlockStateProperties.DELAY, 3);
            f.level.blocks.put(TARGET, third);
            stats.confirmBlockUpdate(TARGET, third);
            assertTrue(stats.matchesConfirmedDeviceState(TARGET, third));

            f.attempt();
            assertEquals(3, f.dispatch.hits.size());
            f.level.blocks.put(TARGET, goal);
            stats.confirmBlockUpdate(TARGET, goal);
            stats.confirmBlockUpdate(TARGET, goal);
            assertNull(stats.confirmedDeviceTarget(TARGET));
            assertFalse(stats.isPrintPlacementPending(TARGET));
            assertEquals(1, stats.snapshot(HudStatsManager.Mode.PRINT).finished());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 4})
    void anIntermediateRepeaterClickYieldsOnlyNewMaterialRequestsForItsDispatchTick(int delay) throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var first = Blocks.REPEATER.defaultBlockState();
            var missing = TARGET.east();
            var stocked = TARGET.west();
            f.schematic.states.put(TARGET, first.setValue(BlockStateProperties.DELAY, delay));
            f.schematic.states.put(missing, Blocks.DIRT.defaultBlockState());
            f.schematic.states.put(stocked, Blocks.STONE.defaultBlockState());
            f.level.blocks.put(TARGET, first);
            f.level.blocks.put(missing.below(), Blocks.STONE.defaultBlockState());
            f.level.blocks.put(stocked.below(), Blocks.STONE.defaultBlockState());
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.bindSchematic();
            f.move(2.5D);
            f.tick(10L);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(true);

            assertEquals(PrintPlacementResult.TaskEvent.SUCCESS, f.attempt(TARGET).taskEvent());
            var missingResult = f.attempt(missing);
            assertEquals(delay == 2 ? PrintPlacementResult.TaskEvent.MATERIAL_UNAVAILABLE
                    : PrintPlacementResult.TaskEvent.WITHDRAWAL_DEFERRED, missingResult.taskEvent());
            assertFalse(missingResult.skipIteration());
            assertEquals(delay == 2 ? 1 : 0, f.materialRequests);

            f.client.player.getInventory().setItem(0, new ItemStack(Items.STONE, 4));
            assertEquals(PrintPlacementResult.TaskEvent.SUCCESS, f.attempt(stocked).taskEvent());
            assertEquals(2, f.dispatch.hits.size());

            f.tick(11L);
            f.executor.beginIteration();
            assertEquals(PrintPlacementResult.TaskEvent.MATERIAL_UNAVAILABLE, f.attempt(missing).taskEvent(),
                    "The next iteration can retrieve materials even if the device receipt has not arrived");
            assertEquals(delay == 2 ? 2 : 1, f.materialRequests);
        }
    }

    @Test void aQueuedRepeaterClickIsCancelledIfThePlayerAlreadyChangedItsDelay() throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var first = Blocks.REPEATER.defaultBlockState();
            var goal = first.setValue(BlockStateProperties.DELAY, 3);
            f.schematic.states.put(TARGET, goal);
            f.level.blocks.put(TARGET, first);
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.bindSchematic();
            f.move(2.5D);
            f.beforeSend = () -> f.level.blocks.put(TARGET, goal);

            f.attempt();

            assertTrue(f.dispatch.hits.isEmpty());
            assertFalse(f.runtime.hudStats().isPrintPlacementPending(TARGET));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void queuedWireDotAdjustmentChecksShapeBeforeSending(boolean alreadyDot) throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
            var cross = dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
            f.schematic.states.put(TARGET, dot);
            f.level.blocks.put(TARGET, cross);
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.bindSchematic();
            f.move(2.5D);
            f.beforeSend = () -> f.level.blocks.put(TARGET,
                    alreadyDot ? dot : cross.setValue(BlockStateProperties.POWER, 9));

            f.attempt();

            assertEquals(alreadyDot ? 0 : 1, f.dispatch.hits.size());
            assertEquals(!alreadyDot, f.runtime.hudStats().isPrintPlacementPending(TARGET));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"feather", "onlyBlocks", "renamedFeather", "sneaking", "changedHand",
            "connected", "neighborChanged"})
    void wireDotNeedsAnIsolatedWireAndASafeHand(String scenario) throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
            var cross = dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
            f.schematic.states.put(TARGET, dot);
            f.level.blocks.put(TARGET, cross);
            f.bindSchematic();
            f.move(2.5D);

            var inventory = f.client.player.getInventory();
            if (scenario.equals("connected") || scenario.equals("neighborChanged")) {
                inventory.setItem(0, ItemStack.EMPTY);
                Runnable connect = () -> {
                    for (Direction side : Direction.Plane.HORIZONTAL) f.level.blocks.put(TARGET.relative(side), cross);
                };
                if (scenario.equals("connected")) connect.run();
                else f.beforeSend = connect;
            } else {
                for (int slot = 0; slot < 36; slot++) inventory.setItem(slot, new ItemStack(Items.STONE, 64));
                inventory.setItem(net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND, new ItemStack(Items.STONE));
                if (!scenario.equals("onlyBlocks")) {
                    var held = new ItemStack(Items.FEATHER);
                    if (scenario.equals("renamedFeather")) held.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                            net.minecraft.network.chat.Component.literal("custom"));
                    inventory.setItem(0, held);
                }
                if (scenario.equals("sneaking")) f.pressShift();
                if (scenario.equals("changedHand")) f.beforeSend = () -> inventory.setItem(0, new ItemStack(Items.STONE));
            }

            var context = new SchematicBlockContext(f.client, f.level, f.schematic, TARGET);
            var action = new Guides().buildAction(context);
            if (action.isPresent()) f.executor.execute(context, action.get(), null);
            assertEquals(!scenario.equals("connected"), action.isPresent());
            assertEquals(scenario.equals("feather") ? 1 : 0, f.dispatch.hits.size());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"isolated", "powered", "naturallyConnected", "becameCross"})
    void isolatedWireCanAlsoBeRestoredToACross(String scenario) throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
            var cross = dot.setValue(BlockStateProperties.NORTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.EAST_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.SOUTH_REDSTONE, RedstoneSide.SIDE)
                    .setValue(BlockStateProperties.WEST_REDSTONE, RedstoneSide.SIDE);
            f.schematic.states.put(TARGET, cross);
            f.level.blocks.put(TARGET, scenario.equals("powered") ? dot.setValue(BlockStateProperties.POWER, 7) : dot);
            if (scenario.equals("naturallyConnected")) {
                for (Direction side : Direction.Plane.HORIZONTAL) f.level.blocks.put(TARGET.relative(side), cross);
            }
            if (scenario.equals("becameCross")) f.beforeSend = () -> f.level.blocks.put(TARGET, cross);
            f.client.player.getInventory().setItem(0, ItemStack.EMPTY);
            f.bindSchematic();
            f.move(2.5D);

            var context = new SchematicBlockContext(f.client, f.level, f.schematic, TARGET);
            var action = new Guides().buildAction(context);
            if (action.isPresent()) f.executor.execute(context, action.get(), null);
            assertEquals(!scenario.equals("naturallyConnected"), action.isPresent());
            assertEquals(scenario.equals("isolated") || scenario.equals("powered") ? 1 : 0, f.dispatch.hits.size());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void airPlacementIgnoresAnUnclickedHopperButHonorsForcedSneak(boolean forced) throws Exception {
        try (var f = new ClickFixture(Blocks.AIR.defaultBlockState())) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(forced);
            f.level.blocks.put(TARGET.above(), Blocks.HOPPER.defaultBlockState());
            f.move(-2);
            f.execute();
            assertEquals(TARGET, f.dispatch.hits.getFirst().getBlockPos());
            assertEquals(forced ? 3 : 1, f.transport.packets.size());
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.get(forced ? 1 : 0));
            if (forced) {
                assertTrue(assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.getFirst()).input().shift());
                assertFalse(assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.getLast()).input().shift());
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void placingStonePreservesHeldShiftWithoutReleasingAndRepressingIt(boolean inAir) throws Exception {
        try (var f = new ClickFixture(Blocks.STONE.defaultBlockState())) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(inAir);
            f.move(-2);
            f.pressShift();
            f.execute();
            assertEquals(inAir ? TARGET : BUTTON, f.dispatch.hits.getFirst().getBlockPos());
            assertEquals(1, f.transport.packets.size());
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.getFirst());
            assertTrue(f.dispatch.shiftFlagAtUse.getFirst());
            assertTrue(f.client.player.isShiftKeyDown());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void specialSupportAndExplicitNonSneakingUseKeepTheOriginalShiftSequence(boolean explicit) throws Exception {
        try (var f = new ClickFixture(Blocks.PISTON.defaultBlockState())) {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(explicit);
            f.move(-2);
            f.pressShift();
            var held = f.client.player.input.keyPresses;
            if (explicit) {
                var context = new SchematicBlockContext(f.client, f.level, f.schematic, TARGET);
                f.executor.execute(context, new Action().setShift(false), null);
            } else {
                f.execute();
                assertEquals(BUTTON, f.dispatch.hits.getFirst().getBlockPos());
            }
            assertEquals(3, f.transport.packets.size());
            assertEquals(new Input(true, false, false, true, false, false, false),
                    assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.getFirst()).input());
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.get(1));
            assertEquals(held, assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.getLast()).input());
            assertEquals(held, f.dispatch.inputAtUse);
            assertFalse(f.dispatch.shiftFlagAtUse.getFirst());
            assertTrue(((SneakPlayer) f.client.player).shiftFlag);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void anUnavoidableButtonSupportIsSneakedBeforeTheUseAndRestoredAfterwards(boolean wooden) throws Exception {
        try (var f = new ClickFixture((wooden ? Blocks.OAK_BUTTON : Blocks.STONE_BUTTON).defaultBlockState())) {
            f.move(-20.0D);
            f.execute();
            assertEquals(BUTTON, f.dispatch.hits.get(0).getBlockPos());
            assertEquals(Direction.NORTH, f.dispatch.hits.get(0).getDirection());
            assertEquals(TARGET, f.serverPlacementPosition(f.dispatch.hits.get(0)),
                    "The selected support face still resolves to the requested ghost coordinate");
            assertTrue(f.dispatch.shiftFlagAtUse.get(0));
            assertFalse(f.dispatch.inputAtUse.shift(), "Simulated sneaking must not press the player's descent key");
            assertEquals(3, f.transport.packets.size());
            assertTrue(assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.get(0)).input().shift());
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.get(1));
            assertFalse(assertInstanceOf(ServerboundPlayerInputPacket.class, f.transport.packets.get(2)).input().shift());
            assertFalse(((SneakPlayer) f.client.player).shiftFlag);
            assertFalse(f.client.player.isShiftKeyDown());
        }
    }

    private static class SneakPlayer extends TestPlayer {
        // LocalPlayer reads the physical input. Entity.setShiftKeyDown only writes the shared flag.
        boolean shiftFlag;
        @Override public boolean isShiftKeyDown() { return input.keyPresses.shift(); }
        @Override public void setShiftKeyDown(boolean shift) { this.shiftFlag = shift; }
    }

    private static class ClickGameMode extends TestGameMode {
        ClickFixture fixture;
        List<Boolean> shiftFlagAtUse;
        Input inputAtUse;
        @Override public InteractionResult litematica_printer$useItemOn(boolean prediction, InteractionHand hand, BlockHitResult hit) {
            assertTrue(prediction);
            assertEquals(InteractionHand.MAIN_HAND, hand);
            this.hits.add(hit);
            this.shiftFlagAtUse.add(((SneakPlayer) this.fixture.client.player).shiftFlag);
            this.inputAtUse = this.fixture.client.player.input.keyPresses;
            this.fixture.connection.send(new ServerboundUseItemOnPacket(hand, hit, this.hits.size()));
            return InteractionResult.PASS;
        }
    }

    private static class ClickFixture extends Fixture {
        final boolean oldAir = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        final boolean oldSort = Configs.Print.PRINT_SORT_SIDES.getBooleanValue();
        final boolean oldSneak = Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue();
        final boolean oldReserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue();
        final boolean oldProtocol = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
        final boolean oldQuickShulker = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        final int oldWorkRange = Configs.Core.WORK_RANGE.getIntegerValue();
        final Object oldShape = Configs.Core.ITERATOR_SHAPE.getOptionListValue();
        final ActionManager manager = new ActionManager();
        final ClickGameMode dispatch;
        final WaterSupportRegressionTest.Schematic schematic;
        final PrintPlacementExecutor executor;
        final java.lang.reflect.Field schematicField = SchematicWorldHandler.class.getDeclaredField("world");
        final Object oldSchematic;
        Runnable beforeSend = () -> {};
        BooleanSupplier validity;
        int materialRequests;

        @SuppressWarnings("unchecked")
        ClickFixture(BlockState button) throws Exception {
            schematicField.setAccessible(true);
            oldSchematic = schematicField.get(SchematicWorldHandler.INSTANCE);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            Configs.Print.PRINT_SORT_SIDES.setBooleanValue(true);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(false);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(false);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            Configs.Core.WORK_RANGE.setIntegerValue(64);
            Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.setBooleanValue(true);
            Configs.Core.ITERATOR_SHAPE.setOptionListValue(RadiusShapeType.SPHERE);
            this.installCachedClient(Reference.class.getDeclaredField("MINECRAFT"));
            var player = allocate(SneakPlayer.class);
            player.inventory = client.player.getInventory();
            set(player, Player.class, "inventory", player.inventory);
            set(player, Player.class, "inventoryMenu", client.player.inventoryMenu);
            set(player, Player.class, "abilities", client.player.getAbilities());
            player.containerMenu = player.inventoryMenu;
            set(player, Entity.class, "level", level);
            set(player, Entity.class, "eyeHeight", 1.5F);
            set(player, LivingEntity.class, "attributes", new AttributeMap(Player.createAttributes().build()));
            player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(64.0D);
            set(player, LocalPlayer.class, "connection", connection);
            player.input = new ClientInput();
            client.player = player;
            player.inventory.setItem(0, new ItemStack(Items.STONE, 16));
            InventoryUtils.setSelectedSlot(player.inventory, 0);
            level.blocks.clear();
            level.blocks.put(BUTTON, button);
            level.blocks.put(BUTTON.south(), Blocks.STONE.defaultBlockState());
            schematic = allocate(WaterSupportRegressionTest.Schematic.class);
            schematic.states = new HashMap<>();
            schematic.states.put(TARGET, Blocks.STONE.defaultBlockState());
            dispatch = allocate(ClickGameMode.class);
            dispatch.fixture = this;
            dispatch.hits = new ArrayList<>();
            dispatch.shiftFlagAtUse = new ArrayList<>();
            client.gameMode = dispatch;
            ActionPort port = (ActionPort) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ActionPort.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "queueClick" -> manager.queueClick((BlockPos) args[0], (Direction) args[1], (Vec3) args[2],
                                (boolean) args[3], (int) args[4], (Item[]) args[5], ActionManager.ActionSource.PRINT);
                        case "setExpectedStackPredicate" -> manager.setExpectedStackPredicate((Predicate<ItemStack>) args[0]);
                        case "usePassiveItemForAdjustment" -> manager.usePassiveItemForAdjustment();
                        case "setLook" -> { manager.setLook((PlayerLook) args[0]); yield null; }
                        case "setNeedWaitModifyLookFromAction" -> { manager.setNeedWaitModifyLookFromAction((boolean) args[0]); yield null; }
                        case "setQueueValidity" -> { validity = (BooleanSupplier) args[0]; yield true; }
                        case "sendQueue" -> {
                            beforeSend.run();
                            if (validity != null) {
                                boolean valid = validity.getAsBoolean();
                                validity = null;
                                if (!valid) {
                                    manager.cancelQueue();
                                    yield ActionPort.SendResult.NO_QUEUED_ACTION;
                                }
                            }
                            yield ActionPort.SendResult.valueOf(manager.sendQueue((LocalPlayer) args[0]).name());
                        }
                        case "setQueueCompletionListener" -> true;
                        default -> method.getReturnType() == boolean.class ? false : null;
                    });
            set(runtime, PrinterRuntime.class, "quickShulkerAdapter", new QuickShulkerAdapter(port));
            var requests = new MaterialRequestCoordinator(List.of(new InventoryProvider() {
                @Override public String id() { return "interactive-support-boundary"; }
                @Override public MaterialReservation request(MaterialRequest request) {
                    materialRequests++;
                    return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
                }
            }));
            executor = new PrintPlacementExecutor(port, new CooldownUtils(), runtime.inventorySwitchGuard(),
                    runtime.hudStats(), new MissingMaterialTracker(), new LitematicaAdapter(), new FallingPlacementTracker(), requests,
                    new FluidContainment());
        }

        void move(double z) throws Exception { set(client.player, Entity.class, "position", new Vec3(0.5, 64, z)); }
        void pressShift() {
            client.player.input.keyPresses = new Input(true, false, false, true, false, true, false);
            client.player.setShiftKeyDown(true);
        }
        void bindSchematic() throws Exception { schematicField.set(SchematicWorldHandler.INSTANCE, schematic); }
        void execute() {
            assertTrue(ConfigUtils.canInteracted(TARGET), "The ghost is legal with the player's modified reach and reach checking enabled");
            assertTrue(PlayerUtils.isWithinBlockInteractionRange(client.player, BUTTON, 1.0D),
                    "The far button is also in modified reach; this case cannot fail due to vanilla's short range");
            attempt();
            assertEquals(1, dispatch.hits.size(), "The stocked ordinary print must reach the actual click boundary");
        }
        void attempt() {
            attempt(TARGET);
        }
        PrintPlacementResult attempt(BlockPos pos) {
            var context = new SchematicBlockContext(client, level, schematic, pos);
            var action = new Guides().buildAction(context).orElseThrow();
            return executor.execute(context, action, null);
        }
        void resetCapture() {
            dispatch.hits.clear();
            dispatch.shiftFlagAtUse.clear();
            dispatch.inputAtUse = null;
            transport.packets.clear();
        }
        @Override public void close() throws Exception {
            schematicField.set(SchematicWorldHandler.INSTANCE, oldSchematic);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(oldAir);
            Configs.Print.PRINT_SORT_SIDES.setBooleanValue(oldSort);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(oldSneak);
            Configs.Print.PRINT_RESERVE_ITEMS.setBooleanValue(oldReserve);
            Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(oldProtocol);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuickShulker);
            Configs.Core.WORK_RANGE.setIntegerValue(oldWorkRange);
            Configs.Core.ITERATOR_SHAPE.setOptionListValue((RadiusShapeType) oldShape);
            super.close();
        }
    }
}
//#endif
