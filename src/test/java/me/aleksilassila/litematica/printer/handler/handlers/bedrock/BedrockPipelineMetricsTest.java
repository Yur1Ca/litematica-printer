//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.integration.quickshulker.InventoryRecoveryFence;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.utils.CooldownUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.get;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.set;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockTarget.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class BedrockPipelineMetricsTest {
    private static final BlockPos FIRST = new BlockPos(0, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void phasesAreExclusiveEvenDuringDeferredPowerAndRecovery() {
        assertEquals(BEDROCK_RESERVED_SLOTS, BedrockPipelineMetrics.stage(UNINITIALIZED, false, false, -1, false));
        assertEquals(BEDROCK_BUILD_SLOTS, BedrockPipelineMetrics.stage(NEEDS_WAITING, false, true, 2, true));
        assertEquals(BEDROCK_EXTENSION_SLOTS, BedrockPipelineMetrics.stage(NEEDS_WAITING, false, true, 2, false));
        assertEquals(BEDROCK_READY_SLOTS, BedrockPipelineMetrics.stage(EXTENDED, false, true, 2, false));
        assertEquals(BEDROCK_CONFIRM_SLOTS, BedrockPipelineMetrics.stage(EXTENDED, true, true, 2, false));
        assertEquals(BEDROCK_RECOVERY_SLOTS, BedrockPipelineMetrics.stage(RECOVERING, false, true, -1, false));
    }

    @Test void activeReservationsAndLateCleanupMatchTheHudWithoutEmittingPackets() throws Exception {
        try (var f = new Fixture()) {
            f.beginFence();
            f.advance(0);
            var cleanup = (BedrockCleanupCoordinator) get(f.engine, BedrockEngine.class, "cleanup");
            var old = FIRST.west(4);
            cleanup.enqueueCycle(old, Set.of(old.above()), false);
            for (int z : new int[]{0, 4}) {
                for (int x : new int[]{0, 4, 8}) {
                    var pos = FIRST.offset(x, 0, z);
                    f.plan(pos, Direction.UP);
                    assertTrue(f.engine.submit(pos));
                }
            }
            f.engine.finishTick(true);
            f.level.blocks.put(old.above(), Blocks.MOVING_PISTON.defaultBlockState());
            cleanup.onServerBlockUpdate(old.above());
            cleanup.onServerBlockUpdate(old.above());
            int sent = f.transport.packets.size();
            var hud = f.engine.getHudSnapshot();
            assertEquals(7, hud.verticalActiveTargets());
            assertEquals(6, hud.verticalActiveCap());
            f.engine.recordProfileTick();
            assertEquals(1, f.count(BEDROCK_SAMPLES));
            assertEquals(1, f.count(BEDROCK_OVER_CAP_TICKS));
            assertEquals(1, f.count(BEDROCK_CLEANUP_REQUEUED));
            assertEquals(6, f.count(BEDROCK_RESERVED_SLOTS));
            assertEquals(1, f.count(BEDROCK_CLEANUP_SLOTS));
            assertEquals(1, f.count(BEDROCK_INVENTORY_FENCE_TICKS));
            assertEquals(0, f.count(BEDROCK_PROFILE_ERRORS));
            assertEquals(hud, f.engine.getHudSnapshot());
            assertEquals(sent, f.transport.packets.size());
            f.engine.reset();
            f.timing.reset();
            f.engine.recordProfileTick();
            assertTrue(f.timing.snapshot().counters().isEmpty());
        }
    }

    @Test void observationCannotSettleFencesOrAcknowledgeTools() throws Exception {
        try (var f = new Fixture()) {
            f.beginFence();
            f.advance(0);
            InventoryRecoveryFence.received(f.transport);
            f.engine.recordProfileTick();
            assertTrue(f.enginePlacer.profileHands().fence(), "Only normal inventory polling may consume the receipt");
            assertFalse(f.enginePlacer.isInventorySettling());
            assertFalse(f.enginePlacer.prepareCriticalToolTick());
            int sent = f.transport.packets.size();
            f.advance(1);
            f.engine.recordProfileTick();
            assertEquals(1, f.count(BEDROCK_TOOL_MARKERS));
            assertEquals(1, f.count(BEDROCK_TOOL_PENDING_TICKS));
            assertEquals(0, f.count(BEDROCK_TOOL_ACKS));
            assertEquals(0, f.count(BEDROCK_TOOL_ACK_CARRY_TICKS));
            f.advance(2);
            f.engine.recordProfileTick();
            assertEquals(1, f.count(BEDROCK_TOOL_ACK_CARRY_TICKS));
            assertEquals(1, f.count(BEDROCK_TOOL_MARKERS));
            assertEquals(sent, f.transport.packets.size());
            f.enginePlacer.acknowledgeToolTick(f.transport, Integer.MAX_VALUE);
            assertEquals(1, f.count(BEDROCK_TOOL_ACKS));
            assertFalse(f.enginePlacer.profileHands().tool());
        }
    }

    @Test void consecutiveFreeSlotsAndRestocksAreSeparateAcrossLogWindows() {
        var timing = new RuntimeTiming(true, () -> 0L);
        var profile = new BedrockPipelineMetrics(timing, new BedrockScanMetrics(timing));
        for (int i = 0; i < 9; i++) profile.observeWait(true, false);
        timing.reset();
        profile.observeWait(true, false);
        for (int i = 0; i < 12; i++) profile.observeWait(true, true);
        for (int i = 0; i < 4; i++) profile.observeWait(true, false);
        assertEquals(10, count(timing, BEDROCK_OPEN_IDLE_MAX_TICKS));
        assertEquals(12, count(timing, BEDROCK_SUPPLY_MAX_TICKS));
        profile.reset();
        timing.reset();
        profile.observeWait(true, false);
        assertEquals(1, count(timing, BEDROCK_OPEN_IDLE_MAX_TICKS));
    }

    @Test void learnedCycleCountersFollowRealStartsAndIgnoreInterruptedCycles() {
        var timing = new RuntimeTiming(true, () -> 0L);
        var scheduler = new BedrockThroughputScheduler<Integer>(timing);
        scheduler.beginTick(1, 6, 1, true);
        scheduler.started(1);
        scheduler.started(1);
        assertTrue(scheduler.startedThisTick());
        assertTrue(scheduler.waitingForInterval());
        scheduler.beginTick(2, 6, 1, true);
        assertFalse(scheduler.startedThisTick());
        scheduler.started(2);
        scheduler.observeCycles(id -> id == 1 ? BedrockThroughputScheduler.CycleState.COMPLETE
                : BedrockThroughputScheduler.CycleState.RUNNING);
        scheduler.beginTick(5, 6, 1, true);
        scheduler.observeCycles(id -> BedrockThroughputScheduler.CycleState.COMPLETE);
        assertEquals(2, count(timing, BEDROCK_STARTS));
        assertEquals(1, count(timing, BEDROCK_MEASURED_CYCLES));
        assertEquals(1, count(timing, BEDROCK_CYCLE_TICKS));
    }

    private static long count(RuntimeTiming timing, RuntimeTiming.Reason reason) {
        return timing.snapshot().counters().stream().filter(c -> c.owner().equals("bedrock") && c.reason() == reason)
                .mapToLong(RuntimeTiming.Counter::count).sum();
    }

    private static class Fixture extends BedrockAdmissionPipelineTest.Fixture {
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

        long count(RuntimeTiming.Reason reason) { return BedrockPipelineMetricsTest.count(timing, reason); }
    }
}
//#endif
