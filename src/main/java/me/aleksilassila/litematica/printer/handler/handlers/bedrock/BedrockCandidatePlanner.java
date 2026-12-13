package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

public final class BedrockCandidatePlanner {
    private static final int REJECTED_PLAN_RETRY_TICKS = 20;
    private static final int MAX_REJECTED_PLANS = 1024;
    private static final int REJECTED_PRUNE_PER_TICK = 64;
    private final ScanEngine scanEngine;
    private final LitematicaAdapter litematica;
    private final BedrockCandidateBacklog<BedrockCandidatePlan> candidateBacklog = new BedrockCandidateBacklog<>();
    /** Avoid rebuilding the same unavailable piston layout on every scan pass. */
    private final Long2ObjectLinkedOpenHashMap<RejectedPlan> rejectedPlans = new Long2ObjectLinkedOpenHashMap<>();
    private long lastRejectedPruneTick = Long.MIN_VALUE;
    private PrinterBox sourceScope;
    private final Map<BlockPos, Long> retryUntil = new HashMap<>();
    private boolean sourceHasMore;
    private long deliveryGeneration;
    private long plannerTick;
    private final BedrockSourceEligibility eligibility = new BedrockSourceEligibility();
    private final BedrockScanMetrics metrics;

    public BedrockCandidatePlanner(ScanEngine scanEngine, LitematicaAdapter litematica) {
        this(scanEngine, litematica, new BedrockScanMetrics(RuntimeTiming.disabled()));
    }

    public BedrockCandidatePlanner(ScanEngine scanEngine, LitematicaAdapter litematica, BedrockScanMetrics metrics) {
        this.metrics = metrics;
        this.scanEngine = scanEngine;
        this.litematica = litematica;
    }

    /** Eligibility changes reopen the source. Layout retries only wake their own coordinates. */
    public boolean refreshEligibility(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null) return false;
        var whitelist = Configs.Bedrock.BEDROCK_WHITELIST.getStrings();
        if (!this.eligibility.initialized()) {
            this.eligibility.captureWhitelist(whitelist);
            this.eligibility.capture(player);
            return false;
        }
        // Finish a cooperatively paused pass before replacing its cursor. Otherwise ordinary
        // walking repeatedly rescans its prefix and starves positions at the edge of the range.
        boolean rulesChanged = !this.eligibility.matchesWhitelist(whitelist);
        if (this.sourceHasMore && !rulesChanged) return false;
        boolean contextChanged = rulesChanged || this.eligibility.changed(player, this.metrics);
        if (!contextChanged) return this.reofferRejectedPlans(level.getGameTime());
        if (rulesChanged) this.metrics.event(BEDROCK_RESET_RULES);
        this.metrics.count(BEDROCK_MEMO_CLEARED, this.rejectedPlans.size());
        this.rejectedPlans.clear();
        if (rulesChanged) this.eligibility.captureWhitelist(whitelist);
        this.eligibility.capture(player);
        // Owner reset preserves all other features' sessions and the world's dirty revision.
        this.scanEngine.resetOwner("bedrock");
        this.sourceHasMore = true;
        return true;
    }

    public Iterable<BlockPos> iterable(PrinterBox sourceBox, ClientLevel level, LocalPlayer player, int maxEffectiveExecutions,
                                       int scanGuardLimit, boolean discoverBeforeRestock) {
        long generation = ++this.deliveryGeneration;
        this.plannerTick++;
        this.sourceScope = sourceBox;
        this.candidateBacklog.setCapacity(Math.max(maxEffectiveExecutions * 2, 16));
        this.pruneCandidateBacklog(sourceBox, level);
        int selectionLimit = this.getCandidateSelectionLimit(maxEffectiveExecutions);
        List<BedrockCandidatePlan> candidates = this.getEligibleCandidates();
        ScanCandidateIterable discoveryGuard = null;
        if (this.candidateBacklog.remainingCapacity() > 0
                && BedrockCandidateConflictIndex.needsDiscovery(candidates, selectionLimit)
                && (discoverBeforeRestock || BedrockController.canScanForTargets())) {
            CandidateShard shard = this.collectCandidateShard(
                    sourceBox,
                    level,
                    player,
                    scanGuardLimit
            );
            this.sourceHasMore = shard.hasMoreSource();
            discoveryGuard = shard.sourceGuard();
            for (BedrockCandidatePlan candidate : shard.candidates()) {
                boolean added = this.candidateBacklog.offer(candidate.pos(), candidate);
                if (added) this.metrics.event(BEDROCK_BACKLOG_ADDED);
                else if (this.candidateBacklog.contains(candidate.pos())) this.metrics.event(BEDROCK_FILTER_CACHED);
                else this.metrics.event(BEDROCK_BACKLOG_FULL);
            }
            candidates = this.getEligibleCandidates();
        }

        // Refresh the bounded backlog before admission: dirty geometry and active reservations
        // must not reserve a local conflict slot ahead of an independent eligible plan.
        int backlog = this.candidateBacklog.size();
        List<BedrockCandidatePlan> liveCandidates = new ArrayList<>(candidates.size());
        for (BedrockCandidatePlan cachedCandidate : candidates) {
            BedrockCandidatePlan candidate = this.refreshModeledCandidate(
                    level,
                    cachedCandidate,
                    Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue()
            );
            if (candidate == null) {
                this.metrics.event(BEDROCK_DROP_LAYOUT);
                this.candidateBacklog.remove(cachedCandidate.pos());
                this.rememberRejection(cachedCandidate.pos(), level.getGameTime());
                continue;
            }
            this.candidateBacklog.offer(candidate.pos(), candidate);
            liveCandidates.add(candidate);
        }
        liveCandidates.sort(java.util.Comparator.comparing(BedrockCandidatePlan::pos,
                this.scanEngine.targetComparator("bedrock")));

        List<BlockPos> filtered = BedrockCandidateConflictIndex.select(level, liveCandidates, selectionLimit, this.metrics);
        ScanCandidateIterable guard = discoveryGuard;
        this.metrics.pass(backlog, candidates.size(), liveCandidates.size(), filtered.size(), this.sourceHasMore);
        return new BedrockCandidateBatch(filtered,
                () -> generation == this.deliveryGeneration && (guard == null || guard.isValid()), this.sourceHasMore, this.metrics);
    }

    public void recordSubmissionResult(BlockPos pos, boolean submitted) {
        if (submitted) {
            this.candidateBacklog.remove(pos);
            this.retryUntil.remove(pos);
        } else if (pos != null) {
            this.retryUntil.put(pos.immutable(), this.plannerTick + 1L);
        }
    }

    public void discard(BlockPos pos) {
        this.candidateBacklog.remove(pos);
        this.retryUntil.remove(pos);
    }

    public boolean hasPendingCandidates() {
        return !this.candidateBacklog.isEmpty();
    }

    public boolean hasPendingScanSource() {
        return this.sourceHasMore;
    }

    public int getPendingCandidateCount() {
        return this.candidateBacklog.size();
    }

    /** Candidate metadata only: the next real planner pass refreshes geometry and admission. */
    public BlockPos peekCandidate() {
        BlockPos next = null;
        var order = this.scanEngine.targetComparator("bedrock");
        for (BedrockCandidatePlan candidate : this.candidateBacklog.snapshot()) {
            BlockPos pos = candidate.pos();
            if (this.retryUntil.getOrDefault(pos, Long.MIN_VALUE) <= this.plannerTick + 1L
                    && (next == null || order.compare(pos, next) < 0)) next = pos;
        }
        return next;
    }

    public void reset() {
        this.deliveryGeneration++;
        this.candidateBacklog.clear();
        this.rejectedPlans.clear();
        this.lastRejectedPruneTick = Long.MIN_VALUE;
        this.sourceScope = null;
        this.retryUntil.clear();
        this.sourceHasMore = false;
        this.plannerTick = 0L;
        this.eligibility.reset();
    }

    private List<BedrockCandidatePlan> getEligibleCandidates() {
        List<BedrockCandidatePlan> candidates = new ArrayList<>();
        for (BedrockCandidatePlan candidate : this.candidateBacklog.snapshot()) {
            if (BedrockController.isPositionOnRetryCooldown(candidate.pos())) continue;
            if (this.retryUntil.getOrDefault(candidate.pos(), Long.MIN_VALUE) > this.plannerTick) continue;
            candidates.add(candidate);
        }
        return candidates;
    }

    private void pruneCandidateBacklog(PrinterBox sourceBox, ClientLevel level) {
        this.retainSupplyCandidates(sourceBox, level);
        this.retryUntil.keySet().removeIf(pos -> !this.candidateBacklog.contains(pos));
    }

    public void retainSupplyCandidates(PrinterBox sourceBox, ClientLevel level) {
        this.candidateBacklog.removeIf((pos, ignored) ->
                BedrockSourceEligibility.drop(sourceBox, level, pos, this.litematica, this.metrics));
    }

    private CandidateShard collectCandidateShard(
            PrinterBox sourceBox,
            ClientLevel level,
            LocalPlayer player,
            int scanGuardLimit
    ) {
        int scanLimit = this.getCandidateScanLimit(scanGuardLimit);
        Iterable<BlockPos> source = this.scanEngine.iterable(
                "bedrock",
                BedrockSourceEligibility.selectedSourceBoxes(sourceBox, this.litematica),
                level,
                null,
                player,
                scanLimit,
                ScanIntent.BEDROCK,
                pos -> true,
                pos -> this.acceptSource(level, pos)
        );
        Iterator<BlockPos> iterator = source.iterator();
        List<BedrockCandidatePlan> candidates = new ArrayList<>();
        boolean allowSide = Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue();
        int scanned = 0;
        int modeled = 0;
        boolean hasMoreSource = false;
        long modelingStart = System.nanoTime();
        long modelingBudgetNanos = ScanWorkSlice.configuredTimeLimitNanos();
        int room = this.candidateBacklog.remainingCapacity();

        while (scanned < scanLimit) {
            // A local retry may be the only delivery of this target. Leave it on the
            // source until there is room, including when this shard fills the backlog.
            if (candidates.size() >= room) {
                this.metrics.event(BEDROCK_BACKLOG_FULL);
                hasMoreSource = true;
                break;
            }
            // Always model at least one candidate so a very small budget cannot
            // deadlock progress. After that, yield cooperatively to the next tick.
            if (modeled > 0 && System.nanoTime() - modelingStart >= modelingBudgetNanos) {
                this.metrics.event(BEDROCK_MODEL_YIELD);
                hasMoreSource = true;
                break;
            }
            if (!iterator.hasNext()) {
                if (source instanceof ScanCandidateIterable scanSource
                        && scanSource.availability() == ScanAvailability.PAUSED) {
                    this.metrics.event(BEDROCK_SOURCE_PAUSED);
                    hasMoreSource = true;
                }
                break;
            }
            BlockPos pos = iterator.next();
            scanned++;
            modeled++;
            BedrockCandidatePlan candidate = this.buildModeledCandidate(level, pos, allowSide);
            if (candidate != null) {
                candidates.add(candidate);
            } else {
                this.rememberRejection(pos, level.getGameTime());
            }
        }

        if (scanned >= scanLimit) {
            this.metrics.event(BEDROCK_SOURCE_LIMIT);
            hasMoreSource = true;
        }
        if (!hasMoreSource) this.metrics.event(BEDROCK_SOURCE_COMPLETE);
        this.metrics.count(BEDROCK_SCANNED, scanned);
        this.metrics.count(BEDROCK_MODELED, modeled);
        return new CandidateShard(candidates, hasMoreSource,
                source instanceof ScanCandidateIterable scanSource ? scanSource : null);
    }

    private boolean acceptSource(ClientLevel level, BlockPos pos) {
        // Cooldown stays in admission so cached plans can wake without another scan.
        if (!BedrockSourceEligibility.passes(level, pos, this.litematica, this.metrics)) return false;
        if (this.candidateBacklog.contains(pos)) this.metrics.event(BEDROCK_FILTER_CACHED);
        else if (this.isRejectedAtCurrentRevision(pos, level.getGameTime())) this.metrics.event(BEDROCK_FILTER_REJECTED);
        else return true;
        return false;
    }

    private BedrockCandidatePlan buildModeledCandidate(ClientLevel level, BlockPos pos, boolean allowSide) {
        BedrockCandidatePlan candidate = BedrockCandidatePlan.build(level, pos.immutable(), this.scanEngine::dirtyVersion);
        if (candidate.layout() == null) {
            this.metrics.noLayout(false);
            return null;
        }
        if (candidate.layout().isHorizontal() && !allowSide) {
            this.metrics.noLayout(true);
            return null;
        }
        return candidate;
    }

    private BedrockCandidatePlan refreshModeledCandidate(
            ClientLevel level,
            BedrockCandidatePlan cached,
            boolean allowSide
    ) {
        if ((cached.layout().isHorizontal() && !allowSide)
                || !BedrockEnvironment.arePositionsInteractable(cached.structuralPositions())
                || !BedrockEnvironment.arePositionsInteractable(cached.powerReservationPositions())) {
            this.metrics.event(BEDROCK_REBUILD_REACH);
            return this.buildModeledCandidate(level, cached.pos(), allowSide);
        }
        var dirty = this.scanEngine.dirtySnapshotAfter(cached.planRevision(), cached.footprint());
        if (dirty.boxes().isEmpty()) {
            this.metrics.event(BEDROCK_PLAN_REUSED);
            return cached.refreshSchedulingPriority(level, dirty.version());
        }
        this.metrics.event(BEDROCK_REBUILD_DIRTY);
        return this.buildModeledCandidate(level, cached.pos(), allowSide);
    }

    private int getCandidateSelectionLimit(int maxEffectiveExecutions) {
        return Math.max(1, maxEffectiveExecutions);
    }

    private void rememberRejection(BlockPos pos, long gameTick) {
        this.rejectedPlans.putAndMoveToLast(pos.asLong(),
                new RejectedPlan(this.scanEngine.localChanges().revision(), gameTick + REJECTED_PLAN_RETRY_TICKS));
        if (this.rejectedPlans.size() > MAX_REJECTED_PLANS) this.rejectedPlans.removeFirst();
    }

    private boolean isRejectedAtCurrentRevision(BlockPos pos, long gameTick) {
        var rejected = this.rejectedPlans.getAndMoveToLast(pos.asLong());
        if (rejected == null) return false;
        if (!this.retryDue(pos, rejected, gameTick)) return true;
        this.rejectedPlans.remove(pos.asLong());
        return false;
    }

    private boolean retryDue(BlockPos pos, RejectedPlan rejected, long gameTick) {
        // Piston, torch, support, then its adjacent anchor: at most four face steps.
        var changes = this.scanEngine.localChanges();
        boolean changed = changes.changedWithin(rejected.revision(), pos, 4);
        if (!changed && gameTick < rejected.retryTick()) {
            if (changes.revision() != rejected.revision()) {
                this.metrics.event(BEDROCK_MEMO_RETAINED);
                this.rejectedPlans.put(pos.asLong(), new RejectedPlan(changes.revision(), rejected.retryTick()));
            }
            return false;
        }
        this.metrics.event(changed ? BEDROCK_MEMO_CHANGED : BEDROCK_MEMO_EXPIRED);
        return true;
    }

    private boolean reofferRejectedPlans(long gameTick) {
        if (this.lastRejectedPruneTick == gameTick || this.rejectedPlans.isEmpty()) return false;
        this.lastRejectedPruneTick = gameTick;
        boolean reoffered = false;
        int remaining = Math.min(REJECTED_PRUNE_PER_TICK, this.rejectedPlans.size());
        while (remaining-- > 0 && !this.rejectedPlans.isEmpty()) {
            long key = this.rejectedPlans.firstLongKey();
            RejectedPlan rejected = this.rejectedPlans.get(key);
            BlockPos pos = BlockPos.of(key);
            if (this.sourceScope != null && !this.sourceScope.contains(pos)
                    || !this.litematica.isWithinSelectionRange(pos)) {
                this.rejectedPlans.removeFirst();
            } else if (this.retryDue(pos, rejected, gameTick)) {
                this.rejectedPlans.removeFirst();
                this.scanEngine.reoffer("bedrock", pos);
                this.metrics.event(BEDROCK_RETRY_REOFFERED);
                reoffered = true;
            } else {
                // Rotate the finite memo so a valid prefix cannot hide expired later entries.
                this.rejectedPlans.getAndMoveToLast(key);
            }
        }
        return reoffered;
    }

    private int getCandidateScanLimit(int scanGuardLimit) {
        // Only the scan session can yield without losing its cursor.
        return scanGuardLimit > 0 ? scanGuardLimit : Integer.MAX_VALUE;
    }

    private record CandidateShard(List<BedrockCandidatePlan> candidates, boolean hasMoreSource,
                                  ScanCandidateIterable sourceGuard) {
    }

    private record RejectedPlan(long revision, long retryTick) { }
}
