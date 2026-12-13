package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import net.minecraft.core.BlockPos;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.BooleanSupplier;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.BEDROCK_DELIVERED;

/** A buffered selection remains valid only until the next planner generation or source invalidation. */
final class BedrockCandidateBatch implements ScanCandidateIterable {
    private final List<BlockPos> filtered;
    private final BooleanSupplier valid;
    private final boolean discoveryPending;
    private final BedrockScanMetrics metrics;
    private int remaining;

    BedrockCandidateBatch(List<BlockPos> filtered, BooleanSupplier valid, boolean discoveryPending, BedrockScanMetrics metrics) {
        this.filtered = filtered;
        this.valid = valid;
        this.discoveryPending = discoveryPending;
        this.metrics = metrics;
        this.remaining = filtered.size();
    }

    @Override public boolean isValid() { return this.valid.getAsBoolean(); }

    @Override public boolean isBuffered() { return true; }

    @Override public ScanAvailability availability() {
        if (!this.isValid()) return ScanAvailability.COMPLETE;
        if (this.remaining > 0) return ScanAvailability.READY;
        return this.discoveryPending ? ScanAvailability.PAUSED : ScanAvailability.COMPLETE;
    }

    @Override public Iterator<BlockPos> iterator() {
        this.remaining = this.filtered.size();
        Iterator<BlockPos> ready = this.filtered.iterator();
        return new Iterator<>() {
            @Override public boolean hasNext() { return isValid() && ready.hasNext(); }
            @Override public BlockPos next() {
                if (!this.hasNext()) throw new NoSuchElementException("bedrock candidate batch was exhausted or replaced");
                remaining--;
                var pos = ready.next();
                metrics.event(BEDROCK_DELIVERED);
                return pos;
            }
        };
    }
}
