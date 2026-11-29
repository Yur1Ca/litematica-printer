package me.aleksilassila.litematica.printer.handler.handlers.print;

import fi.dy.masa.litematica.world.WorldSchematic;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanAvailability;
import me.aleksilassila.litematica.printer.handler.scan.ScanCandidateIterable;
import me.aleksilassila.litematica.printer.handler.scan.BufferedPositionIterator;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.function.Predicate;

public final class SortedSchematicTargetQueue implements ScanCandidateIterable {
    // One horizontal square covered by a 64-block interaction radius, produced incrementally.
    private static final int MAX_SORT_BUFFER = 128 * 128;
    private final ScanEngine scanEngine;
    private final Supplier<Item> held;
    private final Function<BlockPos, Item> batchMaterial;
    private final BooleanSupplier stableGroups;
    private final Supplier<Item> reservedHand;
    private final Supplier<Set<Item>> carriedMaterials;
    private MovingPrintWindow movement;
    private final Set<Item> missingGroups = new HashSet<>();
    private Item activeGroup;
    private boolean collectingPlan, planSealed;
    private final Long2ObjectOpenHashMap<Item> materials = new Long2ObjectOpenHashMap<>();
    private final Reference2LongOpenHashMap<Item> materialArrivals = new Reference2LongOpenHashMap<>();
    private long arrivalRevision;
    private BlockPos earliestNewBarrier;
    private BlockPos deliveredPos;
    private Item deliveredMaterial;
    private Collection<BlockPos> retryFences = List.of();
    private BufferedPositionIterator preview;
    private long previewGeneration;
    private final Long2ObjectLinkedOpenHashMap<BlockPos> queue = new Long2ObjectLinkedOpenHashMap<>();
    private boolean insertionOrdered = true;
    private List<PrinterBox> boxes = List.of();
    private boolean hasMoreSource;
    private ScanCandidateIterable sourceGuard;
    private long generation;
    private long lastFillTick = Long.MIN_VALUE;
    private long lastDirtyVersion = Long.MIN_VALUE;
    private long lastPrintSourceRevision = Long.MIN_VALUE;

    public SortedSchematicTargetQueue(ScanEngine scanEngine) {
        this(scanEngine, null, null);
    }

    public SortedSchematicTargetQueue(ScanEngine scanEngine, Supplier<Item> held, Function<BlockPos, Item> batchMaterial) {
        this(scanEngine, held, batchMaterial, () -> false, () -> null);
    }

    public SortedSchematicTargetQueue(ScanEngine scanEngine, Supplier<Item> held, Function<BlockPos, Item> batchMaterial,
                                      BooleanSupplier stableGroups, Supplier<Item> reservedHand) {
        this(scanEngine, held, batchMaterial, stableGroups, reservedHand, null);
    }

    public SortedSchematicTargetQueue(ScanEngine scanEngine, Supplier<Item> held, Function<BlockPos, Item> batchMaterial,
                                      BooleanSupplier stableGroups, Supplier<Item> reservedHand, Supplier<Set<Item>> carriedMaterials) {
        this.scanEngine = scanEngine;
        this.held = held;
        this.batchMaterial = batchMaterial;
        this.stableGroups = stableGroups;
        this.reservedHand = reservedHand;
        this.carriedMaterials = carriedMaterials;
    }

    void useRetryFences(Collection<BlockPos> fences) {
        this.retryFences = fences;
    }

    void updateMovement(MovingPrintWindow movement) {
        this.movement = movement;
    }

    boolean allowsLocalMaterials() {
        return this.isValid() && !this.collectingPlan && this.queue.size() == this.materials.size();
    }

    List<Item> upcomingOrdinaryMaterials(BiPredicate<BlockPos, Item> eligible) {
        if (this.movement == null || this.collectingPlan || this.batchMaterial == null || !this.isValid() || this.queue.isEmpty()) return List.of();
        var view = this.previewIterator();
        if (view instanceof MaterialBatchIterator batch) return batch.upcomingMaterials(this.movement, eligible);
        BlockPos pos = view.peek(p -> true);
        Item item = pos == null ? null : this.materials.get(pos.asLong());
        return item != null && Double.isFinite(this.movement.supplyOrder(pos)) && eligible.test(pos, item) ? List.of(item) : List.of();
    }

    public void clear() {
        this.movement = null;
        this.preview = null;
        this.queue.clear();
        this.materials.clear();
        this.insertionOrdered = true;
        this.invalidateViews();
        this.boxes = List.of();
        this.hasMoreSource = false;
        this.sourceGuard = null;
        this.lastFillTick = Long.MIN_VALUE;
        this.lastDirtyVersion = Long.MIN_VALUE;
        this.lastPrintSourceRevision = Long.MIN_VALUE;
    }

    public Iterable<BlockPos> iterable(List<PrinterBox> sourceBoxes, ClientLevel level, WorldSchematic schematic, LocalPlayer player, int scanGuardLimit) {
        return this.iterable(sourceBoxes, level, schematic, player, scanGuardLimit, true, pos -> true);
    }

    public Iterable<BlockPos> iterable(List<PrinterBox> sourceBoxes, ClientLevel level,
                                       WorldSchematic schematic, LocalPlayer player, int scanGuardLimit,
                                       boolean fillWhenBuffered, Predicate<BlockPos> candidateFilter) {
        if (!this.boxes.equals(sourceBoxes)) {
            // The source cursor already advanced past buffered entries. Moving the window
            // must retain its still-valid prefix instead of delaying it until a full follow-up.
            this.queue.values().removeIf(pos -> sourceBoxes.stream().noneMatch(box -> box.contains(pos)));
            this.materials.keySet().retainAll(this.queue.keySet());
            if (this.queue.size() <= 1) this.insertionOrdered = true;
            if (!this.boxes.isEmpty()) {
                this.invalidateViews();
                this.planSealed = true;
            }
            this.hasMoreSource = true;
            this.lastFillTick = Long.MIN_VALUE;
        }
        this.boxes = List.copyOf(sourceBoxes);
        if (this.collectingPlan && !this.stableGroups.getAsBoolean()) {
            this.collectingPlan = false;
            this.planSealed = true;
        }
        this.fill(sourceBoxes, level, schematic, player, scanGuardLimit, fillWhenBuffered, candidateFilter);
        return this.currentView();
    }

    private ScanCandidateIterable currentView() {
        long viewGeneration = this.generation;
        boolean collecting = this.collectingPlan;
        ScanCandidateIterable guard = this.sourceGuard;
        return new ScanCandidateIterable() {
            @Override public boolean isValid() {
                return viewGeneration == generation && collecting == collectingPlan && validGuard(guard);
            }
            @Override public boolean isChunkCurrent(BlockPos pos) {
                var current = guard == null ? sourceGuard : guard;
                return current == null || current.isChunkCurrent(pos);
            }
            @Override public ScanAvailability availability() {
                return this.isValid() ? SortedSchematicTargetQueue.this.availability() : ScanAvailability.COMPLETE;
            }
            @Override public boolean isBuffered() { return true; }
            @Override public BufferedPositionIterator iterator() {
                return SortedSchematicTargetQueue.this.iterator(this);
            }
        };
    }

    /** Captures already buffered work and its source guard without producing new candidates. */
    public ScanCandidateIterable bufferedPositions() { return this.currentView(); }

    /** Return a dropped delivery reference to its owner without discarding classification facts. */
    public void reoffer(String ownerKey, BlockPos pos) { this.scanEngine.reoffer(ownerKey, pos); }

    public boolean hasPendingWork() {
        return !this.queue.isEmpty() || this.hasMoreSource;
    }

    public int pendingTargetCount() { return this.queue.size(); }

    public Comparator<BlockPos> targetComparator() {
        return this.scanEngine.targetComparator("print_sorted");
    }

    @Override
    public boolean isValid() {
        return this.validGuard(this.sourceGuard);
    }

    private boolean validGuard(ScanCandidateIterable captured) {
        var guard = captured == null ? this.sourceGuard : captured;
        return guard == null || guard.isValid();
    }

    @Override
    public ScanAvailability availability() {
        if (!this.isValid()) return ScanAvailability.COMPLETE;
        if (this.collectingPlan) return ScanAvailability.PAUSED;
        if (!this.queue.isEmpty()) {
            return ScanAvailability.READY;
        }
        return this.hasMoreSource ? ScanAvailability.PAUSED : ScanAvailability.COMPLETE;
    }

    @Override
    public boolean isBuffered() {
        return true;
    }

    public void requeue(BlockPos pos) {
        if (pos == null || this.queue.containsKey(ScanEngine.key(pos))) return;
        this.preview = null;
        if (this.queue.isEmpty()) {
            if (!this.rememberMaterial(pos)) return;
            this.queue.put(ScanEngine.key(pos), pos.immutable());
            this.insertionOrdered = true;
        } else {
            this.append(pos.immutable(), this.targetComparator());
        }
    }

    public void remove(BlockPos pos) {
        if (pos != null) {
            this.removeEntry(pos);
        }
    }

    private Item removeEntry(BlockPos pos) {
        long key = pos.asLong();
        this.queue.remove(key);
        if (this.queue.size() <= 1) this.insertionOrdered = true;
        return this.materials.remove(key);
    }

    private void take(BlockPos pos) {
        this.deliveredPos = pos;
        this.deliveredMaterial = this.removeEntry(pos);
        this.activeGroup = this.deliveredMaterial;
    }

    void skipClaimed(Iterator<BlockPos> iterator) {
        Item group = this.activeGroup;
        iterator.next();
        this.activeGroup = group;
        this.discardDelivery();
    }

    void markMissing(Item[] items) {
        if (items != null && this.activeGroup != null) {
            for (Item item : items) if (item == this.activeGroup) this.missingGroups.add(item);
        }
    }

    void wakeMaterials(Predicate<Item[]> gained) {
        this.missingGroups.removeIf(item -> gained.test(new Item[]{item}));
    }

    void discardDelivery() {
        this.deliveredPos = null;
        this.deliveredMaterial = null;
    }

    private void invalidateViews() {
        this.discardDelivery();
        this.activeGroup = null;
        this.missingGroups.clear();
        this.collectingPlan = false;
        this.planSealed = false;
        this.materialArrivals.clear();
        this.earliestNewBarrier = null;
        this.generation++;
    }

    long arrivalRevision() { return this.arrivalRevision; }

    void noteBarrier(BlockPos pos) {
        if (this.batchMaterial == null) return;
        if (this.earliestNewBarrier == null || this.targetComparator().compare(pos, this.earliestNewBarrier) < 0) {
            this.earliestNewBarrier = pos;
        }
        this.preview = null;
    }

    BlockPos newBarrier() { return this.earliestNewBarrier; }
    void acknowledgeBarriers() { this.earliestNewBarrier = null; }

    boolean hasNewHeldMaterial(BlockPos head, long since) {
        if (head == null || this.held == null || this.arrivalRevision == since) return false;
        Item hand = this.stableGroups.getAsBoolean() && this.activeGroup != null ? this.activeGroup : this.held.get();
        return hand != null && !this.missingGroups.contains(hand) && this.materials.get(head.asLong()) != hand && this.materialArrivals.getLong(hand) > since;
    }

    Item retryMaterial(BlockPos pos) {
        if (pos.equals(this.deliveredPos)) return this.deliveredMaterial;
        Item cached = this.materials.get(pos.asLong());
        return cached != null || this.batchMaterial == null ? cached : this.batchMaterial.apply(pos);
    }

    boolean offerReadyMaterial(BlockPos pos) {
        if (this.queue.containsKey(pos.asLong())) return true;
        if (this.queue.size() >= MAX_SORT_BUFFER || !this.isValid()) return false;
        // A timed retry may span a schematic edit or a change of support under a falling block.
        if (this.rememberMaterial(pos)) this.insert(pos, this.targetComparator());
        return true;
    }

    /** Return a still-ordinary target to its material group after transient deferral. */
    boolean finishDelivery(BlockPos pos, boolean restore) {
        if (!pos.equals(this.deliveredPos)) return false;
        Item material = this.deliveredMaterial;
        // The retry owner can reuse the negative classification too.
        if (restore && material == null) return false;
        this.discardDelivery();
        if (restore && this.isValid()) {
            this.insert(pos, this.targetComparator());
            this.materials.put(pos.asLong(), material);
            return true;
        }
        return false;
    }

    private boolean append(BlockPos pos, Comparator<BlockPos> order) {
        long key = ScanEngine.key(pos);
        if (this.queue.containsKey(key) || !this.rememberMaterial(pos)) return false;
        this.insert(pos, order);
        return true;
    }

    private void insert(BlockPos pos, Comparator<BlockPos> order) {
        this.preview = null;
        if (this.insertionOrdered && !this.queue.isEmpty()
                && order.compare(this.queue.get(this.queue.lastLongKey()), pos) > 0) {
            this.insertionOrdered = false;
        }
        this.queue.put(pos.asLong(), pos);
    }

    private boolean rememberMaterial(BlockPos pos) {
        if (this.batchMaterial == null) return true;
        Item material = this.batchMaterial.apply(pos);
        if (material == Items.AIR) return false;
        if (material != null) {
            this.materials.put(pos.asLong(), material);
            this.materialArrivals.put(material, ++this.arrivalRevision);
        } else this.noteBarrier(pos);
        return true;
    }

    private void fill(List<PrinterBox> sourceBoxes, ClientLevel level, WorldSchematic schematic,
                      LocalPlayer player, int scanGuardLimit, boolean fillWhenBuffered,
                      Predicate<BlockPos> candidateFilter) {
        if (!this.isValid()) {
            if (this.sourceGuard.isScopeCurrent()) {
                this.queue.values().removeIf(pos -> !this.sourceGuard.isChunkCurrent(pos));
                this.materials.keySet().retainAll(this.queue.keySet());
                if (this.queue.size() <= 1) this.insertionOrdered = true;
            } else {
                this.queue.clear();
                this.materials.clear();
                this.insertionOrdered = true;
            }
            this.invalidateViews();
            this.hasMoreSource = true;
            this.lastFillTick = Long.MIN_VALUE;
        }
        // Observe schematic replacement even after a clean queue has exhausted its old source.
        // Creating the iterable does not consume a candidate or advance its cursor.
        Iterable<BlockPos> candidates = this.scanEngine.iterable(
                "print_sorted", sourceBoxes, level, schematic, player, scanGuardLimit,
                ScanIntent.PRINT, pos -> true, candidateFilter
        );
        this.sourceGuard = candidates instanceof ScanCandidateIterable scanSource ? scanSource : null;
        if (this.sourceGuard != null) {
            // Owner wakeups and due repair can reopen a completed source without changing the
            // world's dirty revision. Initial availability observes pending work without scanning.
            this.hasMoreSource = this.sourceGuard.availability() != ScanAvailability.COMPLETE;
        }
        long printSourceRevision = this.scanEngine.printSourceRevision();
        if (printSourceRevision != this.lastPrintSourceRevision) {
            // Ready retries can predate the first cold scan of this scope. Only a replacement
            // of a previously observed source invalidates those positions and their finite round.
            if (this.lastPrintSourceRevision != Long.MIN_VALUE) {
                this.queue.clear();
                this.materials.clear();
                this.insertionOrdered = true;
                this.invalidateViews();
            }
            this.hasMoreSource = true;
            this.lastFillTick = Long.MIN_VALUE;
            this.lastPrintSourceRevision = printSourceRevision;
        }
        // Source identity changes are observed before returning old work, but ready work does
        // not wait for candidate production. The owner replenishes after its execution slice.
        if (!fillWhenBuffered && !this.queue.isEmpty() && !this.collectingPlan) return;
        long currentTick = level.getGameTime();
        long dirtyVersion = this.scanEngine.dirtyVersion();
        boolean dirtyChanged = dirtyVersion != this.lastDirtyVersion;
        int configuredThroughput = Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue();
        int targetBufferSize = configuredThroughput > 0
                ? Math.min(MAX_SORT_BUFFER, Math.max(256, configuredThroughput * 16))
                : MAX_SORT_BUFFER;
        int lowWater = configuredThroughput == 0 ? targetBufferSize : Math.max(configuredThroughput * 4, 16);
        if (!shouldRefill(
                currentTick,
                this.lastFillTick,
                dirtyChanged,
                this.hasMoreSource,
                this.queue.size(),
                targetBufferSize,
                lowWater
        )) {
            return;
        }
        this.lastFillTick = currentTick;
        this.lastDirtyVersion = dirtyVersion;
        int remainingBuffer = Math.max(1, targetBufferSize - this.queue.size());
        if (!this.queue.isEmpty() && !this.collectingPlan) {
            int refillSlice = configuredThroughput > 0 ? Math.max(16, configuredThroughput * 2) : 256;
            remainingBuffer = Math.min(remainingBuffer, refillSlice);
        }
        int collectLimit = scanGuardLimit > 0
                ? Math.min(scanGuardLimit, remainingBuffer)
                : remainingBuffer;
        int collected = 0;
        int firstLayer = this.queue.isEmpty() ? Integer.MIN_VALUE : this.queue.get(this.queue.firstLongKey()).getY();
        boolean anotherLayer = false;
        Comparator<BlockPos> order = this.targetComparator();
        Predicate<BlockPos> admit = candidate -> this.append(candidate.immutable(), order);
        // During cold collection the source charges lookup and work units; classification after
        // next() must also count against that same discovery budget before the next lookup.
        if (this.collectingPlan) admit = this.scanEngine.budgetClassification("print_sorted", admit);
        this.hasMoreSource = false;
        long collectionStart = this.scanEngine.timing().start();
        try {
            Iterator<BlockPos> iterator = candidates.iterator();
            // hasNext() can advance the scan session. Check capacity before even probing it,
            // so the first candidate of the next batch remains in the source cursor.
            while (collected < collectLimit && iterator.hasNext()) {
                BlockPos candidate = iterator.next();
                if (admit.test(candidate)) {
                    if (firstLayer == Integer.MIN_VALUE) firstLayer = candidate.getY();
                    else if (candidate.getY() != firstLayer) anotherLayer = true;
                    collected++;
                }
            }
            this.hasMoreSource = collected >= collectLimit;
            if (candidates instanceof ScanCandidateIterable scanSource) {
                if (scanSource.availability() == ScanAvailability.PAUSED) this.hasMoreSource = true;
                else if (scanSource.availability() == ScanAvailability.COMPLETE) this.hasMoreSource = false;
            }
        } finally {
            this.scanEngine.timing().finish("print", Stage.PRINT_COLLECTION, collectionStart);
        }
        // A dense, unlimited cold start can span several discovery slices. Seal once, before
        // switching materials, so a partial slice does not scatter a full stack across the inventory.
        if (!this.planSealed && this.stableGroups.getAsBoolean()) {
            if (!this.hasMoreSource || this.queue.size() >= targetBufferSize || anotherLayer
                    || this.queue.size() != this.materials.size() || this.collectingPlan && collected == 0) {
                this.planSealed = true;
                this.collectingPlan = false;
            } else if (this.queue.size() >= 16) {
                this.collectingPlan = true;
            }
        }
        // The source already has construction order. The bounded iterator snapshot below also
        // merges newly discovered earlier ranks with positions retained from an older slice.
    }

    static boolean shouldRefill(
            long currentTick,
            long lastFillTick,
            boolean dirtyChanged,
            boolean hasMoreSource,
            int queueSize,
            int targetBufferSize,
            int lowWater
    ) {
        if (lastFillTick == currentTick || queueSize >= targetBufferSize) {
            return false;
        }
        if (!dirtyChanged && !hasMoreSource) {
            return false;
        }
        return dirtyChanged || queueSize < lowWater;
    }

    /** Read-only queue metadata; never refills or removes a target. */
    public BlockPos peekPosition() {
        return this.peekPosition(pos -> true);
    }

    public BlockPos peekPosition(Predicate<BlockPos> eligible) {
        if (this.collectingPlan || this.sourceGuard != null && !this.sourceGuard.isValid()) return null;
        if (this.batchMaterial != null) {
            return this.previewIterator().peek(eligible);
        }
        BlockPos next = null;
        Comparator<BlockPos> order = this.targetComparator();
        for (BlockPos pos : this.queue.values()) {
            if (!eligible.test(pos)) continue;
            if (this.insertionOrdered) return pos;
            if (next == null || order.compare(pos, next) < 0) next = pos;
        }
        return next;
    }

    private BufferedPositionIterator previewIterator() {
        if (this.preview == null || this.previewGeneration != this.generation) {
            this.preview = this.iterator();
            this.previewGeneration = this.generation;
        }
        return this.preview;
    }

    @Override
    public BufferedPositionIterator iterator() { return this.iterator(null); }

    private BufferedPositionIterator iterator(ScanCandidateIterable view) {
        List<BlockPos> snapshot = this.collectingPlan ? List.of() : new ArrayList<>(this.queue.values());
        ScanCandidateIterable guard = this.sourceGuard;
        long snapshotGeneration = this.generation;
        BooleanSupplier valid = () -> snapshotGeneration == this.generation && this.validGuard(guard)
                && (view == null || view.isValid());
        if (snapshot.size() > 1 && !this.insertionOrdered) {
            long sortStart = this.scanEngine.timing().start();
            try {
                snapshot.sort(this.targetComparator());
                // Reorder the same live membership once. Older iterators keep their own
                // finite snapshots; later monotone refills and removals need no repeat sort.
                this.queue.clear();
                for (BlockPos pos : snapshot) this.queue.put(ScanEngine.key(pos), pos);
                this.insertionOrdered = true;
            }
            finally { this.scanEngine.timing().finish("print", Stage.PRINT_SORT, sortStart); }
        }
        if (this.batchMaterial != null && snapshot.size() > 1) {
            return new MaterialBatchIterator(snapshot, this.held, this.stableGroups.getAsBoolean() ? () -> this.activeGroup : null,
                    item -> item == this.reservedHand.get() || this.missingGroups.contains(item), this.carriedMaterials, () -> this.movement,
                    pos -> this.materials.get(pos.asLong()), valid, pos -> this.queue.containsKey(ScanEngine.key(pos)),
                    this::take, this.retryFences, this.targetComparator());
        }
        return new BufferedPositionIterator() {
            private int index;

            @Override public BlockPos peek(Predicate<BlockPos> eligible) {
                if (!valid.getAsBoolean()) return null;
                for (int i = this.index; i < snapshot.size(); i++) {
                    BlockPos pos = snapshot.get(i);
                    if (queue.containsKey(ScanEngine.key(pos)) && eligible.test(pos)) return pos;
                }
                return null;
            }

            @Override
            public boolean hasNext() {
                if (!valid.getAsBoolean()) return false;
                while (this.index < snapshot.size()
                        && !queue.containsKey(ScanEngine.key(snapshot.get(this.index)))) this.index++;
                return this.index < snapshot.size();
            }

            @Override
            public BlockPos next() {
                if (!this.hasNext()) {
                    throw new java.util.NoSuchElementException("sorted schematic target queue is exhausted");
                }
                BlockPos result = snapshot.get(this.index++);
                SortedSchematicTargetQueue.this.take(result);
                return result;
            }
        };
    }
}
