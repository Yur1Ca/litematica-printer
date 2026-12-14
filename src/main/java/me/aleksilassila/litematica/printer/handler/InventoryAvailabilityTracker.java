package me.aleksilassila.litematica.printer.handler;

import fi.dy.masa.malilib.util.InventoryUtils;
import fi.dy.masa.litematica.world.ChunkManagerSchematic;
import fi.dy.masa.litematica.world.ChunkSchematic;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Tracks material gains once per client tick without treating normal consumption as a rescan event. */
public final class InventoryAvailabilityTracker implements RuntimeComponent {
    private Map<Item, Integer> previousCounts = new IdentityHashMap<>();
    private Map<Item, Integer> currentCounts = new IdentityHashMap<>();
    private final ArrayList<Item> equipment = new ArrayList<>(4);
    private final ItemContainerContents[] carriedBoxes = new ItemContainerContents[41];
    private final RenderedBox[] renderedBoxes = new RenderedBox[41];
    private final Map<Item, Integer> boxChanges = new IdentityHashMap<>();
    private final Map<Item, Long> lastGainByItem = new IdentityHashMap<>();
    private final Set<Item> previousAvailableItems = new HashSet<>();
    private final Set<Item> availableItems = new HashSet<>();
    private volatile Set<Item> availableItemsSnapshot = Collections.emptySet();
    private boolean initialized;
    private boolean availabilityTracking;
    private long emptyMaterialSlots;
    private long gainRevision;
    private volatile long availabilityRevision;

    public InventoryAvailabilityTracker() {
    }

    public void tick(LocalPlayer player) {
        if (player == null) {
            this.reset();
            return;
        }
        this.currentCounts.clear();
        this.equipment.clear();
        this.boxChanges.clear();
        boolean quickShulker = Configs.Placement.QUICK_SHULKER.getBooleanValue();
        boolean trackAvailability = Configs.Core.RENDER_ONLY_HOLDING_ITEMS.getBooleanValue();
        if (trackAvailability) {
            this.previousAvailableItems.clear();
            this.previousAvailableItems.addAll(this.availableItems);
            this.availableItems.clear();
        }
        int size = player.getInventory().getContainerSize();
        long emptySlots = 0L;
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (me.aleksilassila.litematica.printer.utils.InventoryUtils.isMaterialSlot(slot)) {
                if (stack.isEmpty()) emptySlots |= 1L << slot;
                else this.currentCounts.merge(stack.getItem(), stack.getCount(), Integer::sum);
                var contents = quickShulker && stack.getCount() == 1 ? stack.get(DataComponents.CONTAINER) : null;
                if (contents != null && !isShulkerBox(stack.getItem())) contents = null;
                if (this.carriedBoxes[slot] != contents) {
                    this.countBoxChange(this.carriedBoxes[slot], -1);
                    this.countBoxChange(contents, 1);
                    this.carriedBoxes[slot] = contents;
                }
            } else if (!stack.isEmpty()) {
                this.equipment.add(stack.getItem());
            }
            if (trackAvailability) {
                if (!stack.isEmpty()) this.availableItems.add(stack.getItem());
                this.collectRenderedBox(slot, stack);
            }
        }
        this.emptyMaterialSlots = emptySlots;
        if (trackAvailability) {
            // An accepted request can be in flight before its items appear in the inventory.
            this.availableItems.addAll(RuntimeAccess.get().materialRequests().activeItems());
        }
        if (this.initialized) {
            this.recordGains();
        } else {
            this.initialized = true;
        }
        // Keep the completed counts for the HUD and next tick's gains without copying every entry.
        var reusable = this.previousCounts;
        this.previousCounts = this.currentCounts;
        this.currentCounts = reusable;

        if (trackAvailability) {
            boolean changed = !this.availabilityTracking
                    || !this.availableItems.equals(this.previousAvailableItems);
            if (changed) {
                this.availabilityRevision++;
                this.availableItemsSnapshot = Set.copyOf(this.availableItems);
                this.scheduleSchematicRenderRefresh();
            }
            this.availabilityTracking = true;
        } else {
            if (this.availabilityTracking || !this.availableItems.isEmpty()) {
                this.availabilityRevision++;
                Arrays.fill(this.renderedBoxes, null);
            }
            this.availabilityTracking = false;
            this.availableItems.clear();
            this.previousAvailableItems.clear();
            this.availableItemsSnapshot = Collections.emptySet();
        }
    }

    private void countBoxChange(ItemContainerContents contents, int sign) {
        if (contents == null || !this.initialized) return;
        for (var stack : contents.nonEmptyItems()) {
            //#if MC >= 260100
            this.boxChanges.merge(stack.item().value(), sign * stack.count(), Integer::sum);
            //#else
            //$$ this.boxChanges.merge(stack.getItem(), sign * stack.getCount(), Integer::sum);
            //#endif
        }
    }

    private void recordGains() {
        long nextRevision = this.gainRevision + 1;
        for (var entry : this.currentCounts.entrySet()) {
            Item item = entry.getKey();
            if (entry.getValue() <= this.previousCounts.getOrDefault(item, 0)) continue;
            this.gainRevision = nextRevision;
            this.lastGainByItem.put(item, nextRevision);
        }
        for (var entry : this.boxChanges.entrySet()) {
            Item item = entry.getKey();
            // Moving stock between boxes or returning loose leftovers cannot increase supply.
            int looseChange = this.currentCounts.getOrDefault(item, 0) - this.previousCounts.getOrDefault(item, 0);
            if (entry.getValue() + Math.min(0, looseChange) <= 0) continue;
            this.gainRevision = nextRevision;
            this.lastGainByItem.put(item, nextRevision);
        }
    }

    private static boolean isShulkerBox(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString().contains("shulker_box");
    }

    private record RenderedBox(ItemContainerContents contents, Set<Item> items) {}

    private void collectRenderedBox(int slot, ItemStack stack) {
        var contents = stack.isEmpty() ? null : stack.get(DataComponents.CONTAINER);
        if (contents == null || !isShulkerBox(stack.getItem())) {
            if (slot < this.renderedBoxes.length) this.renderedBoxes[slot] = null;
            return;
        }
        // The outer stack can change in place. Only reuse the same immutable contents.
        RenderedBox cached = slot < this.renderedBoxes.length ? this.renderedBoxes[slot] : null;
        if (cached != null && cached.contents() == contents) {
            this.availableItems.addAll(cached.items());
            return;
        }
        try {
            Set<Item> items = new HashSet<>();
            for (ItemStack stored : InventoryUtils.getStoredItems(stack, -1)) {
                if (!stored.isEmpty()) items.add(stored.getItem());
            }
            if (slot < this.renderedBoxes.length) this.renderedBoxes[slot] = new RenderedBox(contents, items);
            this.availableItems.addAll(items);
        } catch (Exception ignored) {
            // Contents unreadable for this stack - keep the outer shulker item available.
        }
    }

    private void scheduleSchematicRenderRefresh() {
        WorldSchematic schematic = SchematicWorldHandler.getSchematicWorld();
        if (schematic == null) {
            return;
        }
        ChunkManagerSchematic chunkManager = (ChunkManagerSchematic) schematic.getChunkSource();
        for (ChunkSchematic chunk : chunkManager.getLoadedValueSet()) {
            if (chunk == null) {
                continue;
            }
            //#if MC >= 260100
            schematic.scheduleChunkRenders(chunk.getPos().x(), chunk.getPos().z());
            //#else
            //$$ schematic.scheduleChunkRenders(chunk.getPos().x, chunk.getPos().z);
            //#endif
        }
    }

    public long gainRevision() {
        return this.gainRevision;
    }

    public long emptyMaterialSlots() {
        return this.emptyMaterialSlots;
    }

    /** Include every gain since this module last ran, even across skipped ticks. */
    public boolean gainedSince(Item[] alternatives, long revision) {
        if (alternatives == null || alternatives.length == 0) return this.gainRevision > revision;
        for (Item item : alternatives) {
            if (this.lastGainByItem.getOrDefault(item, Long.MIN_VALUE) > revision) return true;
        }
        return false;
    }

    public long availabilityRevision() {
        return this.availabilityRevision;
    }

    /** All physical inventory slots, excluding boxed items and incoming requests. Valid for this tick's HUD. */
    public boolean hasInventoryItem(Item item) {
        return this.previousCounts.containsKey(item) || this.equipment.contains(item);
    }

    public boolean isAvailable(Item item) {
        return item != null && this.availableItemsSnapshot.contains(item);
    }

    public void reset() {
        this.lastGainByItem.clear();
        this.previousCounts.clear();
        this.currentCounts.clear();
        this.equipment.clear();
        Arrays.fill(this.carriedBoxes, null);
        Arrays.fill(this.renderedBoxes, null);
        this.boxChanges.clear();
        this.previousAvailableItems.clear();
        this.availableItems.clear();
        this.availableItemsSnapshot = Collections.emptySet();
        this.initialized = false;
        this.availabilityTracking = false;
        this.emptyMaterialSlots = 0L;
        this.gainRevision++;
        this.availabilityRevision++;
    }

    @Override public void onEpochChanged(RuntimeEvent.EpochChanged event) { this.reset(); }
}
