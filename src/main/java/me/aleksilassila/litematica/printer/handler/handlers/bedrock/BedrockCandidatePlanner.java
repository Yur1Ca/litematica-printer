package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;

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
    private boolean rejectionRetryDue;
    private PrinterBox sourceScope;
    private final Map<BlockPos, Long> retryUntil = new HashMap<>();
    private boolean sourceHasMore;
    private long deliveryGeneration;
    private long plannerTick;
    private final BedrockSourceEligibility eligibility = new BedrockSourceEligibility();

    public BedrockCandidatePlanner(ScanEngine scanEngine, LitematicaAdapter litematica) {
        this.scanEngine = scanEngine;
        this.litematica = litematica;
    }

    /** Reopen only a completed bedrock source whose live eligibility or rejection deadline changed. */
    public boolean refreshEligibility(ClientLevel level, LocalPlayer player) {
        if (level == null || player == null) return false;
        this.pruneRejectedPlans(level.getGameTime());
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
        boolean contextChanged = rulesChanged || this.eligibility.changed(player);
        boolean retryDue = this.rejectionRetryDue;
        if (!contextChanged && !retryDue) return false;
        if (contextChanged) this.rejectedPlans.clear();
        this.rejectionRetryDue = false;
        if (rulesChanged) this.eligibility.captureWhitelist(whitelist);
        this.eligibility.capture(player);
        // A deadline must produce another source, not merely keep the outer coordinator busy.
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
        boolean backlogNeedsScanAdvance = this.candidateBacklog.remainingCapacity() == 0
                && this.sourceHasMore;
        if ((candidates.size() < selectionLimit || backlogNeedsScanAdvance)
                && (discoverBeforeRestock || backlogNeedsScanAdvance || BedrockController.canScanForTargets())) {
            CandidateShard shard = this.collectCandidateShard(
                    sourceBox,
                    level,
                    player,
                    scanGuardLimit
            );
            this.sourceHasMore = shard.hasMoreSource();
            discoveryGuard = shard.sourceGuard();
            for (BedrockCandidatePlan candidate : shard.candidates()) {
                this.candidateBacklog.offer(candidate.pos(), candidate);
            }
            candidates = this.getEligibleCandidates();
        }

        // Refresh the bounded backlog before admission: dirty geometry and active reservations
        // must not reserve a local conflict slot ahead of an independent eligible plan.
        List<BedrockCandidatePlan> liveCandidates = new ArrayList<>(candidates.size());
        for (BedrockCandidatePlan cachedCandidate : candidates) {
            BedrockCandidatePlan candidate = this.refreshModeledCandidate(
                    level,
                    cachedCandidate,
                    Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue()
            );
            if (candidate == null) {
                this.candidateBacklog.remove(cachedCandidate.pos());
                continue;
            }
            this.candidateBacklog.offer(candidate.pos(), candidate);
            liveCandidates.add(candidate);
        }
        liveCandidates.sort(java.util.Comparator.comparing(BedrockCandidatePlan::pos,
                this.scanEngine.targetComparator("bedrock")));

        selectionLimit = Math.min(liveCandidates.size(), selectionLimit);
        List<BedrockCandidatePlan> liveSelection = new ArrayList<>(selectionLimit);
        BedrockCandidateConflictIndex conflicts = new BedrockCandidateConflictIndex();
        for (BedrockCandidatePlan candidate : liveCandidates) {
            if (liveSelection.size() >= selectionLimit) {
                break;
            }
            // Admission probes mutate exposure/cooldown state, so run them once in stable
            // order, outside the comparator and before reserving this pass's local footprint.
            BedrockController.primeSubmissionPlan(candidate.pos(), candidate.layout(), candidate.placement(), candidate.slimePos());
            if (!BedrockController.canAccept(candidate.pos()) || this.hasActiveConflict(candidate)) {
                continue;
            }
            if (!conflicts.tryReserve(candidate)) {
                continue;
            }
            liveSelection.add(candidate);
        }

        List<BlockPos> filtered = new ArrayList<>(liveSelection.size() + 1);
        for (BedrockCandidatePlan candidate : liveSelection) {
            BedrockController.primeSubmissionPlan(candidate.pos(), candidate.layout(), candidate.placement(), candidate.slimePos());
            filtered.add(candidate.pos());
        }
        ScanCandidateIterable guard = discoveryGuard;
        boolean discoveryPending = this.sourceHasMore;
        return new ScanCandidateIterable() {
            private int remaining = filtered.size();

            @Override public boolean isValid() {
                return generation == deliveryGeneration && (guard == null || guard.isValid());
            }

            @Override public boolean isBuffered() { return true; }

            @Override public ScanAvailability availability() {
                if (!this.isValid()) return ScanAvailability.COMPLETE;
                if (this.remaining > 0) return ScanAvailability.READY;
                return discoveryPending ? ScanAvailability.PAUSED : ScanAvailability.COMPLETE;
            }

            @Override public Iterator<BlockPos> iterator() {
                this.remaining = filtered.size();
                Iterator<BlockPos> ready = filtered.iterator();
                return new Iterator<>() {
                    @Override public boolean hasNext() { return isValid() && ready.hasNext(); }
                    @Override public BlockPos next() {
                        if (!this.hasNext()) throw new java.util.NoSuchElementException("bedrock candidate batch was exhausted or replaced");
                        remaining--;
                        return ready.next();
                    }
                };
            }
        };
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
        this.rejectionRetryDue = false;
        this.sourceScope = null;
        this.retryUntil.clear();
        this.sourceHasMore = false;
        this.plannerTick = 0L;
        this.eligibility.reset();
    }

    private boolean hasActiveConflict(BedrockCandidatePlan candidate) {
        for (BlockPos pos : candidate.structuralPositions()) {
            if (BedrockController.isPositionReservedByOtherTarget(pos, null)) return true;
        }
        return candidate.placement() != null
                && BedrockController.isTorchPlacementReservedByOtherTarget(candidate.placement(), null);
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
        this.pruneRejectedPlans(level.getGameTime());
        this.retryUntil.keySet().removeIf(pos -> !this.candidateBacklog.contains(pos));
    }

    public void retainSupplyCandidates(PrinterBox sourceBox, ClientLevel level) {
        this.candidateBacklog.removeIf((pos, ignored) -> !sourceBox.contains(pos)
                || !this.litematica.isWithinSelectionRange(pos)
                || !BedrockTargetBlocks.isTargetBlock(level.getBlockState(pos)));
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
                this.selectedSourceBoxes(sourceBox),
                level,
                null,
                player,
                scanLimit,
                ScanIntent.BEDROCK,
                pos -> true,
                pos -> this.passesCheapFilters(level, pos)
                        && !this.candidateBacklog.contains(pos)
                        && !this.isRejectedAtCurrentRevision(pos, level.getGameTime())
        );
        Iterator<BlockPos> iterator = source.iterator();
        List<BedrockCandidatePlan> candidates = new ArrayList<>();
        boolean allowSide = Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue();
        int scanned = 0;
        int modeled = 0;
        boolean hasMoreSource = false;
        long modelingStart = System.nanoTime();
        long modelingBudgetNanos = ScanWorkSlice.configuredTimeLimitNanos();

        while (scanned < scanLimit) {
            // Always model at least one candidate so a very small budget cannot
            // deadlock progress. After that, yield cooperatively to the next tick.
            if (modeled > 0 && System.nanoTime() - modelingStart >= modelingBudgetNanos) {
                hasMoreSource = true;
                break;
            }
            if (!iterator.hasNext()) {
                if (source instanceof ScanCandidateIterable scanSource
                        && scanSource.availability() == ScanAvailability.PAUSED) {
                    hasMoreSource = true;
                }
                break;
            }
            BlockPos pos = iterator.next();
            scanned++;
            if (this.candidateBacklog.remainingCapacity() == 0) {
                continue;
            }
            modeled++;
            BedrockCandidatePlan candidate = this.buildModeledCandidate(level, pos, allowSide);
            if (candidate != null) {
                candidates.add(candidate);
            } else {
                this.rejectedPlans.putAndMoveToLast(pos.asLong(),
                        new RejectedPlan(this.scanEngine.dirtyVersion(), level.getGameTime() + REJECTED_PLAN_RETRY_TICKS));
                if (this.rejectedPlans.size() > MAX_REJECTED_PLANS) this.rejectedPlans.removeFirst();
            }
        }

        if (scanned >= scanLimit) {
            hasMoreSource = true;
        }
        return new CandidateShard(candidates, hasMoreSource,
                source instanceof ScanCandidateIterable scanSource ? scanSource : null);
    }

    /** Clip discovery to the same selection checked live below, before traversing its volume. */
    private List<PrinterBox> selectedSourceBoxes(PrinterBox interactionBox) {
        List<PrinterBox> selected = new ArrayList<>();
        for (PrinterBox box : this.litematica.createSelectionBoxes()) {
            int minX = Math.max(box.minX, interactionBox.minX);
            int minY = Math.max(box.minY, interactionBox.minY);
            int minZ = Math.max(box.minZ, interactionBox.minZ);
            int maxX = Math.min(box.maxX, interactionBox.maxX);
            int maxY = Math.min(box.maxY, interactionBox.maxY);
            int maxZ = Math.min(box.maxZ, interactionBox.maxZ);
            if (minX <= maxX && minY <= maxY && minZ <= maxZ) {
                selected.add(new PrinterBox(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        return selected;
    }

    private boolean passesCheapFilters(ClientLevel level, BlockPos pos) {
        // Leave cooldown to admission so the backlog can wake without another world scan.
        return pos != null && BedrockEnvironment.canInteract(pos)
                && this.litematica.isWithinSelectionRange(pos)
                && BedrockTargetBlocks.isTargetBlock(level.getBlockState(pos));
    }

    private BedrockCandidatePlan buildModeledCandidate(ClientLevel level, BlockPos pos, boolean allowSide) {
        BedrockCandidatePlan candidate = BedrockCandidatePlan.build(level, pos.immutable(), this.scanEngine::dirtyVersion);
        if (candidate.layout() == null) {
            return null;
        }
        if (candidate.layout().isHorizontal() && !allowSide) {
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
            return this.buildModeledCandidate(level, cached.pos(), allowSide);
        }
        var dirty = this.scanEngine.dirtySnapshotAfter(cached.planRevision(), cached.footprint());
        if (dirty.boxes().isEmpty()) {
            return cached.refreshSchedulingPriority(level, dirty.version());
        }
        return this.buildModeledCandidate(level, cached.pos(), allowSide);
    }

    private int getCandidateSelectionLimit(int maxEffectiveExecutions) {
        return Math.max(1, maxEffectiveExecutions);
    }

    private boolean isRejectedAtCurrentRevision(BlockPos pos, long gameTick) {
        var rejected = this.rejectedPlans.getAndMoveToLast(pos.asLong());
        // Movement and range settings do not dirty the world; range-dependent failures must expire.
        if (rejected != null && rejected.revision() == this.scanEngine.dirtyVersion()
                && gameTick < rejected.retryTick()) return true;
        this.rejectedPlans.remove(pos.asLong());
        return false;
    }

    private void pruneRejectedPlans(long gameTick) {
        if (this.lastRejectedPruneTick == gameTick) return;
        this.lastRejectedPruneTick = gameTick;
        long revision = this.scanEngine.dirtyVersion();
        int remaining = Math.min(REJECTED_PRUNE_PER_TICK, this.rejectedPlans.size());
        while (remaining-- > 0 && !this.rejectedPlans.isEmpty()) {
            long key = this.rejectedPlans.firstLongKey();
            RejectedPlan rejected = this.rejectedPlans.get(key);
            BlockPos pos = BlockPos.of(key);
            boolean due = rejected.revision() != revision || rejected.retryTick() <= gameTick;
            if (due || this.sourceScope != null && !this.sourceScope.contains(pos)
                    || !this.litematica.isWithinSelectionRange(pos)) {
                this.rejectedPlans.removeFirst();
                this.rejectionRetryDue |= due;
            } else {
                // Rotate the finite memo so a valid prefix cannot hide expired later entries.
                this.rejectedPlans.getAndMoveToLast(key);
            }
        }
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
