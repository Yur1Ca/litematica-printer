//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.handler.handlers.BedrockHandler;
import me.aleksilassila.litematica.printer.handler.scan.ScanCache;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.get;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.set;
import static org.junit.jupiter.api.Assertions.*;

class BedrockScanMetricsTest {
    private static final BlockPos FIRST = new BlockPos(0, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void anInventoryFenceAllowsReservationsButNoRealStarts() throws Exception {
        try (var f = new Fixture()) {
            f.beginFence();
            f.advance(0);
            f.plan(FIRST, Direction.UP);
            assertTrue(f.engine.submit(FIRST));
            assertFalse(f.engine.canAccept(FIRST));
            f.engine.finishTick(true);
            var hud = f.engine.getHudSnapshot();
            int packets = f.transport.packets.size();
            f.engine.recordProfileTick();
            assertEquals(6, f.count("SCAN_OPEN_SLOTS"));
            assertEquals(1, f.count("ADMITTED"));
            assertEquals(1, f.count("REJECT_RESERVED"));
            assertEquals(0, f.count("STARTS"));
            assertEquals(5, f.count("OPEN_SLOTS"));
            assertEquals(5, f.count("GAP_FENCE"));
            assertEquals(1, f.count("UNSTARTED_SLOTS"));
            assertEquals(packets, f.transport.packets.size());
            assertEquals(hud, f.engine.getHudSnapshot());
            f.checkPartition();
        }
    }

    @Test void completedSourcesReportMovementAndSettingsSeparately() throws Exception {
        try (var f = new Fixture()) {
            var planner = f.planner();
            assertFalse(planner.refreshEligibility(f.client.level, f.client.player));
            assertFalse(planner.refreshEligibility(f.client.level, f.client.player));
            set(f.client.player, Entity.class, "position", new Vec3(0.51D, 64.0D, 0.5D));
            assertTrue(planner.refreshEligibility(f.client.level, f.client.player));
            assertFalse(planner.refreshEligibility(f.client.level, f.client.player));
            assertEquals(1, f.count("RESET_EYE"));
            planner.reset();
            assertFalse(planner.refreshEligibility(f.client.level, f.client.player));
            Configs.Core.WORK_RANGE.setIntegerValue(3);
            assertTrue(planner.refreshEligibility(f.client.level, f.client.player));
            assertEquals(1, f.count("RESET_SETTINGS"));
            assertEquals(0, f.count("RESET_RETRY"));
        }
    }

    @Test void discoveryIsNotDeliveryAndDeliveryIsNotAStart() throws Exception {
        try (var f = new Fixture()) {
            f.beginFence();
            f.advance(0);
            var planner = f.planner();
            var batch = planner.iterable(new PrinterBox(FIRST), f.client.level, f.client.player, 6, 32, true);
            var it = batch.iterator();
            assertTrue(it.hasNext());
            assertTrue(it.hasNext());
            assertEquals(1, f.count("SCANNED"));
            assertEquals(1, f.count("BACKLOG_ADDED"));
            assertEquals(1, f.count("SELECTED"));
            assertEquals(0, f.count("DELIVERED"));
            assertEquals(FIRST, it.next());
            assertEquals(1, f.count("DELIVERED"));
            assertEquals(0, f.count("ADMITTED"));
            assertEquals(0, f.count("STARTS"));
            f.level.blocks.remove(FIRST);
            planner.retainSupplyCandidates(new PrinterBox(FIRST), f.client.level);
            assertFalse(planner.hasPendingCandidates());
            assertEquals(1, f.count("DROP_BLOCK"));
        }
    }

    @Test void aRealStartConsumesCadenceAndResetCannotCarryAGapIntoAnIdleTick() throws Exception {
        try (var f = new Fixture()) {
            f.cleanupWorld();
            f.level.blocks.remove(FIRST.above());
            f.advance(0);
            f.plan(FIRST, Direction.UP);
            assertTrue(f.engine.submit(FIRST));
            f.engine.finishTick(true);
            f.engine.recordProfileTick();
            assertEquals(1, f.count("STARTS"));
            assertEquals(1, f.count("ADMITTED"));
            assertEquals(0, f.count("UNSTARTED_SLOTS"));
            assertEquals(0, f.count("DUE_UNUSED"));
            assertEquals(5, f.count("OPEN_PACED_SLOTS"));
            f.checkPartition();
            f.engine.reset();
            f.timing.reset();
            f.engine.recordProfileTick();
            assertTrue(f.timing.snapshot().counters().isEmpty());
        }
    }

    @Test void aCompletedEmptySourceIsDifferentFromATickWithoutAPass() throws Exception {
        try (var f = new Fixture()) {
            f.cleanupWorld();
            f.level.blocks.remove(FIRST);
            f.advance(0);
            var planner = f.planner();
            assertFalse(planner.iterable(new PrinterBox(FIRST), f.client.level, f.client.player, 6, 32, true)
                    .iterator().hasNext());
            f.engine.recordProfileTick();
            assertEquals(1, f.count("PASSES"));
            assertEquals(1, f.count("SOURCE_COMPLETE"));
            assertEquals(0, f.count("SCANNED"));
            assertEquals(6, f.count("GAP_EMPTY"));
            f.advance(1);
            f.engine.recordProfileTick();
            assertEquals(6, f.count("GAP_NO_PASS"));
            assertEquals(12, f.count("OPEN_SLOTS"));
            f.checkPartition();
        }
    }

    @Test void aReplacedBatchCannotReportDeliveryAfterReset() throws Exception {
        try (var f = new Fixture()) {
            f.beginFence();
            f.advance(0);
            var planner = f.planner();
            var batch = planner.iterable(new PrinterBox(FIRST), f.client.level, f.client.player, 6, 32, true);
            var it = batch.iterator();
            assertTrue(it.hasNext());
            planner.reset();
            assertFalse(it.hasNext());
            assertThrows(java.util.NoSuchElementException.class, it::next);
            assertEquals(1, f.count("SELECTED"));
            assertEquals(0, f.count("DELIVERED"));
        }
    }

    @Test void aLateCleanupCanRemoveUnusedStartCapacityEvenWithAnOutstandingReservation() throws Exception {
        try (var f = new Fixture()) {
            Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK.setIntegerValue(2);
            f.beginFence();
            f.advance(0);
            f.plan(FIRST, Direction.UP);
            assertTrue(f.engine.submit(FIRST));
            var cleanup = (BedrockCleanupCoordinator) get(f.engine, BedrockEngine.class, "cleanup");
            for (var owner : Set.of(FIRST.west(2), FIRST.west(3))) {
                f.level.blocks.put(owner.above(), Blocks.MOVING_PISTON.defaultBlockState());
                cleanup.enqueueCycle(owner, Set.of(owner.above()), false);
            }
            f.engine.recordProfileTick();
            assertEquals(2, f.count("SCAN_OPEN_SLOTS"));
            assertEquals(1, f.count("UNSTARTED_SLOTS"));
            assertEquals(0, f.count("OPEN_SLOTS"));
            assertEquals(0, f.count("DUE_UNUSED"), "A paced start also needs an unoccupied construction slot");
            f.checkPartition();
        }
    }

    private static final class Fixture extends BedrockAdmissionPipelineTest.Fixture {
        RuntimeTiming timing;
        Fixture() throws Exception { super(); }

        @Override BedrockEngine engine() throws Exception {
            timing = new RuntimeTiming(true, () -> 0L);
            set(runtime, PrinterRuntime.class, "timing", timing);
            var engine = new BedrockEngine(client, new CooldownUtils(), runtime::currentTick, new LitematicaAdapter(), timing);
            set(runtime, PrinterRuntime.class, "bedrockEngine", engine);
            runtime.register(engine);
            return engine;
        }

        BedrockCandidatePlanner planner() throws Exception {
            var cache = new ScanCache();
            var budget = get(cache, ScanCache.class, "budget");
            set(budget, budget.getClass(), "nanoClock", (java.util.function.LongSupplier) () -> 0L);
            var scan = new ScanEngine(runtime::epoch, () -> client.level, cache);
            set(runtime, PrinterRuntime.class, "scanEngine", scan);
            set(runtime, PrinterRuntime.class, "litematica", new LitematicaAdapter());
            scan.beginTick(client.level, null, runtime.currentTick());
            return (BedrockCandidatePlanner) get(new BedrockHandler(runtime), BedrockHandler.class, "candidatePlanner");
        }

        long count(String name) {
            return timing.snapshot().counters().stream().filter(c -> c.owner().equals("bedrock")
                    && c.reason().name().equals("BEDROCK_" + name)).mapToLong(RuntimeTiming.Counter::count).sum();
        }

        void checkPartition() {
            assertEquals(count("OPEN_SLOTS"), timing.snapshot().counters().stream()
                    .filter(c -> c.reason().name().startsWith("BEDROCK_GAP_")).mapToLong(RuntimeTiming.Counter::count).sum());
            assertEquals(0, count("PROFILE_ERRORS"));
        }
    }
}
//#endif
