package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirtyRegionTrackerTest {
    private final DirtyRegionTracker tracker = new DirtyRegionTracker();

    @AfterEach
    void resetTracker() {
        this.tracker.clear();
    }

    @Test
    void smallRegionQueriesMatchTheFullHistoryAcrossBordersReloadsAndEvictions() {
        var random = new java.util.Random(103);
        long seen = this.tracker.currentVersion();
        for (int step = 0; step < 250; step++) {
            int x = random.nextInt(65) - 32, y = random.nextInt(65) - 32, z = random.nextInt(65) - 32;
            var scope = new PrinterBox(x - 4, y - 4, z - 4, x + 4, y + 4, z + 4);
            this.tracker.markDirty(new BlockPos(x + random.nextInt(49) - 24, y, z));
            if (step % 17 == 0) this.tracker.markChunkDirty(x >> 4, z >> 4, -64, 64);
            if (step % 71 == 0) this.tracker.clear();
            assertLocalMatchesSnapshot(seen, scope);
            seen = this.tracker.currentVersion();
            assertLocalMatchesSnapshot(seen, scope);
        }
        for (int i = 0; i < 8300; i++) this.tracker.markDirty(new BlockPos(16 * i + 1, 1, 1));
        assertLocalMatchesSnapshot(seen, new PrinterBox(new BlockPos(-400, -7, 200)));
    }

    private void assertLocalMatchesSnapshot(long seen, PrinterBox scope) {
        var full = this.tracker.snapshotAfter(seen, scope);
        assertEquals(full.boxes().isEmpty() ? full.version() : -1L, this.tracker.reusableVersion(seen, scope));
    }

    @Test
    void retainsAtMostConfiguredRegionLimit() {
        this.tracker.clear();
        for (int index = 0; index < 10_000; index++) {
            this.tracker.markDirty(new BlockPos(index * 16 + 1, 64, 1));
        }
        assertEquals(8_192, this.tracker.retainedRegionCount());
    }

    @Test
    void historyGapRequestsBoundedFullRescan() {
        this.tracker.clear();
        long staleVersion = this.tracker.currentVersion();
        for (int index = 0; index < 10_000; index++) {
            this.tracker.markDirty(new BlockPos(index * 16 + 1, 64, 1));
        }
        PrinterBox bounds = new PrinterBox(0, 0, 0, 15, 15, 15);
        DirtyRegionTracker.DirtySnapshot snapshot = this.tracker.snapshotAfter(staleVersion, bounds);
        assertEquals(1, snapshot.boxes().size());
        assertSame(bounds, snapshot.boxes().get(0));
        assertTrue(snapshot.version() > staleVersion);
    }
}
