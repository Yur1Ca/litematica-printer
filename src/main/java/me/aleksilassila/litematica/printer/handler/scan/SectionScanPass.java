package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage;
import me.aleksilassila.litematica.printer.handler.scan.SectionScanSession.Candidate;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Advances the live cursor and bounded repair passes, preserving the session between ticks. */
final class SectionScanPass {
    private SectionScanPass() {}

    static void rebuildDistanceCursor(SectionScanSession scan) {
        scan.distanceCursor.close();
        scan.scanHandle.close();
        scan.scanHandle = scan.createScanHandle();
        scan.distanceCursor = createDistanceCursor(scan);
        scan.cursorRevision = scan.sourceRevision;
        scan.exhaustedUntilTick = Long.MIN_VALUE;
        scan.lastChunkX = Integer.MIN_VALUE;
        scan.lastChunkZ = Integer.MIN_VALUE;
        scan.lastChunkLoaded = false;
        scan.cursorPrepared = false;
        scan.offeredDirtyPositions.clear();
        scan.deferredDirtyRescan = false;
    }

    static PositionCursor createDistanceCursor(SectionScanSession scan) {
        scan.recordReason(Reason.CURSOR_CREATED);
        long cursorStart = scan.metrics.timing.start();
        try {
            if (scan.snapshots != null) {
                return new ConstructionPositionCursor(scan.repairBoxes == null ? scan.sourceBoxes : scan.repairBoxes,
                        scan.region, scan.constructionOrder);
            }
            if (scan.intent == ScanIntent.PRINT
                    && !Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()
                    && scan.schematicIndex != null
                    && scan.schematicIndex.isReady()) {
                return new IndexedPositionCursor(scan.printCandidates, scan.sourceBoxes, scan.region,
                        scan.metrics.timing, scan.metrics.owner, scan.shadow, scan.scanHandle);
            }
            return new SynchronousPositionCursor(
                    scan.sourceBoxes,
                    scan.region.centerX(),
                    scan.region.centerY(),
                    scan.region.centerZ(),
                    scan.region.maxDistanceBand()
            );
        } finally {
            scan.metrics.timing.finish(scan.metrics.owner, Stage.CURSOR_BUILD, cursorStart);
        }
    }

    static boolean startRepair(SectionScanSession scan, long tickTime) {
        SectionCoverageCursor.PollResult result = scan.repairCoverage.poll(scan.repairPosition, 64);
        if (result == SectionCoverageCursor.PollResult.COMPLETE) {
            scan.repairCoverage.reset();
            result = scan.repairCoverage.poll(scan.repairPosition, 64);
        }
        if (result == SectionCoverageCursor.PollResult.PAUSED) {
            scan.paused = true;
            scan.nextRepairTick = tickTime + 1;
            return false;
        }
        if (result != SectionCoverageCursor.PollResult.AVAILABLE) {
            scan.nextRepairTick = tickTime + 20;
            return false;
        }
        int sectionX = scan.repairPosition.getX(), sectionY = scan.repairPosition.getY(), sectionZ = scan.repairPosition.getZ();
        long key = ScanGeometry.sectionKey(sectionX, sectionY, sectionZ);
        List<PrinterBox> boxes = new ArrayList<>();
        int minX = sectionX << 4, minY = sectionY << 4, minZ = sectionZ << 4;
        for (PrinterBox box : scan.sourceBoxes) {
            int x1 = Math.max(minX, box.minX), y1 = Math.max(minY, box.minY), z1 = Math.max(minZ, box.minZ);
            int x2 = Math.min(minX + 15, box.maxX), y2 = Math.min(minY + 15, box.maxY), z2 = Math.min(minZ + 15, box.maxZ);
            if (x1 <= x2 && y1 <= y2 && z1 <= z2) boxes.add(new PrinterBox(x1, y1, z1, x2, y2, z2));
        }
        scan.snapshots.invalidateSection(key, scan.intent, Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue());
        scan.chunkCandidateCache.invalidate(sectionX, sectionZ);
        scan.repairBoxes = List.copyOf(boxes);
        rebuildDistanceCursor(scan);
        scan.nextRepairTick = tickTime + 20;
        return true;
    }

    static Candidate nextByPlayerDistance(SectionScanSession scan,
            WorldObservationPort observation,
            long tickTime,
            BooleanSupplier shouldPause,
            Predicate<BlockPos> preFilter,
            boolean unbounded,
            BooleanSupplier tryAdvance
    ) {
        if (observation == null) {
            scan.cursorRevision = scan.sourceRevision;
            finishPass(scan, tickTime);
            return null;
        }
        int scanned = 0;
        int checkedSectionY = Integer.MIN_VALUE;
        boolean sectionHasCandidates = true;
        while (true) {
            if (!unbounded
                    && scanned > 0
                    && scanned % SectionScanSession.BUDGET_CHECK_INTERVAL == 0
                    && shouldPause.getAsBoolean()) {
                scan.paused = true;
                return null;
            }
            boolean fromCursor = false;
            BlockPos dirtyPos;
            if (scan.snapshots != null) {
                if (!scan.cursorPrepared && !scan.distanceCursor.isComplete()) {
                    if (!tryAdvance.getAsBoolean()) {
                        scan.paused = true;
                        return null;
                    }
                    PositionCursor.PollResult result = scan.cursorRevision != scan.sourceRevision && scan.sourceBoxes.size() == 1
                            && scan.distanceCursor instanceof ConstructionPositionCursor cursor
                            ? cursor.poll(scan.cursorPosition, scan.sourceBoxes.getFirst())
                            : scan.distanceCursor.poll(scan.cursorPosition);
                    scan.cursorPrepared = result == PositionCursor.PollResult.AVAILABLE;
                }
                ScanDirtyPosition dirty = scan.dirtyPositions.peek();
                if (dirty != null && (!scan.cursorPrepared
                        || scan.constructionOrder.compare(dirty.pos().asLong(), scan.cursorPosition.asLong()) <= 0)) {
                    if (!tryAdvance.getAsBoolean()) {
                        scan.paused = true;
                        return null;
                    }
                    dirtyPos = scan.dirtyPositions.remove().pos();
                    scan.dirtyPositionKeys.remove(ScanCache.key(dirtyPos));
                    if (scan.offeredDirtyPositions.size() < SectionScanSession.MAX_DIRTY_POSITIONS) {
                        scan.offeredDirtyPositions.add(ScanCache.key(dirtyPos));
                    }
                } else {
                    dirtyPos = null;
                }
            } else {
                if (!tryAdvance.getAsBoolean()) {
                    scan.paused = true;
                    return null;
                }
                dirtyPos = pollDirtyPositionBefore(scan, scan.distanceCursor.peekDistanceSqr());
            }
            int x;
            int y;
            int z;
            if (dirtyPos != null) {
                x = dirtyPos.getX();
                y = dirtyPos.getY();
                z = dirtyPos.getZ();
                scan.liveMutable.set(x, y, z);
            } else {
                PositionCursor.PollResult pollResult;
                if (scan.snapshots != null) {
                    pollResult = scan.cursorPrepared ? PositionCursor.PollResult.AVAILABLE : PositionCursor.PollResult.COMPLETE;
                    if (scan.cursorPrepared) scan.liveMutable.set(scan.cursorPosition);
                    scan.cursorPrepared = false;
                } else {
                    pollResult = scan.distanceCursor.poll(scan.liveMutable);
                }
                if (pollResult == PositionCursor.PollResult.COMPLETE) {
                    if (finishPass(scan, tickTime)) {
                        return null;
                    }
                    continue;
                }
                x = scan.liveMutable.getX();
                y = scan.liveMutable.getY();
                z = scan.liveMutable.getZ();
                fromCursor = true;
            }
            scanned++;

            if (!preFilter.test(scan.liveMutable)) {
                continue;
            }

            int chunkX = ScanGeometry.sectionCoord(x);
            int chunkZ = ScanGeometry.sectionCoord(z);
            if (chunkX != scan.lastChunkX || chunkZ != scan.lastChunkZ) {
                checkedSectionY = Integer.MIN_VALUE;
                scan.lastChunkX = chunkX;
                scan.lastChunkZ = chunkZ;
                if (!observation.hasChunk(chunkX, chunkZ)) {
                    scan.lastChunkLoaded = false;
                } else {
                    scan.lastChunkLoaded = scan.chunkCandidateCache.getOrCompute(
                            chunkX,
                            chunkZ,
                            () -> observation.hasCandidatesInChunk(
                                scan.intent,
                                chunkX,
                                chunkZ,
                                Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()
                            )
                    );
                }
            }
            if (!scan.lastChunkLoaded) {
                // Chunk-level rejection is stronger than section metadata. Do not walk
                // every cell of an empty or unloaded chunk before its next wake/repair.
                if (fromCursor && scan.distanceCursor instanceof ConstructionPositionCursor cursor) cursor.skipSection();
                continue;
            }

            int sectionY = ScanGeometry.sectionCoord(y);
            long sectionKey = ScanGeometry.sectionKey(chunkX, sectionY, chunkZ);
            if (scan.snapshots != null) {
                // The caller can change the world between deliveries, so this lookup is shared
                // only by consecutive cells inspected in this call.
                if (sectionY != checkedSectionY) {
                    checkedSectionY = sectionY;
                    sectionHasCandidates = observation.hasCandidatesInSection(scan.intent,
                            chunkX, sectionY, chunkZ, Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue());
                }
                if (!sectionHasCandidates) {
                    if (fromCursor && scan.distanceCursor instanceof ConstructionPositionCursor cursor) cursor.skipSection();
                    continue;
                }
            }
            scan.metrics.recordScannedSection(sectionKey);

            if (scan.snapshots != null && scan.intent != ScanIntent.CUSTOM
                    && !scan.snapshots.hasPotentialOrUnknown(sectionKey, scan.intent,
                    Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue())) {
                if (fromCursor && scan.distanceCursor instanceof ConstructionPositionCursor cursor) cursor.skipSection();
                continue;
            }

            scan.metrics.scannedBlocks++;
            if (scan.intent == ScanIntent.CUSTOM) {
                return candidate(scan, x, y, z, (byte) 0, tickTime);
            }
            byte flags;
            long classifyStart = scan.metrics.timing.start();
            try {
                flags = observation.classify(
                        scan.intent,
                        scan.liveMutable,
                        Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()
                );
            } finally {
                scan.metrics.timing.finish(scan.metrics.owner, Stage.CLASSIFICATION, classifyStart);
            }
            if (flags != 0) {
                return candidate(scan, x, y, z, flags, tickTime);
            }
            if (scan.snapshots != null && fromCursor && scan.distanceCursor instanceof ConstructionPositionCursor cursor
                    && !scan.snapshots.hasPotentialOrUnknown(sectionKey, scan.intent,
                    Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue())) cursor.skipSection();
        }
    }

    private static Candidate candidate(SectionScanSession scan, int x, int y, int z, byte flags, long tickTime) {
        if (scan.distanceCursor.isComplete() && !scan.cursorPrepared && scan.dirtyPositions.isEmpty()
                && scan.cursorRevision == scan.sourceRevision) {
            // The consumer may stop after this candidate. Do not spend the next tick merely
            // discovering that this pass ended; same-tick restarts remain forbidden.
            finishPass(scan, tickTime);
        }
        return new Candidate(new BlockPos(x, y, z), flags);
    }

    private static BlockPos pollDirtyPositionBefore(SectionScanSession scan, long sourceDistanceSqr) {
        while (!scan.dirtyPositions.isEmpty()) {
            ScanDirtyPosition dirty = scan.dirtyPositions.peek();
            if (dirty.distanceSqr() > sourceDistanceSqr) {
                return null;
            }
            scan.dirtyPositions.poll();
            BlockPos pos = dirty.pos();
            scan.dirtyPositionKeys.remove(ScanCache.key(pos));
            if (ScanGeometry.containsAny(scan.sourceBoxes, pos)) {
                return pos;
            }
        }
        return null;
    }

    private static boolean finishPass(SectionScanSession scan, long tickTime) {
        // A finite traversal establishes maintenance even when deferred updates require
        // another pass immediately; repeated follow-ups must not postpone its first deadline.
        if (scan.snapshots != null && scan.nextRepairTick == Long.MAX_VALUE) scan.nextRepairTick = tickTime + 20;
        boolean needsRescan = scan.cursorRevision != scan.sourceRevision || scan.deferredDirtyRescan;
        // A dirty-only wake may arrive before every tick and prevent canScan() from ever
        // observing the sleeping state. Give due repair a turn when ordinary work drains.
        // A repair pass itself must still yield instead of chaining overdue sections.
        if (scan.snapshots != null && scan.repairBoxes == null && tickTime >= scan.nextRepairTick
                && startRepair(scan, tickTime)) {
            // Starting repair replaces the cursor. Preserve a pending full traversal so
            // repeated dirty deferrals cannot suppress repair or disappear behind it.
            scan.deferredDirtyRescan = needsRescan;
            scan.chunkRechecks.finishPass(scan.sourceBoxes, (ConstructionPositionCursor) scan.distanceCursor);
            return false;
        }
        if (needsRescan) {
            scan.recordReason(Reason.SOURCE_CHANGED);
            scan.repairBoxes = null;
            scan.chunkRechecks.resetPass();
            rebuildDistanceCursor(scan);
            return false;
        }
        if (scan.distanceCursor instanceof ConstructionPositionCursor cursor
                && scan.chunkRechecks.finishPass(scan.sourceBoxes, cursor)) return false;
        // Legacy diagnostic cursors restart next tick. Production worksets sleep until a local
        // change or due repair; the outer coordinator never delays admission.
        scan.exhaustedUntilTick = scan.snapshots == null ? tickTime + 1 : Long.MAX_VALUE;
        if (scan.snapshots != null) {
            scan.repairBoxes = null;
        }
        scan.metrics.completedPasses++;
        return true;
    }
}
