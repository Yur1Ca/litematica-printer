//#if MC == 260100
package me.aleksilassila.litematica.printer.handler.scan;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import me.aleksilassila.litematica.printer.testsupport.UnsafeTestAccess;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementExecutor;
import me.aleksilassila.litematica.printer.utils.minecraft.FluidContainment;
import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTask;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskAction;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTaskBuildResult;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintTargetScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.PrintWorkflowScheduler;
import me.aleksilassila.litematica.printer.handler.handlers.print.SortedSchematicTargetQueue;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Real PRINT inspection, queues and confirmation state; no game/network process. */
class PrintScanRecoveryTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void miningWaterloggedBlocksCountsOnceWhenOnlyWaterRemains(boolean authoritative) throws Exception {
        try (var world = new ScanIntegrationFixture(1)) {
            var client = ScanIntegrationFixture.allocate(Minecraft.class);
            client.level = world.level;
            var stats = new HudStatsManager(client, world.level::getGameTime);
            var mode = HudStatsManager.Mode.MINE;
            var pos = BlockPos.ZERO;
            var wetSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
            world.tick(10);
            stats.trackExpectedMineClear(mode, pos);
            stats.confirmBlockUpdate(pos, wetSlab);
            assertEquals(0, stats.snapshot(mode).finished());

            var water = Blocks.WATER.defaultBlockState();
            world.level.world.put(pos, water);
            if (authoritative) stats.confirmBlockUpdate(pos, water);
            else stats.tick();
            assertEquals(1, stats.snapshot(mode).finished());
            world.tick(11);
            stats.tick();
            stats.confirmBlockUpdate(pos, Blocks.AIR.defaultBlockState());
            assertEquals(1, stats.snapshot(mode).finished());
        }
    }

    @ParameterizedTest @EnumSource(value = HudStatsManager.Mode.class, names = {"MINE", "FILL", "FLUID", "COVER"})
    void fallbackReadsEachUnchangedPendingPositionOncePerTick(HudStatsManager.Mode mode) throws Exception {
        try (var world = new ScanIntegrationFixture(1)) {
            var client = ScanIntegrationFixture.allocate(Minecraft.class);
            client.level = world.level;
            var stats = new HudStatsManager(client, world.level::getGameTime);
            var pos = BlockPos.ZERO;
            var original = Blocks.STONE.defaultBlockState();
            world.level.world.put(pos, original);
            world.tick(10);
            if (mode == HudStatsManager.Mode.MINE) stats.trackExpectedMineClear(mode, pos);
            else stats.trackExpectedBlockChange(mode, pos, original);

            stats.tick();
            stats.tick();
            assertEquals(1, world.level.readsAt(pos));
            assertEquals(0, stats.snapshot(mode).finished());

            world.level.world.put(pos, Blocks.AIR.defaultBlockState());
            world.tick(11);
            stats.tick();
            assertEquals(2, world.level.readsAt(pos));
            assertEquals(1, stats.snapshot(mode).finished());
            world.tick(12);
            stats.tick();
            assertEquals(2, world.level.readsAt(pos));
        }
    }

    @ParameterizedTest @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void previewSkipsACompletedOrUnconfirmedHeadAndKeepsTheNextPlacement(
            boolean awaitingConfirmation, boolean readyWorkflow) throws Exception {
        try (var f = new Fixture(true, 2)) {
            BlockPos first = BlockPos.ZERO, second = first.east();
            f.world.tick(10);
            f.queue.requeue(first);
            f.queue.requeue(second);
            if (readyWorkflow) f.addReadyWorkflow(first);
            assertEquals(first, f.handler.peekQueuedIterationTarget());

            var expected = f.world.schematic.getBlockState(first);
            if (awaitingConfirmation) {
                f.stats.trackExpectedBlockState(HudStatsManager.Mode.PRINT, first, expected);
            } else {
                f.world.level.world.put(first, expected);
                f.world.cache.invalidate(first);
            }
            assertEquals(second, f.handler.peekQueuedIterationTarget());
            assertEquals(second, f.handler.peekQueuedIterationTarget(), "A preview must not consume the next placement");
            f.world.level.world.put(second, f.world.schematic.getBlockState(second));
            f.world.cache.invalidate(second);
            assertNull(f.handler.peekQueuedIterationTarget());
        }
    }

    @Test
    void previewSkipsADuePistonInspectionWithoutRemovingTheActualRetry() throws Exception {
        try (var f = new Fixture(true, 2)) {
            BlockPos piston = BlockPos.ZERO, stone = piston.east();
            var required = Blocks.STICKY_PISTON.defaultBlockState().setValue(PistonBaseBlock.EXTENDED, true);
            f.world.chunks.get(0L).getSections()[4].setBlockState(0, 0, 0, required);
            f.world.level.world.put(piston, required.setValue(PistonBaseBlock.EXTENDED, false));
            f.world.tick(10);
            f.queue.requeue(piston);
            f.queue.requeue(stone);
            assertEquals(stone, f.handler.peekQueuedIterationTarget(), "A power-driven extension needs no placement");
            assertEquals(piston, f.targets.readyOrdinaryTargets(10).iterator().next());
            assertFalse(f.handler.canIterationBlockPos(piston));
            assertEquals(List.of(piston), f.targets.retainedTargets(), "The piston guide scheduled a recheck");

            f.world.tick(14);
            assertEquals(stone, f.handler.peekQueuedIterationTarget());
            assertEquals(piston, f.targets.readyOrdinaryTargets(14).iterator().next(),
                    "The execution queue must still deliver the due piston inspection");
            assertFalse(f.handler.canIterationBlockPos(piston));
            assertEquals(List.of(piston), f.targets.retainedTargets());
        }
    }

    @Test
    void previewKeepsTheNextEggPlacementWhenTheFirstEggIsAlreadyThere() throws Exception {
        try (var f = new Fixture(true)) {
            BlockPos pos = BlockPos.ZERO;
            var egg = Blocks.TURTLE_EGG.defaultBlockState();
            f.world.replaceTarget(egg.setValue(net.minecraft.world.level.block.TurtleEggBlock.EGGS, 2));
            f.world.level.world.put(pos, egg);
            f.queue.requeue(pos);
            assertEquals(pos, f.handler.peekQueuedIterationTarget());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void safeObserversRetryInInputOrderWithCaveAirAtTheEndOfTheChain(boolean sorted) throws Exception {
        boolean previous = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new Fixture(sorted, 0)) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            BlockPos first = new BlockPos(2, 0, 2), second = first.east(), end = second.east();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.EAST);
            var section = f.world.chunks.get(0L).getSections()[4];
            section.setBlockState(2, 0, 2, observer);
            section.setBlockState(3, 0, 2, observer);
            f.world.level.world.put(end, Blocks.CAVE_AIR.defaultBlockState());
            f.handler.liveSource = true;
            var scope = new PrinterBox(2, 0, 2, 3, 0, 2);
            f.world.tick(10);
            var candidates = ScanIntegrationFixture.drain(f.handler.positions(scope));
            assertEquals(2, candidates.size());
            assertTrue(candidates.containsAll(List.of(first, second)));
            assertFalse(f.handler.canIterationBlockPos(first));
            assertTrue(f.handler.canIterationBlockPos(second), "The input is already empty in the live cave");
            f.world.level.world.put(second, observer);
            f.world.cache.invalidate(second);
            f.world.tick(14);
            assertEquals(first, f.handler.positions(scope).iterator().next());
            assertTrue(f.handler.canIterationBlockPos(first), "The same air rule applies down the chain");
            f.world.level.world.put(end, Blocks.VOID_AIR.defaultBlockState());
            assertFalse(f.handler.canIterationBlockPos(first), "Void air cannot confirm a ready input");
            f.world.level.world.put(end, Blocks.STONE.defaultBlockState());
            assertFalse(f.handler.canIterationBlockPos(first), "A real obstruction must still block the chain");
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(previous);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void straightObserversCanStartInFrontOfAnExistingPiston(boolean sorted) throws Exception {
        boolean previous = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new Fixture(sorted, 0)) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(sorted);
            f.handler.liveSource = true;
            BlockPos first = new BlockPos(3, 2, 4), second = first.east(), end = second.east();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.WEST);
            var piston = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.DOWN);
            var section = f.world.chunks.get(0L).getSections()[4];
            section.setBlockState(3, 2, 4, observer);
            section.setBlockState(4, 2, 4, observer);
            section.setBlockState(5, 2, 4, piston);
            f.world.level.world.put(end, piston);
            var scope = new PrinterBox(3, 2, 4, 5, 2, 4);
            f.world.tick(10);
            var candidates = ScanIntegrationFixture.drain(f.handler.positions(scope));
            assertTrue(candidates.containsAll(List.of(first, second)));
            assertFalse(f.handler.canIterationBlockPos(second), "The output observer must wait for its input");
            assertTrue(f.handler.canIterationBlockPos(first), "The missing follower cannot relay a pulse");
            f.world.level.world.put(first, observer);
            f.world.cache.invalidate(first);
            f.targets.wake(first);
            f.world.tick(11);
            assertTrue(ScanIntegrationFixture.drain(f.handler.positions(scope)).contains(second));
            assertTrue(f.handler.canIterationBlockPos(second));
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(previous);
        }
    }

    @Test void aPistonBeyondAnUnfinishedOutputStillProtectsOtherLayouts() throws Exception {
        boolean previous = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new Fixture(true, 0)) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            BlockPos first = new BlockPos(3, 2, 4), second = first.east();
            var observer = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.WEST);
            var piston = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.DOWN);
            var section = f.world.chunks.get(0L).getSections()[4];
            section.setBlockState(3, 2, 4, observer);
            section.setBlockState(5, 2, 4, piston);
            f.world.level.world.put(second.east(), piston);
            for (var output : List.of(Blocks.SLIME_BLOCK.defaultBlockState(),
                    observer.setValue(ObserverBlock.FACING, Direction.UP),
                    observer.setValue(ObserverBlock.POWERED, true))) {
                section.setBlockState(4, 2, 4, output);
                assertFalse(f.handler.canIterationBlockPos(first));
            }
            section.setBlockState(4, 2, 4, observer);
            f.world.level.world.put(second, Blocks.STONE.defaultBlockState());
            assertFalse(f.handler.canIterationBlockPos(first), "An occupied output is not a gap");
            f.world.level.world.remove(second);
            f.world.level.world.put(second.east(), piston.setValue(PistonBaseBlock.EXTENDED, true));
            assertFalse(f.handler.canIterationBlockPos(first), "The piston must already match the schematic");
            f.world.level.world.put(second.east(), piston);
            section.setBlockState(2, 2, 4, Blocks.SLIME_BLOCK.defaultBlockState());
            f.world.level.world.put(first.west(), Blocks.SLIME_BLOCK.defaultBlockState());
            assertFalse(f.handler.canIterationBlockPos(first), "Only an empty sensing face can start this chain");
            section.setBlockState(2, 2, 4, Blocks.AIR.defaultBlockState());
            f.world.level.world.remove(first.west());
            section.setBlockState(4, 2, 5, piston);
            f.world.level.world.put(second.south(), piston);
            assertFalse(f.handler.canIterationBlockPos(first), "A piston to the side still blocks placement");
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(previous);
        }
    }

    @Test void emptyFaceToFaceObserversStayProtectedUntilSafetyIsDisabled() throws Exception {
        boolean previous = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new Fixture(true, 2)) {
            var section = f.world.chunks.get(0L).getSections()[4];
            var observer = Blocks.OBSERVER.defaultBlockState();
            BlockPos first = new BlockPos(8, 0, 8);
            section.setBlockState(8, 0, 8, observer.setValue(ObserverBlock.FACING, Direction.EAST));
            section.setBlockState(9, 0, 8, observer.setValue(ObserverBlock.FACING, Direction.WEST));
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            assertFalse(f.handler.canIterationBlockPos(first));
            assertFalse(f.handler.canIterationBlockPos(first.east()));
            f.world.level.world.put(first.east(), observer.setValue(ObserverBlock.FACING, Direction.WEST));
            assertFalse(f.handler.canIterationBlockPos(first), "Do not close an existing feedback loop");
            f.world.level.world.remove(first.east());
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(false);
            assertTrue(f.handler.canIterationBlockPos(first));
            assertTrue(f.handler.canIterationBlockPos(first.east()));
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(previous);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void pistonBelowAnUpwardObserverWaitsForItsRailOnlyWhenTheObserverExists(boolean schematicHasObserver) throws Exception {
        boolean previous = Configs.Print.SAFELY_OBSERVER.getBooleanValue();
        try (var f = new Fixture(true)) {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(true);
            BlockPos piston = new BlockPos(8, 183, 8);
            BlockPos observer = piston.above(), rail = observer.above();
            var pistonState = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.NORTH);
            var observerState = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.UP);
            var railState = Blocks.ACTIVATOR_RAIL.defaultBlockState().setValue(BlockStateProperties.POWERED, true);
            var sections = f.world.chunks.get(0L).getSections();
            var section = f.world.newChunk(0).getSections()[4];
            sections[(piston.getY() + 64) >> 4] = section;
            section.setBlockState(8, piston.getY() & 15, 8, pistonState);
            if (schematicHasObserver) section.setBlockState(8, observer.getY() & 15, 8, observerState);
            section.setBlockState(8, rail.getY() & 15, 8, railState);

            assertTrue(f.handler.canIterationBlockPos(piston), "Air above the piston cannot emit an observer pulse");
            f.world.level.world.put(observer, observerState);
            assertFalse(f.handler.canIterationBlockPos(piston), "A live observer faces the unfinished rail");
            f.world.level.world.put(rail, railState);
            assertTrue(f.handler.canIterationBlockPos(piston), "A finished observer input allows the piston");
        } finally {
            Configs.Print.SAFELY_OBSERVER.setBooleanValue(previous);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void pendingTargetSurvivesInspectionAndLeavesRetryQueueAfterConfirmation(boolean sorted) throws Exception {
        try (var f = new Fixture(sorted)) {
            f.stats.trackExpectedBlockState(HudStatsManager.Mode.PRINT, BlockPos.ZERO,
                    Blocks.COBBLESTONE.defaultBlockState());

            assertFalse(f.handler.canIterationBlockPos(BlockPos.ZERO));
            assertTrue(f.targets.hasRunnableWork(),
                    "A short confirmation wait must not lose a target from an exhausted source");
            assertEquals(List.of(BlockPos.ZERO), f.targets.retainedTargets());
            assertFalse(f.queue.iterator().hasNext(), "A retained retry must not occupy the fresh sorted queue");

            f.stats.confirmBlockUpdate(BlockPos.ZERO, Blocks.COBBLESTONE.defaultBlockState());
            f.world.level.world.put(BlockPos.ZERO, Blocks.COBBLESTONE.defaultBlockState());
            assertFalse(f.handler.canIterationBlockPos(BlockPos.ZERO));
            assertFalse(f.targets.hasRunnableWork(),
                    "A matching world state must retire the retained target instead of keeping FULL busy forever");
            assertTrue(f.targets.retainedTargets().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recentBreakWaitRetainsOnlyTheAffectedTarget(boolean sorted) throws Exception {
        try (var f = new Fixture(sorted)) {
            f.interactions.markRecentlyBroken(BlockPos.ZERO);

            assertFalse(f.handler.canIterationBlockPos(BlockPos.ZERO));
            assertTrue(f.targets.hasRunnableWork(), "A recent-break marker is a transient wait");
            assertEquals(List.of(BlockPos.ZERO), f.targets.retainedTargets());
            assertFalse(f.queue.iterator().hasNext(), "A retained retry must not occupy the fresh sorted queue");
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resolvedRetryIsDiscardedWhenItsTargetAlreadyMatches(boolean sorted) throws Exception {
        try (var f = new Fixture(sorted)) {
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);
            assertEquals(List.of(BlockPos.ZERO), f.targets.retainedTargets());
            assertFalse(f.queue.iterator().hasNext(), "A retained retry must not occupy the fresh sorted queue");
            f.world.level.world.put(BlockPos.ZERO, Blocks.COBBLESTONE.defaultBlockState());

            assertFalse(f.handler.canIterationBlockPos(BlockPos.ZERO));

            assertFalse(f.targets.hasRunnableWork(),
                    "An obsolete retry cannot keep the scanner awake after another action resolved it");
            assertTrue(f.targets.retainedTargets().isEmpty());
        }
    }

    @Test void retryOutsideExactReachDoesNotKeepTheScannerRunnable() throws Exception {
        try (var f = new Fixture(false)) {
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);
            f.handler.unreachable = true;

            assertTrue(ScanIntegrationFixture.drain(f.handler.positions()).isEmpty());

            assertFalse(f.targets.hasRunnableWork(),
                    "A target inside the coarse box but outside exact reach must leave the active retry queue");
        }
    }

    @Test void readyWorkflowAndRetryPreserveBufferedSortedSourceWithoutRepeatingTheirTarget() throws Exception {
        try (var f = new Fixture(true)) {
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(true);
            f.world.tick(10L);
            f.addReadyWorkflow(BlockPos.ZERO);
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);

            Iterable<BlockPos> positions = f.handler.positions();
            ScanCandidateIterable source = assertInstanceOf(ScanCandidateIterable.class, positions,
                    "A ready workflow prefix must preserve the sorted queue's scan metadata");

            assertTrue(source.isBuffered(), "Collecting the sorted queue must not consume its execution budget");
            assertEquals(ScanAvailability.READY, source.availability());
            assertEquals(List.of(BlockPos.ZERO), ScanIntegrationFixture.drain(source),
                    "A shared workflow, retry and sorted target gets only one attempt per pass");
            assertEquals(ScanAvailability.COMPLETE, source.availability());
        }
    }

    @Test void runtimeResetImmediatelyResuppliesACompletedSortedSourceWhileItsWorldStillMismatches() throws Exception {
        try (var f = new Fixture(true)) {
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(true);
            f.world.tick(10L);
            assertEquals(List.of(BlockPos.ZERO), ScanIntegrationFixture.drain(f.handler.positions()));
            // Retire candidate ownership without changing the world, as after a sent action
            // whose block update has not arrived before an activation transition.
            f.targets.onResult(BlockPos.ZERO, new PrintPlacementResult(
                    true, false, PrintPlacementResult.TaskEvent.SUCCESS, -1), false);
            assertTrue(ScanIntegrationFixture.drain(f.handler.positions()).isEmpty());
            assertEquals(ScanAvailability.COMPLETE, f.queue.availability());
            long dirty = f.world.engine().dirtyVersion();

            // FeatureModuleBase resets the public owner; exercise PRINT's actual reset hook too.
            f.world.engine().resetOwner(PrintHandler.NAME);
            f.handler.runtimeReset();

            assertEquals(List.of(BlockPos.ZERO), ScanIntegrationFixture.drain(f.handler.positions()),
                    "Activation reset must resupply the sorted owner immediately, in the same tick");
            assertEquals(dirty, f.world.engine().dirtyVersion());
            assertTrue(f.world.level.getBlockState(BlockPos.ZERO).isAir(), "No world update resolves this target");
        }
    }

    @ParameterizedTest @EnumSource(value = ScanAvailability.class, names = {"PAUSED", "COMPLETE"})
    void retryMergePreservesTailAvailabilityWithOneLazyLookahead(ScanAvailability tailState) throws Exception {
        try (var f = new Fixture(false)) {
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);
            var tail = new CountingScanSource(List.of(), false, tailState);
            ScanCandidateIterable source = assertInstanceOf(ScanCandidateIterable.class,
                    f.targets.mergeOrdinaryTargets(tail, f.world.level.getGameTime()),
                    "An ordinary retry prefix must preserve the live source's availability");
            assertFalse(source.isBuffered());
            assertEquals(ScanAvailability.READY, source.availability(), "The retained retry is available first");
            Iterator<BlockPos> iterator = source.iterator();
            assertEquals(0, tail.iterators, "Creating the mixed iterator must not create its live tail early");
            assertEquals(0, tail.probes, "Construction alone must not advance the live scan cursor");
            assertTrue(iterator.hasNext());
            assertTrue(iterator.hasNext());
            assertEquals(1, tail.iterators);
            assertEquals(1, tail.probes, "Comparing ordinary work needs only one probe of the empty tail");
            assertEquals(0, tail.fetches);

            assertEquals(BlockPos.ZERO, iterator.next());
            assertEquals(tailState, source.availability(), "Once the prefix is consumed, expose the tail state");
            assertFalse(iterator.hasNext());
            assertEquals(tailState, source.availability());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void mixedRetryStreamRetainsTailBudgetSemanticsAndDeduplicatesEachPass(boolean buffered) throws Exception {
        try (var f = new Fixture(false)) {
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);
            BlockPos next = BlockPos.ZERO.east();
            var tail = new CountingScanSource(List.of(BlockPos.ZERO, next, next), buffered, ScanAvailability.COMPLETE);
            ScanCandidateIterable source = assertInstanceOf(ScanCandidateIterable.class,
                    f.targets.mergeOrdinaryTargets(tail, f.world.level.getGameTime()));

            assertEquals(buffered, source.isBuffered(), "Only a buffered tail may bypass the live scan budget");
            assertEquals(List.of(BlockPos.ZERO, next), ScanIntegrationFixture.drain(source),
                    "Retries and repeated tail positions must not receive a second attempt in the same pass");
            assertEquals(ScanAvailability.COMPLETE, source.availability());
            assertEquals(List.of(BlockPos.ZERO, next), ScanIntegrationFixture.drain(source),
                    "Deduplication belongs to one iterator rather than suppressing a later retry pass");
        }
    }

    @Test void mixedRetryStreamWithRawTailKeepsBudgetChecksAndOnlyOneFreshLookahead() throws Exception {
        try (var f = new Fixture(false)) {
            f.targets.onResult(BlockPos.ZERO, PrintPlacementResult.deferred(false), false);
            BlockPos next = BlockPos.ZERO.east();
            var tail = new CountingRawSource(List.of(BlockPos.ZERO, next, next));
            ScanCandidateIterable source = assertInstanceOf(ScanCandidateIterable.class,
                    f.targets.mergeOrdinaryTargets(tail, f.world.level.getGameTime()));
            assertFalse(source.isBuffered(), "A raw iterable tail must remain subject to the scan budget");
            Iterator<BlockPos> iterator = source.iterator();
            assertEquals(0, tail.iterators);
            assertEquals(0, tail.probes);
            assertTrue(iterator.hasNext());
            assertEquals(1, tail.iterators);
            assertEquals(2, tail.fetches, "Discard the retry duplicate, then retain exactly one fresh lookahead");
            assertEquals(BlockPos.ZERO, iterator.next());
            assertTrue(iterator.hasNext());
            assertEquals(2, tail.fetches, "An earlier retry must not consume the next fresh target");
            assertEquals(next, iterator.next());
            assertFalse(iterator.hasNext());
            assertEquals(ScanAvailability.COMPLETE, source.availability());
        }
    }

    @Test void anUnsortedRetryUsesItsTurnBeforeContinuingIntoFreshWork() throws Exception {
        try (var f = new Fixture(false)) {
            var retry = BlockPos.ZERO;
            var fresh = retry.east();
            var tail = new CountingRawSource(List.of(retry, fresh, fresh));
            var attempted = new java.util.ArrayList<BlockPos>();
            f.handler.normalPositions = tail;
            f.handler.simpleExecution = true;
            f.handler.sourceBoxes = f.world.boxes;
            f.handler.execute = pos -> {
                attempted.add(pos);
                if (pos.equals(retry)) {
                    assertEquals(0, tail.probes, "A ready retry must execute before probing the cold source");
                    f.targets.deferUntil(pos, 9L);
                    f.handler.unusedAction();
                }
            };
            f.targets.deferUntil(retry, 4L);
            f.world.tick(5L);
            f.handler.runIteration(f.world.boxes.getFirst());
            assertEquals(List.of(retry, fresh), attempted);
        }
    }

    @Test void adjacentUpdatesCannotReofferAnUnsortedTargetDuringItsMaterialWait() throws Exception {
        try (var f = new Fixture(false)) {
            var target = BlockPos.ZERO;
            f.handler.liveSource = true;
            f.world.tick(1L);
            assertEquals(List.of(target), ScanIntegrationFixture.drain(f.handler.positions()));
            f.targets.waitForMaterial(target, 1L, false);
            f.world.tick(2L);
            f.world.cache.invalidate(target.east());
            f.targets.wake(target.east());
            assertTrue(ScanIntegrationFixture.drain(f.handler.positions()).isEmpty());
            assertEquals(List.of(target), f.targets.retainedTargets());
            f.world.tick(21L);
            assertEquals(List.of(target), ScanIntegrationFixture.drain(f.handler.positions()));
        }
    }

    @Test void realIterationExecutesItsReadyTargetBeforeTheStopHookReplenishes() throws Exception {
        try (var f = new Fixture(true, 513)) {
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(true);
            f.world.tick(10L);
            var initial = f.targets.sortedPositions(f.world.boxes, f.world.level,
                    f.world.schematic, f.world.player, 0).iterator();
            for (int index = 0; index < 241; index++) initial.next();
            f.world.tick(11L);
            f.handler.simpleExecution = true;
            f.handler.sourceBoxes = f.world.boxes;
            int[] executions = {0};
            f.handler.execute = pos -> {
                assertEquals(0, f.world.cache.metricsFor("print").acceptedTargets(),
                        "Ready execution must precede this tick's source production");
                executions[0]++;
                f.targets.onResult(pos, new PrintPlacementResult(true, false,
                        PrintPlacementResult.TaskEvent.SUCCESS, -1), false);
            };

            f.handler.runIteration(new PrinterBox(BlockPos.ZERO));

            assertEquals(1, executions[0], "The original per-tick execution limit still applies");
            assertEquals(16, f.world.cache.metricsFor("print").acceptedTargets(),
                    "The real runner must invoke PRINT's post-execution replenishment hook");
            List<BlockPos> remaining = new java.util.ArrayList<>(
                    ScanIntegrationFixture.drain(f.targets.readyOrdinaryTargets(11L)));
            remaining.addAll(ScanIntegrationFixture.drain(f.targets.readyOrdinaryTargets(11L)));
            assertEquals(30, remaining.size(), "The persistent lookahead and the next warm round retain every unexecuted target");
            assertEquals(30, new java.util.HashSet<>(remaining).size(), "Ownership transfer must not duplicate a retained target");
        }
    }

    private static final class TestPrintHandler extends PrintHandler {
        boolean unreachable;
        boolean simpleExecution;
        boolean liveSource;
        List<PrinterBox> sourceBoxes;
        Consumer<BlockPos> execute;
        Iterable<BlockPos> normalPositions;
        private TestPrintHandler() { super(null); }
        @Override protected BlockPos peekQueuedIterationTarget() { return super.peekQueuedIterationTarget(); }
        Iterable<BlockPos> positions() { return positions(new PrinterBox(BlockPos.ZERO)); }
        Iterable<BlockPos> positions(PrinterBox scope) { return super.getIterationPositions(scope); }
        void runtimeReset() { super.onRuntimeReset(); }
        void unusedAction() { setIterationConsumedEffectiveExecution(false); }
        @Override protected Predicate<BlockPos> createSelectionRangePredicate() { return pos -> true; }
        @Override protected Predicate<BlockPos> createScanReachPredicate() { return pos -> !this.unreachable; }
        @Override protected List<PrinterBox> getScanSourceBoxes(PrinterBox box) {
            return this.sourceBoxes == null ? List.of(box) : this.sourceBoxes;
        }
        @Override protected boolean canReachIterationPosition(BlockPos pos) { return !this.unreachable; }
        @Override protected boolean isInSelectionRange(BlockPos pos) { return true; }
        @Override protected boolean isSchematicBlockHandler() { return !this.simpleExecution; }
        @Override protected boolean iterationPositionsPrefilterReachAndSelection() { return this.simpleExecution; }
        @Override protected int getMaxEffectiveExecutionsPerTick() { return 1; }
        @Override public boolean isBlockPosOnCooldown(BlockPos pos) {
            return !this.simpleExecution && super.isBlockPosOnCooldown(pos);
        }
        @Override public boolean canIterationBlockPos(BlockPos pos) {
            return this.simpleExecution || super.canIterationBlockPos(pos);
        }
        @Override protected void executeIteration(BlockPos pos, AtomicReference<Boolean> skip) {
            this.execute.accept(pos);
        }
        @Override protected Iterable<BlockPos> getCachedFilteredIterationPositions(
                PrinterBox box, ScanIntent intent, Predicate<BlockPos> predicate) {
            if (this.liveSource) return super.getCachedFilteredIterationPositions(box, intent, predicate);
            return this.normalPositions == null ? List.of() : this.normalPositions;
        }
    }

    private static class CountingRawSource implements Iterable<BlockPos> {
        final List<BlockPos> positions;
        int iterators;
        int probes;
        int fetches;

        CountingRawSource(List<BlockPos> positions) { this.positions = positions; }

        @Override public Iterator<BlockPos> iterator() {
            this.iterators++;
            Iterator<BlockPos> delegate = this.positions.iterator();
            return new Iterator<>() {
                @Override public boolean hasNext() {
                    probes++;
                    return delegate.hasNext();
                }

                @Override public BlockPos next() { fetches++; return delegate.next(); }
            };
        }
    }

    private static final class CountingScanSource extends CountingRawSource implements ScanCandidateIterable {
        private final boolean buffered;
        private final ScanAvailability tailState;
        private ScanAvailability state;

        CountingScanSource(List<BlockPos> positions, boolean buffered, ScanAvailability tailState) {
            super(positions);
            this.buffered = buffered;
            this.tailState = tailState;
            this.state = positions.isEmpty() ? tailState : ScanAvailability.READY;
        }

        @Override public ScanAvailability availability() { return this.state; }
        @Override public boolean isBuffered() { return this.buffered; }

        @Override public Iterator<BlockPos> iterator() {
            this.state = this.positions.isEmpty() ? this.tailState : ScanAvailability.READY;
            Iterator<BlockPos> delegate = super.iterator();
            return new Iterator<>() {
                @Override public boolean hasNext() {
                    boolean available = delegate.hasNext();
                    if (!available) state = tailState;
                    return available;
                }

                @Override public BlockPos next() { return delegate.next(); }
            };
        }
    }

    private record ReadyTask(BlockPos pos) implements PrintTask {
        @Override public boolean shouldKeep(ClientLevel level, WorldSchematic schematic) { return true; }
        @Override public PrintTaskBuildResult buildAction(SchematicBlockContext context) { return PrintTaskBuildResult.SKIP; }
        @Override public PrintTaskAction createActionHandle(SchematicBlockContext context, Action action) { return null; }
    }

    private static final class Fixture implements AutoCloseable {
        final ScanIntegrationFixture world;
        final SortedSchematicTargetQueue queue;
        final PrintTargetScheduler targets;
        final InteractionUtils interactions = new InteractionUtils();
        final HudStatsManager stats = new HudStatsManager(null, () -> 10L);
        final PrintWorkflowScheduler workflows = new PrintWorkflowScheduler(() -> 10L, null);
        final TestPrintHandler handler;
        final boolean previousSorted = Configs.Print.PRINT_SORT_TARGETS.getBooleanValue();
        final PrinterRuntime previousRuntime = RuntimeAccess.currentOrNull();
        final Field schematicField = SchematicWorldHandler.class.getDeclaredField("world");
        final Object previousSchematic;

        Fixture(boolean sorted) throws Exception {
            this(sorted, 1);
        }

        Fixture(boolean sorted, int count) throws Exception {
            this.world = new ScanIntegrationFixture(count);
            this.queue = new SortedSchematicTargetQueue(this.world.engine());
            this.targets = new PrintTargetScheduler(this.queue, () -> {});
            var runtime = UnsafeTestAccess.allocate(PrinterRuntime.class);
            set(runtime, PrinterRuntime.class, "interactionUtils", this.interactions);
            RuntimeAccess.install(runtime);
            this.schematicField.setAccessible(true);
            this.previousSchematic = this.schematicField.get(SchematicWorldHandler.INSTANCE);
            this.schematicField.set(SchematicWorldHandler.INSTANCE, this.world.schematic);
            this.targets.setSortedMode(sorted);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(false);
            this.handler = UnsafeTestAccess.allocate(TestPrintHandler.class);
            set(handler, FeatureModuleBase.class, "id", "print");
            set(handler, FeatureModuleBase.class, "litematica", new LitematicaAdapter());
            set(handler, FeatureModuleBase.class, "hudStats", this.stats);
            set(handler, FeatureModuleBase.class, "level", this.world.level);
            set(handler, FeatureModuleBase.class, "player", this.world.player);
            set(handler, FeatureModuleBase.class, "scanEngine", this.world.engine());
            set(handler, FeatureModuleBase.class, "timing", RuntimeTiming.disabled());
            set(handler, FeatureModuleBase.class, "actionBroker",
                    new ActionBroker(() -> RuntimeEpoch.INITIAL, () -> null, null));
            set(handler, PrintHandler.class, "targets", this.targets);
            // This scan-only fixture exercises the full reset, including the executor's material history.
            set(handler, PrintHandler.class, "placementExecutor", new PrintPlacementExecutor(
                    null, null, null, this.stats, null, null, null, null,
                    new FluidContainment()));
            set(handler, PrintHandler.class, "guides", new Guides());
            set(handler, PrintHandler.class, "printTasks", this.workflows);
            set(handler, PrintHandler.class, "fallingPlacements",
                    new me.aleksilassila.litematica.printer.handler.handlers.print.FallingPlacementTracker());
            set(handler, PrintHandler.class, "printSkipFilters", new String[0]);
        }

        @SuppressWarnings("unchecked")
        void addReadyWorkflow(BlockPos pos) throws Exception {
            Field field = PrintWorkflowScheduler.class.getDeclaredField("tasks");
            field.setAccessible(true);
            ((Map<BlockPos, PrintTask>) field.get(this.workflows)).put(pos, new ReadyTask(pos));
            this.workflows.tick(this.world.level, this.world.schematic);
            assertTrue(this.workflows.hasReadyWorkflow(), "Fixture must produce a real ready workflow prefix");
        }

        @Override public void close() throws Exception {
            this.schematicField.set(SchematicWorldHandler.INSTANCE, this.previousSchematic);
            set(null, RuntimeAccess.class, "current", this.previousRuntime);
            Configs.Print.PRINT_SORT_TARGETS.setBooleanValue(this.previousSorted);
            this.world.close();
        }
    }

    private static void set(Object target, Class<?> type, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
//#endif
