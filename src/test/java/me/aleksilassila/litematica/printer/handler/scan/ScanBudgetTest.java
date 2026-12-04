package me.aleksilassila.litematica.printer.handler.scan;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanBudgetTest {
    @Test
    void exhaustedDiscoveryTimeDoesNotSpendIterationTime() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        budget.beginTick(1);
        var slice = budget.openSlice(new ScanMetricsAccumulator());
        now.set(20_000_000L);
        budget.record(new ScanMetricsAccumulator(), 0L);
        assertTrue(budget.isExceeded(now.get()));
        assertFalse(slice.isExceeded(0L), "Nested discovery is excluded from iteration's independent allowance");
        slice.finish(0L);
        assertFalse(budget.openSlice(new ScanMetricsAccumulator()).isExceeded(0L));
    }

    @Test
    void exhaustedDiscoveryStepsDoNotSpendBufferedCandidateQuota() {
        var budget = new ScanBudget(() -> 0L, () -> 2_000_000L);
        budget.beginTick(1);
        while (budget.tryAdvance()) { }
        assertTrue(budget.isExceeded(0L));
        var iteration = budget.openSlice(new ScanMetricsAccumulator());
        assertTrue(iteration.tryAdvance(), "A ready candidate uses a separate planning quota");
        assertFalse(iteration.isExceeded(0L));
    }

    @Test
    void oneOwnersRecordedWorkConsumesTheSharedScanBudget() {
        AtomicLong now = new AtomicLong();
        long configuredNanos = 2_000_000L;
        ScanBudget budget = new ScanBudget(now::get, () -> configuredNanos);
        ScanMetricsAccumulator metrics = new ScanMetricsAccumulator();

        budget.beginTick(1L);
        now.set(configuredNanos);
        assertTrue(budget.isExceeded(0L));
        budget.record(metrics, 0L);
        assertTrue(budget.isExceeded(now.get()));
        assertEquals(configuredNanos, metrics.scanNanos);
    }

    @Test
    void budgetResetsAtTheStartOfTheNextTick() {
        AtomicLong now = new AtomicLong();
        long configuredNanos = 2_000_000L;
        ScanBudget budget = new ScanBudget(now::get, () -> configuredNanos);

        budget.beginTick(1L);
        now.set(configuredNanos);
        assertTrue(budget.isExceeded(0L));
        budget.record(new ScanMetricsAccumulator(), 0L);
        budget.beginTick(1L);
        assertTrue(budget.isExceeded(now.get()), "Repeated beginTick cannot grant another budget");

        budget.beginTick(2L);
        assertFalse(budget.isExceeded(now.get()));
    }

    @Test
    void repeatedCandidateLookupsAccumulateAcrossTheWholeTick() {
        AtomicLong now = new AtomicLong();
        long configuredNanos = 2_000_000L;
        ScanBudget budget = new ScanBudget(now::get, () -> configuredNanos);
        ScanMetricsAccumulator metrics = new ScanMetricsAccumulator();

        budget.beginTick(1L);
        now.set(800_000L);
        budget.record(metrics, 0L);

        long secondLookupStart = now.get();
        now.set(1_600_000L);
        budget.record(metrics, secondLookupStart);

        long thirdLookupStart = now.get();
        now.set(2_050_000L);
        assertTrue(budget.isExceeded(thirdLookupStart));
        assertEquals(1_600_000L, metrics.scanNanos, "In-progress work is charged when the lookup records it");
        budget.record(metrics, thirdLookupStart);
        assertEquals(2_050_000L, metrics.scanNanos);
        assertTrue(budget.isExceeded(now.get()));
    }

    @Test
    void differentOwnersAddUpToTheBudgetWhileKeepingSeparateMetrics() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        var mine = new ScanMetricsAccumulator();
        var fluid = new ScanMetricsAccumulator();
        budget.beginTick(10);
        now.set(700_000L);
        budget.record(print, 0L);
        now.set(1_500_000L);
        budget.record(mine, 700_000L);
        assertFalse(budget.isExceeded(now.get()));
        now.set(2_000_000L);
        assertTrue(budget.isExceeded(1_500_000L));
        budget.record(fluid, 1_500_000L);
        assertTrue(budget.isExceeded(now.get()));
        assertEquals(700_000L, print.scanNanos);
        assertEquals(800_000L, mine.scanNanos);
        assertEquals(500_000L, fluid.scanNanos);
    }

    @Test
    void resettingTheBudgetAllowsANewLifetimeAtTheSameGameTick() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        budget.beginTick(10);
        now.set(2_000_000L);
        budget.record(new ScanMetricsAccumulator(), 0L);
        budget.reset();
        budget.beginTick(10);
        assertFalse(budget.isExceeded(now.get()));
    }

    @Test
    void rotatingTheFirstOwnerAllowsEachOwnerToProgressAfterTheNextTickReset() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        var mine = new ScanMetricsAccumulator();
        budget.beginTick(10);
        now.set(2_000_000L);
        budget.record(print, 0L);
        assertTrue(budget.isExceeded(now.get()));

        budget.beginTick(11);
        long mineStart = now.get();
        assertFalse(budget.isExceeded(mineStart));
        now.set(4_000_000L);
        budget.record(mine, mineStart);
        assertTrue(budget.isExceeded(now.get()));
        assertEquals(2_000_000L, print.scanNanos);
        assertEquals(2_000_000L, mine.scanNanos);
    }

    @Test
    void setupAndLookupStartTimesUseTheInjectedClockForTheSameBudget() {
        var now = new AtomicLong(50_000_000L);
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        budget.beginTick(10);
        long setupStart = budget.start();
        now.addAndGet(750_000L);
        budget.record(print, setupStart);
        long lookupStart = budget.start();
        now.addAndGet(1_250_000L);
        assertTrue(budget.isExceeded(lookupStart));
        budget.record(print, lookupStart);
        assertEquals(2_000_000L, print.scanNanos);
        assertTrue(budget.isExceeded(budget.start()));
    }

    @Test
    void workSliceDoesNotChargeRecordedSetupAndLookupTwice() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 1_000_000L);
        var previousOwner = new ScanMetricsAccumulator();
        var print = new ScanMetricsAccumulator();
        budget.beginTick(10);
        now.set(300_000L);
        budget.record(previousOwner, 0L);
        var slice = budget.openSlice(print);
        now.set(400_000L);
        budget.record(print, 300_000L); // Setup inside the outer slice.
        now.set(600_000L);
        budget.record(print, 400_000L); // Lookup inside the same slice.
        now.set(800_000L); // Another 0.2 ms of outer planning was not recorded separately.
        assertFalse(slice.isExceeded(0L), "The 0.3 ms of nested records is part of this slice's 0.5 ms");
        slice.finish(0L);
        assertEquals(500_000L, print.scanNanos);
        assertEquals(300_000L, previousOwner.scanNanos);
        assertFalse(budget.isExceeded(now.get()));
        long nextLookup = budget.start();
        now.set(1_000_000L);
        assertFalse(budget.isExceeded(nextLookup), "Iteration planning does not reduce discovery's remaining 0.4 ms");
        now.set(1_200_000L);
        assertTrue(budget.isExceeded(nextLookup));
    }

    @Test
    void outerPlanningAloneExhaustsTheSharedBudgetForTheNextOwner() {
        var now = new AtomicLong(50_000_000L);
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        budget.beginTick(10);
        var slice = budget.openSlice(print);
        now.addAndGet(2_000_000L); // Cached target sorting/planning without a live scan lookup.
        assertTrue(slice.isExceeded(0L));
        slice.finish(0L);
        assertEquals(2_000_000L, print.scanNanos);
        var mine = budget.openSlice(new ScanMetricsAccumulator());
        assertTrue(mine.isExceeded(0L), "Creating another owner slice must not grant a fresh budget");
        mine.finish(0L);
    }

    @Test
    void workSliceExcludesActionTimeButRetainsSetupAndPlanning() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        budget.beginTick(10);
        var slice = budget.openSlice(print);
        now.set(400_000L);
        budget.record(print, 0L);
        now.set(5_400_000L); // Five milliseconds inside the actual action executor.
        assertFalse(slice.isExceeded(5_000_000L));
        now.set(5_700_000L); // Another 0.3 ms of planning after the action.
        slice.finish(5_000_000L);
        assertEquals(700_000L, print.scanNanos);
        long nextLookup = budget.start();
        now.set(7_299_999L);
        assertFalse(budget.isExceeded(nextLookup));
        now.incrementAndGet();
        assertTrue(budget.isExceeded(nextLookup));
    }

    @Test
    void finishingAWorkSliceTwiceDoesNotChargeTimeAfterItsFirstFinish() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        var print = new ScanMetricsAccumulator();
        budget.beginTick(10);
        var slice = budget.openSlice(print);
        now.set(900_000L);
        slice.finish(0L);
        now.set(3_000_000L);
        slice.finish(0L);
        assertEquals(900_000L, print.scanNanos);
        assertFalse(budget.isExceeded(now.get()));
    }

    @Test
    void excludedTimeCannotCreateCreditAgainstAnEarlierOwnersWork() {
        var now = new AtomicLong();
        var budget = new ScanBudget(now::get, () -> 2_000_000L);
        budget.beginTick(10);
        now.set(1_000_000L);
        budget.record(new ScanMetricsAccumulator(), 0L);
        var print = new ScanMetricsAccumulator();
        var slice = budget.openSlice(print);
        now.set(1_100_000L);
        assertFalse(slice.isExceeded(5_000_000L));
        slice.finish(5_000_000L);
        assertEquals(0L, print.scanNanos);
        long nextLookup = budget.start();
        now.set(2_100_000L);
        assertTrue(budget.isExceeded(nextLookup));
    }
}
