package me.aleksilassila.litematica.printer.handler;

/** Counts cover the entire placement. Observed counts may include cached observations. */
public record SchematicProgress(long total, long observed, long correct, long cached) {
    public long unknown() {
        return total - observed;
    }

    public long remaining() {
        return total - correct;
    }

    public double fractionBuilt() {
        return total == 0 ? 1.0 : (double) correct / total;
    }

    // Round down when some blocks are unknown so the displayed lower bound stays valid.
    public int builtTenths() {
        if (correct == total) return 1000;
        double tenths = correct * 1000.0 / total;
        int rounded = unknown() > 0 ? (int) Math.floor(tenths) : (int) Math.round(tenths);
        // A nearly finished large placement can still have missing blocks.
        return Math.min(999, rounded);
    }

    public int remainingTenths() {
        return 1000 - builtTenths();
    }

    static final class Counter {
        private long total;
        private long observed;
        private long correct;
        private long cached;

        void update(Section section, int required, int matches) {
            if (matches < 0 && section.observed) {
                markCached(section);
                return;
            }
            // A schematic edit can change the number of required blocks between observations.
            int previous = Math.max(0, section.total);
            total += required - previous;
            section.total = required;
            if (matches < 0) return;
            observed += required - (section.observed ? previous : 0);
            section.observed = true;
            if (section.cached) {
                cached -= previous;
                section.cached = false;
            }
            correct += matches - section.correct;
            section.correct = matches;
        }

        void markCached(Section section) {
            if (section.observed && !section.cached) {
                section.cached = true;
                cached += section.total;
            }
        }

        SchematicProgress snapshot() {
            return new SchematicProgress(total, observed, correct, cached);
        }

        static final class Section {
            int total = -1;
            private int correct;
            private boolean observed;
            private boolean cached;
        }
    }
}
