package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;

/** Owns residue positions and late-update watches; the placer owns actual mining attempts. */
final class BedrockCleanupCoordinator {
    private static final int CLEANUP_WATCH_TICKS = 40;
    private final Minecraft client;
    private final RuntimeTiming timing;
    private final BooleanSupplier mutationsDeferred;
    private final BedrockPlacer placer;
    private final BedrockCleanupQueue queue = new BedrockCleanupQueue();
    private final Set<BlockPos> blocked = new LinkedHashSet<>();
    private final Set<BlockPos> previousBlockers = new LinkedHashSet<>();
    private final Map<BlockPos, Long> recentAuthoritativeCleanup = new HashMap<>();
    private final NavigableMap<Long, Set<BlockPos>> watchDeadlines = new TreeMap<>();
    private final Map<BlockPos, CleanupCycle> cycles = new HashMap<>();
    private final Map<BlockPos, Set<BlockPos>> positionOwners = new HashMap<>();

    BedrockCleanupCoordinator(Minecraft client, BooleanSupplier mutationsDeferred, BedrockPlacer placer) {
        this(client, mutationsDeferred, placer, RuntimeTiming.disabled());
    }

    BedrockCleanupCoordinator(Minecraft client, BooleanSupplier mutationsDeferred, BedrockPlacer placer,
                              RuntimeTiming timing) {
        this.client = client;
        this.timing = timing;
        this.mutationsDeferred = mutationsDeferred;
        this.placer = placer;
    }

    void reset() {
        this.queue.clear();
        this.blocked.clear();
        this.previousBlockers.clear();
        this.recentAuthoritativeCleanup.clear();
        this.watchDeadlines.clear();
        this.cycles.clear();
        this.positionOwners.clear();
    }

    void beginTick() {
        // The first recovery pass runs before this tick's scanner can report conflicts.
        this.previousBlockers.clear();
        this.previousBlockers.addAll(this.blocked);
        this.blocked.clear();
        long now = this.currentTick();
        while (!this.watchDeadlines.isEmpty() && this.watchDeadlines.firstKey() < now) {
            var expired = this.watchDeadlines.pollFirstEntry();
            for (BlockPos pos : expired.getValue()) {
                this.recentAuthoritativeCleanup.remove(pos);
                this.releasePositionIfUnowned(pos);
            }
        }
    }

    boolean isEmpty() {
        return this.queue.isEmpty();
    }

    int size() {
        return this.queue.size();
    }

    boolean contains(BlockPos pos) {
        return this.queue.contains(pos);
    }

    void add(BlockPos pos, boolean predictRemoval) {
        if (pos == null) {
            return;
        }
        if (!predictRemoval) this.watch(pos);
        ClientLevel level = this.client.level;
        if (level == null) return;
        // An unloaded client chunk returns AIR without acknowledging any server removal.
        // Retain the owned footprint until it can be observed in a loaded chunk again.
        if (BedrockEnvironment.isChunkLoaded(level, pos)
                && !BedrockTargetBlocks.isCleanupResidue(level.getBlockState(pos))) {
            this.remove(pos);
            return;
        }
        this.queue.add(pos.immutable());
    }

    /** Retain late-update ownership without crossing an inventory or interaction boundary. */
    void enqueueAuthoritative(BlockPos pos) {
        if (pos == null) return;
        this.add(pos, false);
    }

    /** Ownership survives dispatch and is independent of construction capacity. */
    void enqueueCycle(BlockPos owner, Set<BlockPos> positions, boolean horizontal) {
        if (owner == null || positions == null || positions.isEmpty()) return;
        BlockPos stableOwner = owner.immutable();
        for (BlockPos pos : positions) {
            if (pos == null) continue;
            this.enqueueAuthoritative(pos);
            if (!this.queue.contains(pos) && !this.recentAuthoritativeCleanup.containsKey(pos)) continue;
            var cycle = this.cycles.computeIfAbsent(stableOwner, ignored -> new CleanupCycle());
            cycle.horizontal |= horizontal;
            BlockPos stablePos = pos.immutable();
            cycle.positions.add(stablePos);
            this.positionOwners.computeIfAbsent(stablePos, ignored -> new LinkedHashSet<>()).add(stableOwner);
        }
    }

    /** A successfully admitted machine owns future updates for its reused positions. */
    void transferOwnership(Set<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) return;
        for (BlockPos pos : positions) {
            if (pos == null || this.placer.isCleanupPendingAt(pos)) continue;
            this.unwatch(pos);
            this.remove(pos);
        }
    }

    int reachableCycleCount() {
        return this.load(0, 0).total();
    }

    int verticalCycleCount() {
        return this.load(0, 0).vertical();
    }

    boolean hasReachableCycle(BlockPos owner) {
        var cycle = this.cycles.get(owner);
        return cycle != null && this.isReachableCycle(cycle);
    }

    boolean isCycleClear(BlockPos owner) {
        var cycle = this.cycles.get(owner);
        return cycle == null || this.client.level != null && cycle.positions.stream().allMatch(pos ->
                BedrockEnvironment.isChunkLoaded(this.client.level, pos)
                        && !BedrockTargetBlocks.isCleanupResidue(this.client.level.getBlockState(pos))
                        && !this.placer.isCleanupPendingAt(pos));
    }

    private boolean isReachableCycle(CleanupCycle cycle) {
        return this.client.level != null && this.client.player != null && cycle.positions.stream().anyMatch(pos ->
                this.queue.contains(pos) && BedrockEnvironment.canInteract(pos) && this.isReachableResidue(pos));
    }

    record Load(int total, int vertical, int overlap) {
        int occupied() { return total - overlap; }
        int usedOverlap(int active, int cap) { return Math.min(overlap, Math.max(0, active + total - cap)); }
    }

    Load load(int cap, int interval) {
        if (this.client.level == null || this.client.player == null || this.queue.isEmpty()) return new Load(0, 0, 0);
        Set<BlockPos> reachable = new LinkedHashSet<>();
        for (BlockPos pos : this.queue.nearby(this.client)) {
            Set<BlockPos> owners = this.positionOwners.get(pos);
            if (owners == null || !this.isReachableResidue(pos)) continue;
            reachable.addAll(owners);
        }
        int vertical = 0;
        int overlap = 0;
        int limit = BedrockSchedulingPolicy.overlapLimit(cap, interval);
        for (BlockPos owner : reachable) {
            CleanupCycle cycle = this.cycles.get(owner);
            if (cycle.horizontal) continue;
            vertical++;
            if (overlap < limit && this.awaitingClear(cycle)) overlap++;
        }
        return new Load(reachable.size(), vertical, overlap);
    }

    private boolean awaitingClear(CleanupCycle cycle) {
        for (BlockPos pos : cycle.positions) {
            if (this.queue.contains(pos) && !this.placer.awaitingCleanupClear(pos)) return false;
        }
        return true;
    }

    // Only defer definite conflicts. A queued piston or support may still be reusable.
    BlockPos pendingPlanConflict(BedrockCandidatePlan plan, BedrockTorchPlacement placement, boolean checkPower) {
        if (this.client.level == null || placement == null) return null;
        BlockPos blocker = this.firstPending(plan.structuralPositions(), plan.pos());
        if (blocker != null) return blocker;
        if (this.awaitingCleanupAt(placement.getSupportPos())) return placement.getSupportPos();
        if (this.awaitingCleanupAt(placement.getTorchPos())) return placement.getTorchPos();
        return checkPower ? this.pendingPowerConflict(plan.layout().getPistonPos(), placement.getTorchPos()) : null;
    }

    private BlockPos firstPending(Iterable<BlockPos> positions, BlockPos target) {
        for (BlockPos pos : positions) {
            if (!target.equals(pos) && this.awaitingCleanupAt(pos)) return pos;
        }
        return null;
    }

    private boolean awaitingCleanupAt(BlockPos pos) {
        return this.placer.isCleanupPendingAt(pos)
                || this.contains(pos) && !BedrockEnvironment.isChunkLoaded(this.client.level, pos);
    }

    BlockPos pendingTargetConflict(BedrockTarget candidate, BedrockTargetRegistry targets, boolean checkPower) {
        if (this.client.level == null) {
            return null;
        }
        for (BlockPos pos : candidate.getStaticMachinePositions()) {
            if (pos.equals(candidate.getBedrockPos())) {
                continue;
            }
            if (this.awaitingCleanupAt(pos)) {
                return pos;
            }
            var state = this.client.level.getBlockState(pos);
            if (state.isAir() || (!BedrockTargetBlocks.isCleanupResidue(state) && !targets.isReserved(pos))) {
                this.remove(pos);
                continue;
            }
            if (candidate.canReusePendingCleanupPosition(pos, state)
                    || targets.canReuseBlockingPosition(candidate, pos, state)) {
                continue;
            }
            if (this.contains(pos) || BedrockTargetBlocks.isCleanupResidue(state)) {
                if (!this.contains(pos) && !targets.isReserved(pos)) {
                    this.add(pos, false);
                }
                return pos;
            }
        }
        return checkPower ? this.pendingPowerConflict(candidate) : null;
    }

    /** Retired machines are no longer in the registry's two-way power conflict check. */
    BlockPos pendingPowerConflict(BedrockTarget candidate) {
        return this.pendingPowerConflict(candidate.getPistonPos(), candidate.getTorchPos());
    }

    private BlockPos pendingPowerConflict(BlockPos piston, BlockPos torch) {
        if (this.queue.isEmpty() || this.client.level == null) return null;
        for (BlockPos pos : BedrockEnvironment.getTorchInfluencePositions(piston)) {
            if (this.queue.contains(pos) && this.placer.isCleanupPendingAt(pos)
                    && BedrockEnvironment.isRedstoneTorchAt(this.client.level, pos)) return pos;
        }
        if (torch == null) return null;
        // The torch influence offsets are symmetric around the piston.
        for (BlockPos pos : BedrockEnvironment.getTorchInfluencePositions(torch)) {
            if (this.queue.contains(pos) && this.placer.isCleanupPendingAt(pos)
                    && this.client.level.getBlockState(pos).is(Blocks.PISTON)) return pos;
        }
        return null;
    }

    private boolean isReachableResidue(BlockPos pos) {
        return !this.placer.isCleanupRetryPausedAt(pos)
                && BedrockEnvironment.isChunkLoaded(this.client.level, pos)
                && BedrockTargetBlocks.isCleanupResidue(this.client.level.getBlockState(pos));
    }

    private static final class CleanupCycle {
        private final Set<BlockPos> positions = new LinkedHashSet<>();
        private boolean horizontal;
    }

    /** A position can release its old cycles only after both work and late-update ownership end. */
    private void releasePositionIfUnowned(BlockPos pos) {
        if (this.queue.contains(pos) || this.recentAuthoritativeCleanup.containsKey(pos)) return;
        Set<BlockPos> owners = this.positionOwners.remove(pos);
        if (owners == null) return;
        for (BlockPos owner : owners) {
            CleanupCycle cycle = this.cycles.get(owner);
            cycle.positions.remove(pos);
            if (cycle.positions.isEmpty()) this.cycles.remove(owner);
        }
    }

    /** Clear current work without forgetting placements already in flight during the watch window. */
    void remove(BlockPos pos) {
        this.queue.remove(pos);
        this.blocked.remove(pos);
        this.previousBlockers.remove(pos);
        this.releasePositionIfUnowned(pos);
    }

    void markBlocked(BlockPos pos) {
        if (pos != null) {
            this.blocked.add(pos);
        }
    }

    void process(Predicate<BlockPos> reserved, int limit) {
        if (this.queue.isEmpty() || limit <= 0 || this.mutationsDeferred.getAsBoolean()) {
            return;
        }
        ClientLevel level = this.client.level;
        if (level == null) return;
        var candidates = new ArrayList<CleanupCandidate>();
        for (BlockPos pos : this.queue.nearby(this.client)) {
            if (!BedrockEnvironment.isChunkLoaded(level, pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || !BedrockTargetBlocks.isCleanupResidue(state)) {
                this.remove(pos);
                continue;
            }
            if (reserved.test(pos)) {
                this.markBlocked(pos);
                continue;
            }
            candidates.add(new CleanupCandidate(pos, this.priority(pos, state), this.queue.order(pos)));
        }
        candidates.sort(Comparator.comparingInt(CleanupCandidate::priority).thenComparingLong(CleanupCandidate::order));
        this.placer.breakCleanupBlocks(candidates.stream().map(CleanupCandidate::pos).toList(), limit);
    }

    private record CleanupCandidate(BlockPos pos, int priority, long order) { }

    int samplePressure(ClientLevel level, Predicate<BlockPos> reserved) {
        int pressure = 0;
        if (level == null) return 0;
        for (BlockPos pos : this.queue.nearby(this.client)) {
            if (!BedrockEnvironment.isChunkLoaded(level, pos) || reserved.test(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || !BedrockTargetBlocks.isCleanupResidue(state)) {
                this.remove(pos);
                continue;
            }
            if (!this.placer.isCleanupRetryPausedAt(pos)) {
                pressure += pressureWeight(state);
            }
        }
        return pressure;
    }

    void onServerBlockUpdate(BlockPos pos) {
        Long deadline = pos == null ? null : this.recentAuthoritativeCleanup.get(pos);
        if (deadline == null && !this.queue.contains(pos)) {
            return;
        }
        ClientLevel level = this.client.level;
        if (level == null) {
            return;
        }
        // An update can arrive before beginTick has pruned expired watches.
        if (deadline != null && deadline < this.currentTick()) {
            this.unwatch(pos);
            this.releasePositionIfUnowned(pos);
            if (!this.queue.contains(pos)) return;
        }
        if (!BedrockEnvironment.isChunkLoaded(level, pos)) return;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !BedrockTargetBlocks.isCleanupResidue(state)) {
            this.remove(pos);
            return;
        }
        if (this.timing.enabled() && !this.queue.contains(pos)) {
            this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_CLEANUP_REQUEUED, 1);
        }
        this.queue.add(pos.immutable());
    }

    private void watch(BlockPos pos) {
        long now = this.currentTick();
        if (now == Long.MIN_VALUE) return;
        this.unwatch(pos);
        BlockPos stable = pos.immutable();
        long deadline = now + CLEANUP_WATCH_TICKS;
        this.recentAuthoritativeCleanup.put(stable, deadline);
        this.watchDeadlines.computeIfAbsent(deadline, ignored -> new LinkedHashSet<>()).add(stable);
    }

    private void unwatch(BlockPos pos) {
        Long deadline = this.recentAuthoritativeCleanup.remove(pos);
        if (deadline == null) return;
        Set<BlockPos> bucket = this.watchDeadlines.get(deadline);
        bucket.remove(pos);
        if (bucket.isEmpty()) this.watchDeadlines.remove(deadline);
    }

    private long currentTick() {
        return this.client.level == null ? Long.MIN_VALUE : this.client.level.getGameTime();
    }

    int schedulingPenalty(BlockState state) {
        if (state.is(Blocks.MOVING_PISTON)) {
            return 100;
        }
        if (state.is(Blocks.SLIME_BLOCK)) {
            return 80;
        }
        if (state.is(Blocks.PISTON_HEAD) || state.is(Blocks.PISTON)) {
            return 70;
        }
        if (state.is(Blocks.REDSTONE_TORCH) || state.is(Blocks.REDSTONE_WALL_TORCH)) {
            return 55;
        }
        return 40;
    }

    private int priority(BlockPos pos, BlockState state) {
        int priority = this.blocked.contains(pos) || this.previousBlockers.contains(pos) ? -10 : 0;
        if (state.is(Blocks.REDSTONE_TORCH) || state.is(Blocks.REDSTONE_WALL_TORCH)) {
            return priority;
        }
        if (state.is(Blocks.PISTON_HEAD) || state.is(Blocks.PISTON)) {
            return priority + 1;
        }
        if (state.is(Blocks.MOVING_PISTON)) {
            return priority + 2;
        }
        if (state.is(Blocks.SLIME_BLOCK)) {
            return priority + 3;
        }
        return priority + 4;
    }

    private static int pressureWeight(BlockState state) {
        return state.is(Blocks.MOVING_PISTON) || state.is(Blocks.SLIME_BLOCK) ? 2 : 1;
    }
}
