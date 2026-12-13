package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import me.aleksilassila.litematica.printer.testsupport.UnsafeTestAccess;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.mixin.printer.mc.MixinConnection;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.action.PlacementPolicy;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.PredictiveAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.core.runtime.FeatureLifecycle;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.DoorGuide;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import java.util.HashMap;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs the real dispatch queue against a headless world and the outbound game-mode boundary. */
class PrintDispatchRegressionTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 0);

    @BeforeAll
    static void bootstrap() {
        BedrockPlacementRegressionTest.bootstrap();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void horizontalPistonWaitsForItsOwnRotationMarker(boolean occupiedOffhand) throws Exception {
        try (var f = new DispatchFixture()) {
            f.installSequencedLookWorld();
            f.client.player.getInventory().setItem(40, occupiedOffhand ? new ItemStack(Items.SHIELD) : ItemStack.EMPTY);
            f.queueLook(occupiedOffhand ? Items.STICKY_PISTON : Items.PISTON, 14);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            assertEquals(2, f.transport.packets.size());
            var rotation = assertInstanceOf(ServerboundMovePlayerPacket.Rot.class, f.transport.packets.get(0));
            assertEquals(180.0F, rotation.getYRot(0));
            assertEquals(14.0F, rotation.getXRot(0));
            var marker = assertInstanceOf(ServerboundUseItemPacket.class, f.transport.packets.get(1));
            //#if MC >= 260300
            //$$ var hand = marker.hand();
            //$$ int sequence = marker.sequence();
            //#else
            var hand = marker.getHand();
            int sequence = marker.getSequence();
            //#endif
            assertEquals(occupiedOffhand ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND, hand);
            assertEquals(119, sequence);
            var tools = f.runtime.toolSwitchService();
            tools.acknowledgeMiningAction(new Object(), sequence);
            tools.acknowledgeMiningAction(f.transport, sequence - 1);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            assertEquals(2, f.transport.packets.size(), "Waiting must neither repeat the marker nor place early");
            tools.acknowledgeMiningAction(f.transport, sequence);
            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertEquals(3, f.transport.packets.size());
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.get(2));
            assertEquals(ActionManager.SendResult.NO_QUEUED_ACTION, f.manager.sendQueue(f.client.player));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ordinary", "vertical", "precision"})
    void otherPlacementPathsDispatchWithoutAnAirUseMarker(String route) throws Exception {
        try (var f = new DispatchFixture()) {
            f.installSequencedLookWorld();
            f.queueLook(route.equals("ordinary") ? Items.STONE : Items.PISTON, route.equals("vertical") ? -90 : 14);
            if (route.equals("precision")) f.manager.useProtocolHitModifier(Vec3.atCenterOf(TARGET).add(4, 0, 0));
            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertTrue(f.transport.packets.stream().noneMatch(ServerboundUseItemPacket.class::isInstance));
            assertInstanceOf(ServerboundUseItemOnPacket.class, f.transport.packets.getLast());
        }
    }

    @Test
    void cancelledPistonAndReplacedConnectionCannotReleaseANewerClick() throws Exception {
        try (var f = new DispatchFixture()) {
            f.installSequencedLookWorld();
            var tools = f.runtime.toolSwitchService();
            f.queueLook(Items.PISTON, 14);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            f.manager.cancelQueue();
            f.queueLook(Items.PISTON, 14);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            tools.acknowledgeMiningAction(f.transport, 119);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            assertEquals(4, f.transport.packets.size());

            var replacement = f.allocate(BedrockPlacementRegressionTest.CaptureTransport.class);
            replacement.packets = new ArrayList<>();
            f.connection.transport = replacement;
            assertEquals(ActionManager.SendResult.STALE_POSITION, f.manager.sendQueue(f.client.player));
            assertTrue(replacement.packets.isEmpty());
            f.queueLook(Items.PISTON, 14);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            tools.acknowledgeMiningAction(f.transport, 121);
            assertEquals(ActionManager.SendResult.WAITING_FOR_LOOK, f.manager.sendQueue(f.client.player));
            tools.acknowledgeMiningAction(replacement, 121);
            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertEquals(3, replacement.packets.size());
            assertInstanceOf(ServerboundUseItemOnPacket.class, replacement.packets.getLast());
        }
    }

    @Test
    void localFailureAfterUsePacketIsSentDoesNotRejectTheDispatchedAttempt() throws Exception {
        try (var f = new DispatchFixture()) {
            List<ActionManager.SendResult> completions = new ArrayList<>();
            f.queue(1);
            assertTrue(f.manager.setQueueCompletionListener(completions::add));

            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player),
                    "A local prediction failure cannot unsend the matching use packet");
            assertEquals(List.of(ActionManager.SendResult.SENT), completions);
            assertEquals(1, f.transport.packets.size(), "Dispatch observation must not send a replacement packet");

            // A later, genuinely cancelled use must not inherit the first attempt's send evidence.
            f.dispatch.emitOnCall = call -> false;
            f.queue(1);
            assertTrue(f.manager.setQueueCompletionListener(completions::add));
            assertEquals(ActionManager.SendResult.INTERACTION_REJECTED, f.manager.sendQueue(f.client.player));
            assertEquals(List.of(ActionManager.SendResult.SENT, ActionManager.SendResult.INTERACTION_REJECTED), completions);
            assertEquals(1, f.transport.packets.size());
        }
    }

    @Test
    void normalPassKeepsItsAcceptedDispatchResult() throws Exception {
        try (var f = new DispatchFixture()) {
            f.dispatch.result = InteractionResult.PASS;
            f.dispatch.emitOnCall = call -> false;
            f.queue(1);

            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertTrue(f.transport.packets.isEmpty());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Emission.class, names = {"OTHER_CONNECTION", "OTHER_HAND", "OTHER_TARGET"})
    void unrelatedUsePacketCannotTurnACancelledAttemptIntoSent(Emission emission) throws Exception {
        try (var f = new DispatchFixture()) {
            f.dispatch.emission = emission;
            f.queue(1);

            assertEquals(ActionManager.SendResult.INTERACTION_REJECTED, f.manager.sendQueue(f.client.player));
            assertEquals(1, f.transport.packets.size());
        }
    }

    @Test
    void repeatedUseStopsWhenPredictionConsumesTheLastHeldBoneMeal() throws Exception {
        try (var f = new DispatchFixture()) {
            var inventory = f.client.player.getInventory();
            inventory.setItem(0, new ItemStack(Items.BONE_MEAL));
            inventory.setItem(9, new ItemStack(Items.BONE_MEAL, 16));
            f.dispatch.result = InteractionResult.SUCCESS;
            f.dispatch.emitOnCall = call -> {
                if (call == 1) f.client.player.getMainHandItem().shrink(1);
                return true;
            };
            assertTrue(f.manager.queueClick(TARGET, Direction.UP, Vec3.ZERO, false, 3,
                    new Item[]{Items.BONE_MEAL}, ActionManager.ActionSource.PRINT));

            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertEquals(1, f.transport.packets.size());
            assertEquals(1, f.dispatch.calls);
            assertEquals(16, inventory.getItem(9).getCount());
        }
    }

    @Test
    void cancelledRepeatDoesNotConsumeTheNextRepeatsReserveAllowance() throws Exception {
        try (var f = new DispatchFixture()) {
            // Two available items permit two dispatched uses, even with a cancelled use between them.
            f.client.player.getInventory().setItem(0, new ItemStack(Items.STONE, 2));
            f.dispatch.emitOnCall = call -> call != 2;
            f.queue(3);

            assertEquals(ActionManager.SendResult.SENT, f.manager.sendQueue(f.client.player));
            assertEquals(2, f.transport.packets.size(),
                    "Send evidence must be fresh for each repeat, so the cancelled second use leaves room for the third");
            assertEquals(3, f.dispatch.calls);
        }
    }

    @Test
    void connectionHookObservesTheOriginalPacketWithoutReplacingOrSendingIt() throws Exception {
        var connection = new MixinConnection();
        BlockHitResult hit = new BlockHitResult(new Vec3(0.5, 65.0, 0.5), Direction.UP, TARGET, false);
        Packet<?> packet = usePacket(InteractionHand.MAIN_HAND, hit, 1);
        var hook = MixinConnection.class.getDeclaredMethod("printer$trackRecoveryInput", Packet.class);
        hook.setAccessible(true);

        try (var scope = NetworkUtils.trackUseItemOn(connection, InteractionHand.MAIN_HAND, hit)) {
            assertFalse(scope.wasSent());
            assertSame(packet, hook.invoke(connection, packet));
            assertTrue(scope.wasSent(), "The actual Connection.sendPacket hook must record dispatch");
        }
    }

    //#if MC == 260100 || MC == 260300
    @Test
    void conflictingDoorHingeRequiresAnActiveV3Decoder() throws Exception {
        try (var f = new DispatchFixture()) {
            BedrockPlacementRegressionTest.set(f.client, net.minecraft.client.Minecraft.class, "gameDirectory", new java.io.File("."));
            var schematic = f.allocate(WaterSupportRegressionTest.Schematic.class);
            schematic.states = new HashMap<>();
            prepareDoor(f, schematic, TARGET, Direction.NORTH, DoorHingeSide.LEFT);
            f.level.blocks.put(TARGET.east(), Blocks.STONE.defaultBlockState());
            var door = new DoorGuide(new SchematicBlockContext(f.client, f.level, schematic, TARGET));
            var protocol = fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL;
            var previous = protocol.getOptionListValue();
            boolean enabled = Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue();
            boolean servux = DataManager.hasServuxServer();
            try {
                protocol.setOptionListValue(EasyPlaceProtocol.V3);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(true);
                DataManager.setHasServuxServer(false);
                assertFalse(door.buildAction(BlockMatchResult.MISSING).hasAction());
                DataManager.setHasServuxServer(true);
                assertTrue(door.buildAction(BlockMatchResult.MISSING).hasAction());
                protocol.setOptionListValue(EasyPlaceProtocol.AUTO);
                assertTrue(door.buildAction(BlockMatchResult.MISSING).hasAction());
                protocol.setOptionListValue(EasyPlaceProtocol.V2);
                assertFalse(door.buildAction(BlockMatchResult.MISSING).hasAction());
                protocol.setOptionListValue(EasyPlaceProtocol.V3);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(false);
                assertFalse(door.buildAction(BlockMatchResult.MISSING).hasAction());
            } finally {
                DataManager.setHasServuxServer(servux);
                protocol.setOptionListValue(previous);
                Configs.Print.EASY_PLACE_PROTOCOL.setBooleanValue(enabled);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Direction.class, names = {"NORTH", "EAST", "SOUTH", "WEST"})
    void doorHingeSurvivesActualClickDispatchForBothSides(Direction facing) throws Exception {
        for (DoorHingeSide hinge : DoorHingeSide.values()) {
            try (var f = new DispatchFixture()) {
                var schematic = f.allocate(WaterSupportRegressionTest.Schematic.class);
                schematic.states = new HashMap<>();
                BlockPos pos = TARGET;
                f.level.blocks.clear();
                prepareDoor(f, schematic, pos, facing, hinge);
                var broker = doorBroker(f);
                var placed = dispatchDoor(f, schematic, broker, pos, facing, hinge);
                assertEquals(hinge, placed.getValue(BlockStateProperties.DOOR_HINGE));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Direction.class, names = {"NORTH", "EAST", "SOUTH", "WEST"})
    void doubleDoorsKeepComplementaryHingesInEitherBuildOrder(Direction facing) throws Exception {
        for (boolean rightFirst : new boolean[]{false, true}) {
            try (var f = new DispatchFixture()) {
                var schematic = f.allocate(WaterSupportRegressionTest.Schematic.class);
                schematic.states = new HashMap<>();
                BlockPos left = TARGET;
                BlockPos right = left.relative(facing.getClockWise());
                f.level.blocks.clear();
                prepareDoor(f, schematic, left, facing, DoorHingeSide.LEFT);
                prepareDoor(f, schematic, right, facing, DoorHingeSide.RIGHT);
                var broker = doorBroker(f);

                BlockPos first = rightFirst ? right : left;
                BlockPos second = rightFirst ? left : right;
                DoorHingeSide firstHinge = rightFirst ? DoorHingeSide.RIGHT : DoorHingeSide.LEFT;
                DoorHingeSide secondHinge = rightFirst ? DoorHingeSide.LEFT : DoorHingeSide.RIGHT;
                var firstState = dispatchDoor(f, schematic, broker, first, facing, firstHinge);
                // Emulate the server-confirmed lower and upper halves before planning the partner.
                f.level.blocks.put(first, firstState);
                f.level.blocks.put(first.above(), firstState.setValue(
                        BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
                var secondState = dispatchDoor(f, schematic, broker, second, facing, secondHinge);
                assertEquals(firstHinge, firstState.getValue(BlockStateProperties.DOOR_HINGE));
                assertEquals(secondHinge, secondState.getValue(BlockStateProperties.DOOR_HINGE));
            }
        }
    }

    private static ActionBroker doorBroker(DispatchFixture f) {
        f.client.player.getInventory().setItem(0, new ItemStack(Items.OAK_DOOR, 16));
        var life = new FeatureLifecycle();
        life.observe("print", true);
        return new ActionBroker(() -> RuntimeEpoch.INITIAL, () -> life, f.manager);
    }

    private static void prepareDoor(DispatchFixture f, WaterSupportRegressionTest.Schematic schematic,
                                    BlockPos pos, Direction facing, DoorHingeSide hinge) {
        f.level.blocks.put(pos.below(), Blocks.STONE.defaultBlockState());
        var lower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, facing)
                .setValue(BlockStateProperties.DOOR_HINGE, hinge)
                .setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
        schematic.states.put(pos, lower);
        schematic.states.put(pos.above(), lower.setValue(
                BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
    }

    private static BlockState dispatchDoor(DispatchFixture f, WaterSupportRegressionTest.Schematic schematic,
                                           ActionBroker broker, BlockPos pos, Direction facing,
                                           DoorHingeSide hinge) throws Exception {
        var context = new SchematicBlockContext(f.client, f.level, schematic, pos);
        var action = new DoorGuide(context).buildAction(BlockMatchResult.MISSING).action();
        assertNotNull(action, "The guide must not skip a realizable hinge");
        assertEquals(Direction.DOWN, action.getValidSide(f.level, pos));
        assertEquals(facing.toYRot(), action.getPlayerLook().getYaw(), 0.001f);
        assertTrue(action.queueAction(broker, pos, Direction.DOWN, false,
                f.client.player, new Item[]{Items.OAK_DOOR}));
        f.client.player.setYRot(action.getPlayerLook().getYaw());
        broker.setLook(action.getPlayerLook());
        broker.setWaitForHorizontalLook(false);
        f.transport.packets.clear();
        assertEquals(ActionPort.SendResult.SENT, broker.sendQueue(f.client.player));

        // Inspect the actual emitted use packet, not a separately calculated test hit.
        var packet = f.transport.packets.stream()
                .filter(ServerboundUseItemOnPacket.class::isInstance)
                .map(ServerboundUseItemOnPacket.class::cast).findFirst().orElseThrow();
        //#if MC >= 260300
        //$$ BlockHitResult hit = packet.hitResult();
        //#else
        BlockHitResult hit = packet.getHitResult();
        //#endif
        assertEquals(pos.below(), hit.getBlockPos());
        assertEquals(Direction.UP, hit.getDirection());
        Direction hingeSide = hinge == DoorHingeSide.RIGHT
                ? facing.getClockWise() : facing.getCounterClockWise();
        assertEquals(pos.getX() + 0.5 + hingeSide.getStepX() * 0.125, hit.getLocation().x, 1e-8);
        assertEquals(pos.getY(), hit.getLocation().y, 1e-8);
        assertEquals(pos.getZ() + 0.5 + hingeSide.getStepZ() * 0.125, hit.getLocation().z, 1e-8);

        // Model the server's view rotation and use Minecraft's own placement calculation.
        f.client.player.setYRot(action.getPlayerLook().getYaw());
        var placement = new BlockPlaceContext(f.client.player, InteractionHand.MAIN_HAND,
                new ItemStack(Items.OAK_DOOR), hit);
        assertEquals(pos, placement.getClickedPos());
        BlockState placed = Blocks.OAK_DOOR.getStateForPlacement(placement);
        assertNotNull(placed);
        assertEquals(facing, placed.getValue(DoorBlock.FACING));
        assertEquals(hinge, placed.getValue(BlockStateProperties.DOOR_HINGE));
        return placed;
    }

    //#endif

    private static Packet<?> usePacket(InteractionHand hand, BlockHitResult hit, int sequence) {
        return new ServerboundUseItemOnPacket(hand, hit, sequence);
    }

    private enum Emission {
        MATCHING,
        OTHER_CONNECTION,
        OTHER_HAND,
        OTHER_TARGET
    }

    private static class SequencedLevel extends BedrockPlacementRegressionTest.TestLevel {
        int nextSequence;
        @Override public Packet<ServerGamePacketListener> litematica_printer3$predict(PredictiveAction action) {
            return action.predict(nextSequence++);
        }
    }

    private static class DispatchGameMode extends BedrockPlacementRegressionTest.TestGameMode {
        DispatchFixture fixture;
        InteractionResult result;
        IntPredicate emitOnCall;
        Emission emission;
        int calls;

        @Override
        public InteractionResult litematica_printer$useItemOn(boolean prediction, InteractionHand hand, BlockHitResult hit) {
            assertTrue(prediction, "Ordinary print dispatch must keep the existing local prediction path");
            assertEquals(InteractionHand.MAIN_HAND, hand);
            calls++;
            if (emitOnCall.test(calls)) {
                InteractionHand packetHand = emission == Emission.OTHER_HAND ? InteractionHand.OFF_HAND : hand;
                BlockHitResult packetHit = emission == Emission.OTHER_TARGET
                        ? new BlockHitResult(hit.getLocation(), hit.getDirection(), TARGET.east(), false) : hit;
                Packet<?> packet = usePacket(packetHand, packetHit, calls);
                fixture.connection.send(packet);
                // The fixture transport does not run transformed mixins. Observe at the same
                // boundary as the real Connection.sendPacket hook, after emitting a real use packet.
                NetworkUtils.observeUseItemOn(emission == Emission.OTHER_CONNECTION
                        ? new Object() : fixture.connection.getConnection(), packet);
            }
            return result;
        }
    }

    private static class DispatchFixture extends BedrockPlacementRegressionTest.Fixture {
        final boolean oldQuickShulker = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        final ActionManager manager = new ActionManager(source -> new PlacementPolicy(() -> 0, false, false));
        final DispatchGameMode dispatch;

        DispatchFixture() throws Exception {
            // Reference is a separate static Minecraft cache used by the real ActionManager.
            var referenceClient = Reference.class.getDeclaredField("MINECRAFT");
            referenceClient.setAccessible(true);
            cachedClients.put(referenceClient, referenceClient.get(null));
            UnsafeTestAccess.setStaticReference(referenceClient, client);
            Configs.Placement.QUICK_SHULKER.setBooleanValue(false);
            client.player.getInventory().setItem(0, new ItemStack(Items.STONE, 16));
            InventoryUtils.setSelectedSlot(client.player.getInventory(), 0);
            dispatch = allocate(DispatchGameMode.class);
            dispatch.fixture = this;
            dispatch.result = InteractionResult.FAIL;
            dispatch.emitOnCall = call -> true;
            dispatch.emission = Emission.MATCHING;
            client.gameMode = dispatch;
        }

        void queue(int repeats) {
            assertTrue(manager.queueClick(TARGET, Direction.UP, Vec3.ZERO, false, repeats,
                    new Item[]{Items.STONE}, ActionManager.ActionSource.PRINT));
        }

        void installSequencedLookWorld() throws Exception {
            var world = allocate(SequencedLevel.class);
            world.blocks = level.blocks;
            world.nextSequence = 119;
            client.level = world;
            BedrockPlacementRegressionTest.set(client.player, Entity.class, "level", world);
            BedrockPlacementRegressionTest.set(client.player, LivingEntity.class, "attributes",
                    new AttributeMap(Player.createAttributes().build()));
        }

        void queueLook(Item material, float pitch) {
            client.player.getInventory().setItem(0, new ItemStack(material, 8));
            client.player.setYRot(180);
            client.player.setXRot(pitch);
            assertTrue(manager.queueClick(TARGET, Direction.UP, Vec3.ZERO, false, 1,
                    new Item[]{material}, ActionManager.ActionSource.PRINT));
            manager.setLook(new PlayerLook(180, pitch));
            manager.setWaitForHorizontalLook(false);
            manager.setNeedWaitModifyLookFromAction(true);
        }

        @Override
        public void close() throws Exception {
            Configs.Placement.QUICK_SHULKER.setBooleanValue(oldQuickShulker);
            super.close();
        }
    }
}
