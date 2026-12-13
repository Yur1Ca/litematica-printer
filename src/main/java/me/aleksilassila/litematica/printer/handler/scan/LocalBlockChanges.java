package me.aleksilassila.litematica.printer.handler.scan;

import net.minecraft.core.BlockPos;

/**
 * A bounded journal for short-lived layout checks. A section revision is too coarse
 * to distinguish several neighboring machines in the same section. No world reads.
 */
public final class LocalBlockChanges {
    private static final int CAPACITY = 512;
    private final long[] positions = new long[CAPACITY];
    private final boolean[] chunks = new boolean[CAPACITY];
    private long revision;
    private long floor;

    LocalBlockChanges() { }

    public long revision() { return this.revision; }

    void clear() { this.floor = ++this.revision; }

    void block(BlockPos pos) { this.record(pos.asLong(), false); }

    void chunk(int x, int z) { this.record(BlockPos.asLong(x << 4, 0, z << 4), true); }

    private void record(long position, boolean chunk) {
        int index = (int) (++this.revision % CAPACITY);
        this.positions[index] = position;
        this.chunks[index] = chunk;
    }

    /** Manhattan distance to a block or to the nearest column of a reloaded chunk. */
    public boolean changedWithin(long since, BlockPos center, int radius) {
        if (since < this.floor || since > this.revision || this.revision - since > CAPACITY) return true;
        for (long rev = this.revision; rev > since; rev--) {
            int index = (int) (rev % CAPACITY);
            long pos = this.positions[index];
            int dx = center.getX() - BlockPos.getX(pos);
            int dz = center.getZ() - BlockPos.getZ(pos);
            int distance = this.chunks[index]
                    ? distanceToChunk(dx) + distanceToChunk(dz)
                    : Math.abs(dx) + Math.abs(dz) + Math.abs(center.getY() - BlockPos.getY(pos));
            if (distance <= radius) return true;
        }
        return false;
    }

    private static int distanceToChunk(int offset) {
        return offset < 0 ? -offset : Math.max(0, offset - 15);
    }
}
