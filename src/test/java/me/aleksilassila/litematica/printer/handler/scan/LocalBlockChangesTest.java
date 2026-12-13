package me.aleksilassila.litematica.printer.handler.scan;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalBlockChangesTest {
    @Test void onlyChangesWithinTheLayoutReachInvalidateIt() {
        var cache = new ScanCache();
        var changes = cache.localChanges();
        var center = new BlockPos(-16, -38, -3);
        long start = changes.revision();
        cache.invalidate(center.offset(2, 2, 1));
        cache.invalidateChunk(0, -1, -64, 319);
        assertFalse(changes.changedWithin(start, center, 4));
        cache.invalidate(center.offset(2, 1, 1));
        assertTrue(changes.changedWithin(start, center, 4));
        long latest = changes.revision();
        cache.invalidateChunk(-2, 0, -64, 319);
        assertTrue(changes.changedWithin(latest, center, 4));
        assertFalse(changes.changedWithin(latest, center, 3));
    }

    @Test void aHistoryGapOrWorldResetCannotSuppressARecheck() {
        var cache = new ScanCache();
        var changes = cache.localChanges();
        long start = changes.revision();
        for (int i = 0; i < 1024; i++) cache.invalidate(new BlockPos(100, 0, 100));
        assertTrue(changes.changedWithin(start, BlockPos.ZERO, 4));
        long latest = changes.revision();
        assertFalse(changes.changedWithin(latest, BlockPos.ZERO, 4));
        cache.clear();
        assertTrue(changes.changedWithin(latest, BlockPos.ZERO, 4));
        assertFalse(changes.changedWithin(changes.revision(), BlockPos.ZERO, 4));
    }
}
