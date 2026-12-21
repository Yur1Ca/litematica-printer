package me.aleksilassila.litematica.printer.handler.scan;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Merges a finite retry snapshot with an already ordered, resumable candidate source. */
public final class StableCandidateMerge {
    private StableCandidateMerge() { }

    /** Recheck live state inside the current scope, where a retry can actually run. */
    public static List<BlockPos> collectRetries(Set<BlockPos> retries, Predicate<BlockPos> inScope,
                                                Predicate<BlockPos> stillTarget) {
        if (retries.isEmpty()) return List.of();
        var ready = new ArrayList<BlockPos>();
        var iterator = retries.iterator();
        while (iterator.hasNext()) {
            BlockPos pos = iterator.next();
            if (!inScope.test(pos)) continue;
            if (stillTarget.test(pos)) ready.add(pos);
            else iterator.remove();
        }
        return ready;
    }

    public static ScanCandidateIterable merge(Collection<BlockPos> retries, Iterable<BlockPos> source,
                                               Comparator<BlockPos> order) {
        return merge(retries, source, order, pos -> { });
    }

    public static ScanCandidateIterable merge(Collection<BlockPos> retries, Iterable<BlockPos> source,
                                               Comparator<BlockPos> order, Consumer<BlockPos> retainFresh) {
        // Preserve first-seen order for equal ranks. The same set excludes these
        // positions from the fresh stream for the entire lifetime of this snapshot.
        List<BlockPos> snapshot = new ArrayList<>(retries.size());
        var retryKeys = new LongOpenHashSet(retries.size());
        for (BlockPos pos : retries) {
            if (retryKeys.add(pos.asLong())) snapshot.add(pos.immutable());
        }
        snapshot.sort(order);
        return new ScanCandidateIterable() {
            private int remaining = snapshot.size();
            private boolean preparedFresh;
            private boolean exhausted;

            @Override public boolean isValid() {
                return !(source instanceof ScanCandidateIterable candidates) || candidates.isValid();
            }

            @Override public ScanAvailability availability() {
                if (!this.isValid()) return ScanAvailability.COMPLETE;
                if (this.remaining > 0 || this.preparedFresh) return ScanAvailability.READY;
                return source instanceof ScanCandidateIterable candidates ? candidates.availability()
                        : this.exhausted ? ScanAvailability.COMPLETE : ScanAvailability.READY;
            }

            @Override public boolean isBuffered() {
                return source instanceof ScanCandidateIterable candidates && candidates.isBuffered();
            }

            @Override public Iterator<BlockPos> iterator() {
                this.remaining = snapshot.size();
                this.preparedFresh = false;
                this.exhausted = false;
                return new Iterator<>() {
                    private Iterator<BlockPos> fresh;
                    private final LongOpenHashSet seenFresh = new LongOpenHashSet();
                    private int retryIndex;
                    private BlockPos nextFresh;
                    private boolean freshFinished;

                    @Override public boolean hasNext() {
                        if (!isValid()) {
                            this.nextFresh = null;
                            remaining = 0;
                            preparedFresh = false;
                            exhausted = true;
                            return false;
                        }
                        // Only one source candidate is retained. A PAUSED source must not be
                        // drained/restarted to sort it, and retries created now belong to next pass.
                        if (this.fresh == null) this.fresh = source.iterator();
                        while (this.nextFresh == null && !this.freshFinished) {
                            if (!this.fresh.hasNext()) {
                                this.freshFinished = true;
                                break;
                            }
                            BlockPos candidate = this.fresh.next();
                            long key = candidate.asLong();
                            if (!retryKeys.contains(key) && this.seenFresh.add(key)) {
                                this.nextFresh = candidate.immutable();
                                // Source cursors advance at lookahead. Preserve the offered cell
                                // in the owner's retry store if its action slice ends first.
                                retainFresh.accept(this.nextFresh);
                            }
                        }
                        preparedFresh = this.nextFresh != null;
                        exhausted = this.freshFinished;
                        return this.retryIndex < snapshot.size() || this.nextFresh != null;
                    }

                    @Override public BlockPos next() {
                        if (!this.hasNext()) throw new NoSuchElementException("stable candidate merge is exhausted");
                        if (this.retryIndex < snapshot.size()
                                && (this.nextFresh == null
                                    || order.compare(snapshot.get(this.retryIndex), this.nextFresh) <= 0)) {
                            remaining--;
                            return snapshot.get(this.retryIndex++);
                        }
                        BlockPos result = this.nextFresh;
                        this.nextFresh = null;
                        preparedFresh = false;
                        return result;
                    }
                };
            }
        };
    }
}
