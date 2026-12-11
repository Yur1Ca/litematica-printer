package me.aleksilassila.litematica.printer.handler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SchematicProgressTest {
    @Test
    void emptyPlacementIsComplete() {
        assertProgress(new SchematicProgress(0, 0, 0, 0), 1000, 0, 0);
    }

    @Test
    void reportsEmptyPartialAndCompletedConstruction() {
        assertProgress(new SchematicProgress(10_000, 10_000, 0, 0), 0, 1000, 10_000);
        assertProgress(new SchematicProgress(10_000, 10_000, 6750, 0), 675, 325, 3250);
        assertProgress(new SchematicProgress(10_000, 10_000, 10_000, 0), 1000, 0, 0);
    }

    @Test
    void unknownBlocksDoNotMakeTheDisplayedLowerBoundRoundUp() {
        SchematicProgress progress = new SchematicProgress(600, 500, 400, 200);
        assertProgress(progress, 666, 334, 200);
        assertEquals(100, progress.unknown());
        assertEquals(200, progress.cached());
    }

    @Test
    void onlyACompletedPlacementShowsOneHundredPercent() {
        assertProgress(new SchematicProgress(10_000, 10_000, 9999, 0), 999, 1, 1);
        assertProgress(new SchematicProgress(10_000, 9999, 9999, 0), 999, 1, 1);
        assertProgress(new SchematicProgress(10_000, 10_000, 10_000, 0), 1000, 0, 0);
    }

    @Test
    void aRecountReplacesThePreviousSectionSizeIncludingCachedCounts() {
        var counter = new SchematicProgress.Counter();
        var section = new SchematicProgress.Counter.Section();
        counter.update(section, 4, -1);
        counter.update(section, 5, 5);
        assertEquals(new SchematicProgress(5, 5, 5, 0), counter.snapshot());
        counter.markCached(section);
        counter.update(section, 2, 1);
        assertEquals(new SchematicProgress(2, 2, 1, 0), counter.snapshot());
        counter.update(section, 0, 0);
        assertEquals(new SchematicProgress(0, 0, 0, 0), counter.snapshot());
    }

    @Test
    void keepsLastObservationOnUnloadAndReplacesItOnReload() {
        var counter = new SchematicProgress.Counter();
        var near = new SchematicProgress.Counter.Section();
        var far = new SchematicProgress.Counter.Section();

        counter.update(near, 5, 5);
        counter.update(far, 3, -1);
        assertEquals(new SchematicProgress(8, 5, 5, 0), counter.snapshot());

        counter.markCached(near);
        counter.markCached(near);
        assertEquals(new SchematicProgress(8, 5, 5, 5), counter.snapshot());

        counter.update(near, 5, 3);
        assertEquals(new SchematicProgress(8, 5, 3, 0), counter.snapshot());

        counter.update(far, 3, 3);
        counter.update(near, 5, 5);
        assertEquals(new SchematicProgress(8, 8, 8, 0), counter.snapshot());
    }

    private static void assertProgress(SchematicProgress progress, int built, int remaining, long blocks) {
        assertEquals(built, progress.builtTenths());
        assertEquals(remaining, progress.remainingTenths());
        assertEquals(blocks, progress.remaining());
    }
}
