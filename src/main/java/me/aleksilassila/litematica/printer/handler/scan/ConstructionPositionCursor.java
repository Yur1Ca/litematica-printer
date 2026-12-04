package me.aleksilassila.litematica.printer.handler.scan;

import me.aleksilassila.litematica.printer.core.scan.ConstructionOrder;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;

/** Merges lazy storage columns into global Y/Z/X rows without retaining emitted positions. */
final class ConstructionPositionCursor implements PositionCursor {
    private static final int MIN_PACKED_XZ = -33_554_432;
    private static final int MAX_PACKED_XZ = 33_554_431;
    private static final int MIN_PACKED_Y = -2048;
    private static final int MAX_PACKED_Y = 2047;
    private static final int SECTION_SIZE = 16;

    private final ScanRegion region;
    private final ConstructionOrder order;
    private final PriorityQueue<ColumnNode> heads;
    private long lastPolled;
    private boolean hasPolled;

    ConstructionPositionCursor(List<PrinterBox> boxes, ScanRegion region, ConstructionOrder order) {
        this.region = region;
        this.order = order;
        this.heads = new PriorityQueue<>((first, second) -> order.compare(
                first.cursor.packed(), second.cursor.packed()));
        for (PrinterBox box : boxes) this.addBox(box);
    }

    /** Merge a changed region with the remaining, already ordered coverage. */
    void addBox(PrinterBox box) {
        SourceBounds bounds = SourceBounds.clip(box, this.region);
        if (bounds == null) return;
        if (this.order.hasStartPosition()) this.offerRotatedBounds(bounds);
        else this.offerBounds(bounds);
    }

    boolean mayOverlap(List<PrinterBox> boxes) {
        for (ColumnNode node : this.heads) {
            for (PrinterBox box : boxes) {
                if (node.cursor.overlapsRemaining(box)) return true;
            }
        }
        return false;
    }

    /** Select one geometric start in O(boxes), without reading or expanding selected blocks. */
    static ConstructionOrder nearestOrder(List<PrinterBox> boxes, ScanRegion region, boolean descendingY) {
        ConstructionOrder base = new ConstructionOrder(region.centerX(), region.centerZ(), descendingY);
        BlockPos nearest = null;
        long nearestDistance = Long.MAX_VALUE;
        long maxDistance = (long) region.maxDistanceBand() * region.maxDistanceBand();
        for (PrinterBox box : boxes) {
            SourceBounds bounds = SourceBounds.clip(box, region);
            if (bounds == null) continue;
            int x = Math.max(bounds.minX, Math.min(bounds.maxX, region.centerX()));
            int y = Math.max(bounds.minY, Math.min(bounds.maxY, region.centerY()));
            int z = Math.max(bounds.minZ, Math.min(bounds.maxZ, region.centerZ()));
            long dx = x - (long) region.centerX(), dy = y - (long) region.centerY();
            long dz = z - (long) region.centerZ();
            long distance = dx * dx + dy * dy + dz * dz;
            if (distance > maxDistance) continue;
            if (distance < nearestDistance || distance == nearestDistance && nearest != null
                    && base.compare(BlockPos.asLong(x, y, z), nearest.asLong()) < 0) {
                nearest = new BlockPos(x, y, z);
                nearestDistance = distance;
            }
        }
        return nearest == null ? base
                : new ConstructionOrder(nearest.getX(), nearest.getY(), nearest.getZ(), descendingY);
    }

    private void offerBounds(SourceBounds bounds) {
        this.offer(bounds, new ColumnRectangle(bounds.minX >> 4, bounds.maxX >> 4,
                bounds.minZ >> 4, bounds.maxZ >> 4));
    }

    /** Each piece is monotone in both the original and rotated orders; columns remain lazy. */
    private void offerRotatedBounds(SourceBounds bounds) {
        int x = BlockPos.getX(this.order.startPosition()), y = BlockPos.getY(this.order.startPosition());
        int z = BlockPos.getZ(this.order.startPosition());
        int sectionMinY = (y >> 4) << 4, sectionMaxY = sectionMinY + SECTION_SIZE - 1;
        // Only the starting Y section can occur on both sides of the rotation. Isolate it so
        // skipSection also removes its unopened wrapped prefix without retaining skip history.
        this.offerClipped(bounds, MIN_PACKED_XZ, MIN_PACKED_Y, MIN_PACKED_XZ,
                MAX_PACKED_XZ, sectionMinY - 1, MAX_PACKED_XZ);
        this.offerClipped(bounds, MIN_PACKED_XZ, sectionMaxY + 1, MIN_PACKED_XZ,
                MAX_PACKED_XZ, MAX_PACKED_Y, MAX_PACKED_XZ);
        this.offerClipped(bounds, MIN_PACKED_XZ, sectionMinY, MIN_PACKED_XZ,
                MAX_PACKED_XZ, y - 1, MAX_PACKED_XZ);
        this.offerClipped(bounds, MIN_PACKED_XZ, y + 1, MIN_PACKED_XZ,
                MAX_PACKED_XZ, sectionMaxY, MAX_PACKED_XZ);
        this.offerClipped(bounds, MIN_PACKED_XZ, y, MIN_PACKED_XZ, MAX_PACKED_XZ, y, z - 1);
        this.offerClipped(bounds, MIN_PACKED_XZ, y, z + 1, MAX_PACKED_XZ, y, MAX_PACKED_XZ);
        int splitX = (z & 1) == 0 ? x : x + 1;
        this.offerClipped(bounds, MIN_PACKED_XZ, y, z, splitX - 1, y, z);
        this.offerClipped(bounds, splitX, y, z, MAX_PACKED_XZ, y, z);
    }

    private void offerClipped(SourceBounds bounds, int minX, int minY, int minZ,
                              int maxX, int maxY, int maxZ) {
        SourceBounds clipped = new SourceBounds(Math.max(bounds.minX, minX), Math.max(bounds.minY, minY),
                Math.max(bounds.minZ, minZ), Math.min(bounds.maxX, maxX), Math.min(bounds.maxY, maxY),
                Math.min(bounds.maxZ, maxZ));
        if (clipped.minX <= clipped.maxX && clipped.minY <= clipped.maxY && clipped.minZ <= clipped.maxZ) {
            this.offerBounds(clipped);
        }
    }

    @Override
    public PollResult poll(BlockPos.MutableBlockPos target) {
        return this.poll(target, null);
    }

    PollResult poll(BlockPos.MutableBlockPos target, PrinterBox currentWindow) {
        if (!this.prepareHead()) return PollResult.COMPLETE;
        long packed = this.heads.peek().cursor.packed();
        target.set(BlockPos.getX(packed), BlockPos.getY(packed), BlockPos.getZ(packed));
        this.lastPolled = packed;
        this.hasPolled = true;
        // This poll still consumes one work unit. Every X on an excluded Y/Z row is out of scope.
        boolean skipRow = currentWindow != null && (target.getY() < currentWindow.minY || target.getY() > currentWindow.maxY
                || target.getZ() < currentWindow.minZ || target.getZ() > currentWindow.maxZ);
        // Equal coordinates from overlapping boxes meet even when another source is not split yet.
        do {
            ColumnNode node = this.heads.remove();
            if (node.cursor.advance(skipRow)) this.heads.add(node);
        } while (this.prepareHead() && this.heads.peek().cursor.packed() == packed);
        return PollResult.AVAILABLE;
    }

    @Override
    public long peekDistanceSqr() {
        if (this.heads.isEmpty()) return Long.MAX_VALUE;
        // A rectangle's key is its actual first point, so peeking need not expand it.
        long packed = this.heads.peek().cursor.packed();
        long dx = BlockPos.getX(packed) - (long) this.region.centerX();
        long dy = BlockPos.getY(packed) - (long) this.region.centerY();
        long dz = BlockPos.getZ(packed) - (long) this.region.centerZ();
        return dx * dx + dy * dy + dz * dz;
    }

    @Override
    public boolean isComplete() { return this.heads.isEmpty(); }

    @Override public BlockPos peekPosition() {
        return this.heads.isEmpty() ? null : BlockPos.of(this.heads.peek().cursor.packed());
    }

    /** Skip the last returned storage section, retaining the other columns on the same layer. */
    void skipSection() {
        if (!this.hasPolled) return;
        int sectionX = BlockPos.getX(this.lastPolled) >> 4;
        int sectionY = BlockPos.getY(this.lastPolled) >> 4;
        int sectionZ = BlockPos.getZ(this.lastPolled) >> 4;
        List<ColumnNode> affected = new ArrayList<>();
        List<ColumnNode> extracted = new ArrayList<>();
        for (Iterator<ColumnNode> iterator = this.heads.iterator(); iterator.hasNext();) {
            ColumnNode node = iterator.next();
            if (!node.columns.contains(sectionX, sectionZ)) continue;
            if (node.columns.isColumn()) {
                if (node.cursor.y >> 4 != sectionY) continue;
                iterator.remove();
                affected.add(node);
            } else {
                // An overlapping box may start later in this section and still be unopened.
                ColumnNode column = this.create(node.bounds,
                        new ColumnRectangle(sectionX, sectionX, sectionZ, sectionZ));
                if (column == null || column.cursor.y >> 4 != sectionY) continue;
                iterator.remove();
                extracted.add(node);
                affected.add(column);
            }
        }
        for (ColumnNode node : extracted) {
            ColumnRectangle rectangle = node.columns;
            this.offer(node.bounds, new ColumnRectangle(rectangle.minX, sectionX - 1,
                    rectangle.minZ, rectangle.maxZ));
            this.offer(node.bounds, new ColumnRectangle(sectionX + 1, rectangle.maxX,
                    rectangle.minZ, rectangle.maxZ));
            this.offer(node.bounds, new ColumnRectangle(sectionX, sectionX,
                    rectangle.minZ, sectionZ - 1));
            this.offer(node.bounds, new ColumnRectangle(sectionX, sectionX,
                    sectionZ + 1, rectangle.maxZ));
        }
        for (ColumnNode node : affected) {
            if (node.cursor.skipSection(sectionY)) this.heads.add(node);
        }
    }

    @Override
    public void close() {
        this.heads.clear();
        this.hasPolled = false;
    }

    private boolean prepareHead() {
        while (!this.heads.isEmpty() && !this.heads.peek().columns.isColumn()) {
            ColumnNode node = this.heads.remove();
            ColumnRectangle rectangle = node.columns;
            int width = rectangle.maxX - rectangle.minX, depth = rectangle.maxZ - rectangle.minZ;
            if (width >= depth) {
                int middle = rectangle.minX + width / 2;
                this.offer(node.bounds, new ColumnRectangle(rectangle.minX, middle, rectangle.minZ, rectangle.maxZ));
                this.offer(node.bounds, new ColumnRectangle(middle + 1, rectangle.maxX, rectangle.minZ, rectangle.maxZ));
            } else {
                int middle = rectangle.minZ + depth / 2;
                this.offer(node.bounds, new ColumnRectangle(rectangle.minX, rectangle.maxX, rectangle.minZ, middle));
                this.offer(node.bounds, new ColumnRectangle(rectangle.minX, rectangle.maxX, middle + 1, rectangle.maxZ));
            }
        }
        return !this.heads.isEmpty();
    }

    private void offer(SourceBounds bounds, ColumnRectangle rectangle) {
        ColumnNode node = this.create(bounds, rectangle);
        if (node != null) this.heads.add(node);
    }

    private ColumnNode create(SourceBounds bounds, ColumnRectangle rectangle) {
        if (rectangle.minX > rectangle.maxX || rectangle.minZ > rectangle.maxZ) return null;
        GeometryCursor cursor = new GeometryCursor(bounds, rectangle, this.region, this.order.descendingY());
        return cursor.hasPosition ? new ColumnNode(bounds, rectangle, cursor) : null;
    }

    private static long floorSqrt(long value) {
        long root = (long) Math.sqrt(value);
        // Bands are at most Integer.MAX_VALUE; both corrected squares fit in a signed long.
        while ((root + 1) * (root + 1) <= value) root++;
        while (root * root > value) root--;
        return root;
    }

    private record SourceBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        static SourceBounds clip(PrinterBox box, ScanRegion region) {
            long band = region.maxDistanceBand();
            if (band < 0) return null;
            int minX = (int) Math.max(Math.max(box.minX, MIN_PACKED_XZ), region.centerX() - band);
            int maxX = (int) Math.min(Math.min(box.maxX, MAX_PACKED_XZ), region.centerX() + band);
            int minY = (int) Math.max(Math.max(box.minY, MIN_PACKED_Y), region.centerY() - band);
            int maxY = (int) Math.min(Math.min(box.maxY, MAX_PACKED_Y), region.centerY() + band);
            int minZ = (int) Math.max(Math.max(box.minZ, MIN_PACKED_XZ), region.centerZ() - band);
            int maxZ = (int) Math.min(Math.min(box.maxZ, MAX_PACKED_XZ), region.centerZ() + band);
            return minX <= maxX && minY <= maxY && minZ <= maxZ
                    ? new SourceBounds(minX, minY, minZ, maxX, maxY, maxZ) : null;
        }
    }

    private record ColumnRectangle(int minX, int maxX, int minZ, int maxZ) {
        boolean isColumn() { return this.minX == this.maxX && this.minZ == this.maxZ; }
        boolean contains(int x, int z) {
            return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
        }
    }

    private record ColumnNode(SourceBounds bounds, ColumnRectangle columns, GeometryCursor cursor) { }

    /** Every retained layer and row has a point; sphere tangencies skip empty spans arithmetically. */
    private static final class GeometryCursor {
        private final ScanRegion region;
        private final boolean descendingY;
        private final int minX, maxX, minY, maxY, minZ, maxZ;
        private final long maxDistanceSqr, minDxSqr;
        private int layerMinZ, layerMaxZ, rowMinX, rowMaxX;
        private int x, y, z;
        private boolean hasPosition;

        GeometryCursor(SourceBounds bounds, ColumnRectangle rectangle, ScanRegion region, boolean descendingY) {
            this.region = region;
            this.descendingY = descendingY;
            this.minX = Math.max(bounds.minX, rectangle.minX * SECTION_SIZE);
            this.maxX = Math.min(bounds.maxX, rectangle.maxX * SECTION_SIZE + SECTION_SIZE - 1);
            this.minZ = Math.max(bounds.minZ, rectangle.minZ * SECTION_SIZE);
            this.maxZ = Math.min(bounds.maxZ, rectangle.maxZ * SECTION_SIZE + SECTION_SIZE - 1);
            this.maxDistanceSqr = (long) region.maxDistanceBand() * region.maxDistanceBand();
            int nearestX = Math.max(this.minX, Math.min(this.maxX, region.centerX()));
            int nearestZ = Math.max(this.minZ, Math.min(this.maxZ, region.centerZ()));
            long dx = nearestX - (long) region.centerX(), dz = nearestZ - (long) region.centerZ();
            this.minDxSqr = dx * dx;
            long remaining = this.maxDistanceSqr - this.minDxSqr - dz * dz;
            long radius = remaining >= 0 ? floorSqrt(remaining) : -1;
            this.minY = (int) Math.max(bounds.minY, region.centerY() - radius);
            this.maxY = (int) Math.min(bounds.maxY, region.centerY() + radius);
            if (remaining >= 0 && this.minY <= this.maxY) {
                this.y = descendingY ? this.maxY : this.minY;
                this.selectLayer();
                this.hasPosition = true;
            }
        }

        long packed() { return BlockPos.asLong(this.x, this.y, this.z); }

        boolean overlapsRemaining(PrinterBox box) {
            int x1 = Math.max(this.minX, box.minX), x2 = Math.min(this.maxX, box.maxX);
            int y1 = Math.max(this.minY, box.minY), y2 = Math.min(this.maxY, box.maxY);
            int z1 = Math.max(this.minZ, box.minZ), z2 = Math.min(this.maxZ, box.maxZ);
            if (x1 > x2 || y1 > y2 || z1 > z2) return false;

            // Each lazy piece is monotone. Its suffix consists of later layers, later rows
            // on the current layer, and the unvisited part of the current serpentine row.
            int nextLayerMin = this.descendingY ? y1 : Math.max(y1, this.y + 1);
            int nextLayerMax = this.descendingY ? Math.min(y2, this.y - 1) : y2;
            if (this.intersectsSphere(x1, x2, nextLayerMin, nextLayerMax, z1, z2)) return true;
            if (this.y < y1 || this.y > y2) return false;
            if (this.intersectsSphere(x1, x2, this.y, this.y, Math.max(z1, this.z + 1), z2)) return true;
            if (this.z < z1 || this.z > z2) return false;
            if ((this.z & 1) == 0) x1 = Math.max(x1, this.x);
            else x2 = Math.min(x2, this.x);
            return this.intersectsSphere(x1, x2, this.y, this.y, this.z, this.z);
        }

        private boolean intersectsSphere(int x1, int x2, int y1, int y2, int z1, int z2) {
            if (x1 > x2 || y1 > y2 || z1 > z2) return false;
            long left = this.maxDistanceSqr - squaredDistanceTo(this.region.centerX(), x1, x2)
                    - squaredDistanceTo(this.region.centerY(), y1, y2);
            return squaredDistanceTo(this.region.centerZ(), z1, z2) <= left;
        }

        private static long squaredDistanceTo(int value, int min, int max) {
            long delta = value - (long) Math.clamp(value, min, max);
            return delta * delta;
        }

        boolean advance(boolean skipRow) {
            boolean reverse = (this.z & 1) != 0;
            if (!skipRow && this.x != (reverse ? this.rowMinX : this.rowMaxX)) {
                this.x += reverse ? -1 : 1;
            } else if (this.z < this.layerMaxZ) {
                this.z++;
                this.selectRow();
            } else {
                this.y += this.descendingY ? -1 : 1;
                if (this.y < this.minY || this.y > this.maxY) return this.hasPosition = false;
                this.selectLayer();
            }
            return true;
        }

        boolean skipSection(int sectionY) {
            this.y = this.descendingY ? sectionY * SECTION_SIZE - 1 : (sectionY + 1) * SECTION_SIZE;
            if (this.y < this.minY || this.y > this.maxY) return this.hasPosition = false;
            this.selectLayer();
            return true;
        }

        private void selectLayer() {
            long dy = this.y - (long) this.region.centerY();
            long radius = floorSqrt(this.maxDistanceSqr - dy * dy - this.minDxSqr);
            this.layerMinZ = (int) Math.max(this.minZ, this.region.centerZ() - radius);
            this.layerMaxZ = (int) Math.min(this.maxZ, this.region.centerZ() + radius);
            this.z = this.layerMinZ;
            this.selectRow();
        }

        private void selectRow() {
            long dy = this.y - (long) this.region.centerY(), dz = this.z - (long) this.region.centerZ();
            long radius = floorSqrt(this.maxDistanceSqr - dy * dy - dz * dz);
            this.rowMinX = (int) Math.max(this.minX, this.region.centerX() - radius);
            this.rowMaxX = (int) Math.min(this.maxX, this.region.centerX() + radius);
            this.x = (this.z & 1) == 0 ? this.rowMinX : this.rowMaxX;
        }
    }
}
