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
        double tenths = total == 0 ? 1000 : correct * 1000.0 / total;
        return unknown() > 0 ? (int) Math.floor(tenths) : (int) Math.round(tenths);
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
            if (section.total < 0) {
                total += required;
                section.total = required;
            }
            if (matches < 0) {
                markCached(section);
                return;
            }
            if (!section.observed) {
                observed += section.total;
                section.observed = true;
            }
            if (section.cached) {
                cached -= section.total;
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
