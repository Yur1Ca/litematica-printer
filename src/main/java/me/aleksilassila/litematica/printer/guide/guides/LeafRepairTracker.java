package me.aleksilassila.litematica.printer.guide.guides;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.function.Predicate;

/** Tracks attempted breaks, not optimistic local predictions. Client thread only. */
final class LeafRepairTracker {
    static final int CAPACITY = 4096;
    static final int MAX_ATTEMPTS = 3;
    static final long ATTEMPT_TIMEOUT = 100L;
    static final long RETRY_DELAY = 10L;
    static final long BACKOFF = 200L;
    static final long RETENTION = 1200L;

    enum Phase { QUEUED, STARTED, CONFIRMED_REMOVAL, COOLDOWN }

    static final class Ticket {
        final BlockPos pos;
        final BlockState goal;
        final int count;
        Phase phase = Phase.QUEUED;
        long deadline;
        Ticket(BlockPos pos, BlockState goal, int count, long now) {
            this.pos = pos.immutable();
            this.goal = goal;
            this.count = count;
            this.deadline = now + ATTEMPT_TIMEOUT;
        }
    }

    private final LinkedHashMap<BlockPos, Ticket> entries = new LinkedHashMap<>(16, .75f, true);
    private long lastTick = Long.MIN_VALUE;

    private Object level, schematic;

    void clear() {
        entries.clear();
        lastTick = Long.MIN_VALUE;
        level = schematic = null;
    }

    boolean inLevel(Object world) { return level == world; }
    boolean inScope(Object world, Object plan) { return inLevel(world) && schematic == plan; }

    void switchScope(Object world, Object plan) {
        if (inScope(world, plan)) return;
        clear();
        level = world;
        schematic = plan;
    }

    private void clock(long now) {
        if (now < lastTick) entries.clear();
        lastTick = now;
    }

    private Ticket observe(BlockPos pos, BlockState goal, long now) {
        clock(now);
        Ticket t = entries.get(pos);
        if (t == null) return null;
        if (!t.goal.equals(goal) || now >= t.deadline && now - t.deadline >= RETENTION) {
            entries.remove(pos);
            return null;
        }
        if (now >= t.deadline && t.phase != Phase.COOLDOWN) {
            fail(t, now);
        }
        return t;
    }

    /** Count only successfully queued attempts; a duplicate admission does not consume a retry. */
    boolean request(BlockPos pos, BlockState goal, long now, boolean pending, Predicate<Ticket> enqueue) {
        Ticket previous = observe(pos, goal, now);
        if (pending || previous != null && (previous.phase != Phase.COOLDOWN || now < previous.deadline)) return false;
        int count = previous == null || previous.count >= MAX_ATTEMPTS ? 1 : previous.count + 1;
        Ticket ticket = new Ticket(pos, goal, count, now);
        if (!enqueue.test(ticket)) return false;
        entries.put(ticket.pos, ticket);
        while (entries.size() > CAPACITY) entries.remove(entries.keySet().iterator().next());
        return true;
    }

    boolean owns(Ticket t, long now) {
        clock(now);
        return entries.get(t.pos) == t && now < t.deadline
                && (t.phase == Phase.QUEUED || t.phase == Phase.STARTED);
    }

    void started(Ticket t, long now) {
        if (owns(t, now)) {
            t.phase = Phase.STARTED;
            t.deadline = now + ATTEMPT_TIMEOUT;
        }
    }

    /** Only an authoritative packet can confirm removal. A start callback cannot. */
    void serverUpdate(BlockPos pos, BlockState actual, long now) {
        clock(now);
        Ticket t = entries.get(pos);
        if (t == null) return;
        if (actual.getBlock() == t.goal.getBlock()
                && actual.getValue(LeavesBlock.PERSISTENT) == t.goal.getValue(LeavesBlock.PERSISTENT)) {
            entries.remove(pos);
        } else if (actual.isAir()) {
            if (t.phase == Phase.STARTED) {
                t.phase = Phase.CONFIRMED_REMOVAL;
                t.deadline = now + ATTEMPT_TIMEOUT;
            } else if (t.phase == Phase.QUEUED) {
                // An external removal arrived before our break began.
                entries.remove(pos);
            }
        } else if (actual.getBlock() != t.goal.getBlock()) {
            entries.remove(pos);
        } else if (t.phase == Phase.STARTED || t.phase == Phase.CONFIRMED_REMOVAL) {
            fail(t, now);
        }
    }

    /** Do not replant on client-predicted air while a requested break awaits confirmation. */
    boolean awaitsRemoval(BlockPos pos, BlockState goal, long now) {
        Ticket t = observe(pos, goal, now);
        return t != null && (t.phase == Phase.QUEUED || t.phase == Phase.STARTED);
    }

    void tick(long now, Predicate<BlockPos> breakPending) {
        clock(now);
        for (var it = entries.values().iterator(); it.hasNext();) {
            Ticket t = it.next();
            if (now >= t.deadline && now - t.deadline >= RETENTION) {
                it.remove();
            } else if ((t.phase == Phase.QUEUED || t.phase == Phase.STARTED)
                    && now >= t.deadline) {
                fail(t, now);
            } else if (t.phase == Phase.QUEUED && !breakPending.test(t.pos)) {
                fail(t, now);
            } else if (t.phase == Phase.CONFIRMED_REMOVAL && now >= t.deadline) {
                fail(t, now);
            }
        }
    }

    private static void fail(Ticket t, long now) {
        t.phase = Phase.COOLDOWN;
        t.deadline = now + (t.count >= MAX_ATTEMPTS ? BACKOFF : RETRY_DELAY);
    }

    int size() { return entries.size(); }
}
