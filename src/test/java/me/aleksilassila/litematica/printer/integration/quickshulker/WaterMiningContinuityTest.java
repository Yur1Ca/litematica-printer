//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.integration.quickshulker;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import fi.dy.masa.malilib.util.restrictions.UsageRestriction;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.FeatureModuleSet;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.handler.handlers.print.*;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.PlayerInventoryProvider;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.interaction.MiningInteractionController;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.function.Predicate;

import static me.aleksilassila.litematica.printer.integration.quickshulker.MiningInteractionRegressionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class WaterMiningContinuityTest {
    private static final BlockPos SECOND = TARGET.east();
    private static final BlockPos ORDINARY = TARGET.north();

    @BeforeAll static void bootstrap() { InventoryRegressionTest.bootstrap(); }

    @Test void twoSlowIceTargetsFinishWithoutAbortingEachOther() throws Exception {
        try (var f = new PrintFixture()) {
            f.waterTask(true);
            for (int tick = 0; tick < 12; tick++) {
                f.level.tick++;
                f.controller.tick();
                f.handler.canIterationBlockPos(TARGET);
                f.handler.canIterationBlockPos(SECOND);
            }
            assertEquals(List.of(TARGET, SECOND), f.connection.packets.stream()
                    .filter(p -> p.getAction() == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK)
                    .map(ServerboundPlayerActionPacket::getPos).toList());
            assertTrue(f.connection.packets.stream().noneMatch(
                    p -> p.getAction() == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK));
        }
    }

    @Test void ordinaryPlacementWaitsOnlyWhileReachableWaterMiningOwnsTheHand() throws Exception {
        try (var f = new PrintFixture()) {
            f.waterTask(true);
            f.handler.canIterationBlockPos(TARGET);
            assertTrue(f.port.destroying);
            assertFalse(f.handler.canIterationBlockPos(ORDINARY),
                    "A normal placement must not switch the hand during a slow ice break");
            assertEquals(List.of(ORDINARY), f.targets.retainedTargets());
            f.handler.reachable = false;
            assertTrue(f.handler.canIterationBlockPos(ORDINARY),
                    "An unreachable old mining target cannot stall reachable print work");
            f.handler.reachable = true;
            f.handler.selected = false;
            assertTrue(f.handler.canIterationBlockPos(ORDINARY),
                    "Removing a mining target from the selection must release other work");
            f.handler.selected = true;
            f.port.destroying = false;
            assertTrue(f.handler.canIterationBlockPos(ORDINARY));
        }
    }

    @Test void theActiveIceTargetComesFirstAndOnlyOnceInTheIteration() throws Exception {
        try (var f = new PrintFixture()) {
            f.waterTask(true);
            f.handler.canIterationBlockPos(SECOND);
            f.workflows.tick(f.level, (WorldSchematic) f.schematicField.get(SchematicWorldHandler.INSTANCE));
            assertEquals(List.of(TARGET, SECOND), f.workflows.readyTargetPositions());
            var positions = new ArrayList<BlockPos>();
            f.handler.positions().forEach(positions::add);
            assertEquals(List.of(SECOND, TARGET, ORDINARY), positions,
                    "A small scan budget must reach the active break before deferred targets");
        }
    }

    @Test void addingAnActiveIceBreakToTheBlacklistReleasesOtherPrintWork() throws Exception {
        var limiter = Configs.Break.BREAK_LIMITER.getOptionListValue();
        var listType = Configs.Break.BREAK_LIMIT.getOptionListValue();
        var blacklist = List.copyOf(Configs.Break.BREAK_BLACKLIST.getStrings());
        try (var f = new PrintFixture()) {
            Configs.Break.BREAK_LIMITER.setOptionListValue(ExcavateListMode.CUSTOM);
            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.NONE);
            f.waterTask(true);
            f.handler.canIterationBlockPos(TARGET);
            assertTrue(f.port.destroying);

            Configs.Break.BREAK_BLACKLIST.setStrings(List.of("minecraft:ice"));
            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.BLACKLIST);
            assertTrue(f.handler.canIterationBlockPos(ORDINARY), "Blocked ice mining must release unrelated placement");
            f.idleInput(false);
            assertFalse(f.port.destroying);
            assertEquals(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                    f.connection.packets.getLast().getAction());
        } finally {
            Configs.Break.BREAK_LIMITER.setOptionListValue(limiter);
            Configs.Break.BREAK_LIMIT.setOptionListValue(listType);
            Configs.Break.BREAK_BLACKLIST.setStrings(blacklist);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"reach", "selection", "schematic", "restricted", "hand"})
    void invalidatedWaterMiningIsReleasedByIdleInput(String change) throws Exception {
        try (var f = new PrintFixture()) {
            f.waterTask(true);
            f.handler.canIterationBlockPos(TARGET);
            assertTrue(f.handler.shouldKeepMiningOnIdleInput());
            switch (change) {
                case "reach" -> f.handler.reachable = false;
                case "selection" -> f.handler.selected = false;
                case "schematic" -> f.handler.schematic = false;
                case "restricted" -> f.player.restricted = true;
                case "hand" -> f.player.held = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
            }
            f.idleInput(false);
            assertFalse(f.port.destroying);
            assertEquals(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                    f.connection.packets.getLast().getAction());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"native", "native_hand_change", "hud", "pending"})
    void leavingScopePreservesTheHandlersLiveOwnershipUntilItEnds(String ownership) throws Exception {
        try (var f = new PrintFixture()) {
            if (ownership.equals("pending")) f.installPendingBridge();
            WaterPrintTask task = f.waterTask(true);
            var schematic = (WorldSchematic) f.schematicField.get(SchematicWorldHandler.INSTANCE);
            HudStatsManager hud = (HudStatsManager) get(f.handler, FeatureModuleBase.class, "hudStats");
            if (ownership.equals("hud")) {
                f.workflows.tick(f.level, schematic);
                hud.trackExpectedBlockState(HudStatsManager.Mode.PRINT, TARGET, Blocks.ICE.defaultBlockState());
                assertTrue(hud.isPrintPlacementPending(TARGET));
            } else if (ownership.startsWith("native")) {
                f.handler.canIterationBlockPos(TARGET);
                assertTrue(f.port.destroying, "The real controller must own an open native mining session");
                if (ownership.equals("native_hand_change")) {
                    f.player.held = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
                    assertFalse(f.port.matchesDestroyTarget(TARGET), "Hand matching is not proof that the native hold was aborted");
                }
            } else {
                for (int tick = 0; tick < 12 && !f.controller.isPendingDelayedDestroy(TARGET); tick++) {
                    f.level.tick = tick;
                    f.controller.tick();
                    f.handler.canIterationBlockPos(TARGET);
                }
                assertTrue(f.controller.isPendingDelayedDestroy(TARGET), "A real STOP must still await its world receipt");
                assertFalse(f.port.destroying);
                f.level.states.put(TARGET.below(), Blocks.AIR.defaultBlockState());
                f.workflows.wake(TARGET.below());
                f.workflows.tick(f.level, schematic);
                assertFalse(f.workflows.isBreakingTaskPos(TARGET), "Support loss really changed the task's stage");
            }
            assertFalse(task.hasInFlightOwnership(), "This case must exercise the Handler's external ownership predicate");
            int packetsBeforeScopeChange = f.connection.packets.size();
            f.handler.reachable = false;
            f.handler.selected = false;
            f.handler.scope = new PrinterBox(TARGET.east(32));

            f.handler.positions().iterator().hasNext();

            assertTrue(f.workflows.isActiveTaskPos(TARGET), "Scope cleanup must preserve live " + ownership + " ownership");
            assertEquals(packetsBeforeScopeChange, f.connection.packets.size(), "Scope cleanup cannot cancel an owner");
            if (ownership.startsWith("native")) {
                assertFalse(f.handler.shouldKeepMiningOnIdleInput(), "Range checks do not authorize continued native mining");
                f.idleInput(false);
                assertFalse(f.port.destroying);
                assertEquals(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, f.connection.packets.getLast().getAction());
            } else if (ownership.equals("hud")) {
                hud.confirmBlockUpdate(TARGET, Blocks.ICE.defaultBlockState());
                assertFalse(hud.isPrintPlacementPending(TARGET));
            } else {
                f.level.states.put(TARGET, Blocks.AIR.defaultBlockState());
                f.controller.confirmServerBlockUpdate(TARGET);
                assertFalse(f.controller.isPendingDelayedDestroy(TARGET));
            }
            f.handler.positions().iterator().hasNext();

            assertFalse(f.workflows.isActiveTaskPos(TARGET), "An ended owner must not retain an out-of-scope task forever");
        }
    }

    private static final class PendingGameMode extends GameMode {
        PendingGameMode() { super(); }
        @Override public boolean litematica_printer$isPendingDelayedDestroy(BlockPos pos) {
            return this.controller.isPendingDelayedDestroy(pos);
        }
    }

    static class Schematic extends WorldSchematic {
        Schematic() { super(null, null, null, null); }
        @Override public BlockState getBlockState(BlockPos pos) {
            return pos.equals(ORDINARY) ? Blocks.STONE.defaultBlockState() : Blocks.WATER.defaultBlockState();
        }
    }

    static class TestHandler extends PrintHandler {
        boolean reachable;
        boolean selected;
        boolean schematic;
        PrinterBox scope;
        TestHandler() { super(null); }
        @Override protected boolean canReachIterationPosition(BlockPos pos) { return reachable; }
        @Override protected boolean isInSelectionRange(BlockPos pos) { return selected; }
        @Override protected Predicate<BlockPos> createScanReachPredicate() { return this::canReachIterationPosition; }
        @Override protected Predicate<BlockPos> createSelectionRangePredicate() { return this::isInSelectionRange; }
        @Override protected boolean isSchematicBlock(BlockPos pos) { return schematic; }
        Iterable<BlockPos> positions() { return super.getIterationPositions(this.scope); }
        @Override protected List<PrinterBox> getScanSourceBoxes(PrinterBox box) { return List.of(box); }
        @Override protected Iterable<BlockPos> getCachedFilteredIterationPositions(
                PrinterBox box, ScanIntent intent, Predicate<BlockPos> filter) {
            return List.of(TARGET, SECOND, ORDINARY);
        }
    }

    static class PrintFixture extends Fixture {
        final Object previousConfigClient = get(null, ConfigUtils.class, "client");
        final Object previousBoxClient = get(null, PrinterBox.class, "client");
        final PrinterRuntime scopedRuntime = RuntimeAccess.get();
        final Object previousToolSwitchService = get(scopedRuntime, PrinterRuntime.class, "toolSwitchService");
        final Field schematicField = SchematicWorldHandler.class.getDeclaredField("world");
        final Object previousSchematic;
        final TestHandler handler = alloc(TestHandler.class);
        final me.aleksilassila.litematica.printer.handler.scan.ScanEngine scanEngine = new me.aleksilassila.litematica.printer.handler.scan.ScanEngine(
                () -> me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch.INITIAL,
                () -> level, new me.aleksilassila.litematica.printer.handler.scan.ScanCache());
        final PrintTargetScheduler targets = new PrintTargetScheduler(new SortedSchematicTargetQueue(scanEngine), () -> {});
        final boolean previousSorted = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue();

        PrintFixture() throws Exception {
            super(0.2f, true);
            set(scopedRuntime, PrinterRuntime.class, "toolSwitchService",
                    get(controller, MiningInteractionController.class, "toolSwitchService"));
            schematicField.setAccessible(true);
            previousSchematic = schematicField.get(SchematicWorldHandler.INSTANCE);
            schematicField.set(SchematicWorldHandler.INSTANCE, alloc(Schematic.class));
            set(null, ConfigUtils.class, "client", client);
            set(null, PrinterBox.class, "client", client);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(false);
            handler.reachable = true;
            handler.selected = true;
            handler.schematic = true;
            handler.scope = new PrinterBox(TARGET);
            set(handler, FeatureModuleBase.class, "mc", client);
            set(handler, FeatureModuleBase.class, "level", level);
            set(handler, FeatureModuleBase.class, "gameMode", client.gameMode);
            set(handler, FeatureModuleBase.class, "player", player);
            set(handler, FeatureModuleBase.class, "connection", connection);
            set(handler, FeatureModuleBase.class, "scanEngine", scanEngine);
            set(RuntimeAccess.get().modules(), FeatureModuleSet.class, "print", handler);
            var litematica = new LitematicaAdapter();
            var hudStats = new HudStatsManager(null, () -> level.tick);
            set(handler, FeatureModuleBase.class, "litematica", litematica);
            set(handler, FeatureModuleBase.class, "hudStats", hudStats);
            set(handler, PrintHandler.class, "placementExecutor", new PrintPlacementExecutor(
                    scopedRuntime.actionBroker(), scopedRuntime.cooldownUtils(), scopedRuntime.inventorySwitchGuard(),
                    hudStats, scopedRuntime.missingMaterials(), litematica, new FallingPlacementTracker(),
                    new MaterialRequestCoordinator(List.of(new PlayerInventoryProvider(client))),
                    new FluidContainment()));
            set(handler, PrintHandler.class, "targets", targets);
            set(handler, PrintHandler.class, "printTasks", workflows);
            set(handler, PrintHandler.class, "printSkipFilters", new String[0]);
            set(handler, PrintHandler.class, "guides", new me.aleksilassila.litematica.printer.guide.Guides());
            level.states = new HashMap<>();
            level.states.put(TARGET, Blocks.ICE.defaultBlockState());
            level.states.put(SECOND, Blocks.ICE.defaultBlockState());
            level.states.put(ORDINARY, Blocks.AIR.defaultBlockState());
        }

        void installPendingBridge() throws Exception {
            var gameMode = alloc(PendingGameMode.class);
            gameMode.port = port;
            gameMode.controller = controller;
            set(gameMode, MultiPlayerGameMode.class, "minecraft", client);
            set(gameMode, MultiPlayerGameMode.class, "connection", connection);
            set(gameMode, MultiPlayerGameMode.class, "localPlayerMode", net.minecraft.world.level.GameType.SURVIVAL);
            client.gameMode = gameMode;
            set(handler, FeatureModuleBase.class, "gameMode", gameMode);
        }

        @Override public void close() throws Exception {
            set(scopedRuntime, PrinterRuntime.class, "toolSwitchService", previousToolSwitchService);
            schematicField.set(SchematicWorldHandler.INSTANCE, previousSchematic);
            set(null, ConfigUtils.class, "client", previousConfigClient);
            set(null, PrinterBox.class, "client", previousBoxClient);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(previousSorted);
            super.close();
        }
    }
}
//#endif
