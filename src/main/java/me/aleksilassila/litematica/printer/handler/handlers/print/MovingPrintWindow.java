package me.aleksilassila.litematica.printer.handler.handlers.print;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.utils.ConfigUtils.InteractionRange;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Function;
import java.util.function.Predicate;

/** A short motion forecast used only to order ordinary work and its supplies. */
public record MovingPrintWindow(double x, double y, double z, double dx, double dz, int feetY, InteractionRange range) {
    private static final int LOOKAHEAD_TICKS = 6;
    private static final int NEAR_TICKS = LOOKAHEAD_TICKS / 2;
    static final int MAX_CANDIDATES = 128;
    private record SupplyPriority(int reachableTicks, double order) {}
    private static final Comparator<SupplyPriority> SUPPLY_PRIORITY = Comparator
            .comparingInt(SupplyPriority::reachableTicks).reversed().thenComparingDouble(SupplyPriority::order);

    public static MovingPrintWindow of(LocalPlayer player) {
        if (player == null || player.tickCount < 2) return null;
        double dx = player.getX() - player.xo, dz = player.getZ() - player.zo;
        double speedSq = dx * dx + dz * dz;
        if (speedSq < .0004 || speedSq > 2.25) return null;
        var range = InteractionRange.current(player);
        return new MovingPrintWindow(player.getX(), player.getEyeY(), player.getZ(), dx, dz,
                range.blockCentered() ? player.getBlockY() : 0, range);
    }

    boolean inRange(BlockPos pos, int ticks) {
        return this.range.contains(pos, this.x + ticks * this.dx, this.y, this.z + ticks * this.dz, this.feetY);
    }

    private double reach() {
        return this.range.shape() == null ? this.range.physical() : Math.min(this.range.work(), this.range.physical());
    }

    /** Distance along the path until the center passes the trailing edge of the window. */
    double exitOrder(BlockPos pos) {
        double ax = pos.getX() + .5 - this.x, az = pos.getZ() + .5 - this.z;
        double along = (ax * this.dx + az * this.dz) / Math.sqrt(this.dx * this.dx + this.dz * this.dz);
        double acrossSq = Math.max(0, ax * ax + az * az - along * along);
        double ey = Math.max(0, Math.max(pos.getY() - this.y, this.y - pos.getY() - 1));
        return along + Math.sqrt(Math.max(0, this.reach() * this.reach() - acrossSq - ey * ey));
    }

    double supplyOrder(BlockPos pos) {
        if (this.inRange(pos, 0)) return this.inRange(pos, NEAR_TICKS) ? this.exitOrder(pos) : Double.POSITIVE_INFINITY;
        return this.inRange(pos, LOOKAHEAD_TICKS) ? 4 * this.reach() + this.exitOrder(pos) : Double.POSITIVE_INFINITY;
    }

    private @Nullable SupplyPriority supplyPriority(BlockPos pos) {
        boolean current = this.inRange(pos, 0);
        boolean near = this.inRange(pos, NEAR_TICKS);
        boolean end = this.inRange(pos, LOOKAHEAD_TICKS);
        if (current ? !near : !end) return null;

        // An open menu still needs time for swaps and receipts. Prefer supplies that
        // can be used for more of the remaining forecast without delaying placement.
        int reachable = (near ? 1 : 0) + (end ? 1 : 0);
        for (int tick = NEAR_TICKS + 1; tick < LOOKAHEAD_TICKS; tick++) {
            if (this.inRange(pos, tick)) reachable++;
        }
        return new SupplyPriority(reachable, (current ? 0 : 4 * this.reach()) + this.exitOrder(pos));
    }

    /** A complete local envelope is required before relaxing recent-use protection. */
    public @Nullable PrinterBox protectionBounds() {
        double r = this.reach();
        if (!(r > 0 && r <= 8)) return null;
        double workY = this.range.shape() == RadiusShapeType.SPHERE ? y : feetY;
        double workRadius = this.range.shape() == null ? Double.POSITIVE_INFINITY : this.range.work();
        int minY = (int) Math.floor(Math.max(workY - workRadius, y - this.range.physical()));
        int maxY = (int) Math.floor(Math.min(workY + workRadius, y + this.range.physical()));
        if (minY > maxY) return null;
        return new PrinterBox((int)Math.floor(Math.min(x, x + dx * LOOKAHEAD_TICKS) - r), minY,
                (int)Math.floor(Math.min(z, z + dz * LOOKAHEAD_TICKS) - r),
                (int)Math.floor(Math.max(x, x + dx * LOOKAHEAD_TICKS) + r), maxY,
                (int)Math.floor(Math.max(z, z + dz * LOOKAHEAD_TICKS) + r));
    }

    /** An unresolved requirement prevents eviction, but other known supplies can still use spare slots. */
    public record Demand(@Nullable Set<Item> protectedItems, List<Item> supplies, boolean hasGuidedPlacement) {
        /** Stopped at the first unknown. An open box can still request known supplies on this layer. */
        public static final Demand STOPPED_AT_UNKNOWN = new Demand(null, List.of(), false);

        public boolean completeSupplyForecast() { return protectedItems != null && !hasGuidedPlacement; }
    }

    /** A single local pass serves both eviction protection and the current layer's purchase order. */
    public @Nullable Demand localDemand(List<PrinterBox> boxes, Item requested, int layer, boolean includePartialSupplies,
                                        Predicate<PrinterBox> loaded, Function<BlockPos, Item> material, Predicate<BlockPos> pending) {
        if (boxes.isEmpty()) return null;
        int visited = 0;
        var needed = new HashSet<Item>();
        needed.add(requested);
        var supplies = new LinkedHashMap<Item, SupplyPriority>();
        boolean hasGuidedPlacement = false;
        double minX = Math.min(x, x + dx * LOOKAHEAD_TICKS), maxX = Math.max(x, x + dx * LOOKAHEAD_TICKS);
        double minZ = Math.min(z, z + dz * LOOKAHEAD_TICKS), maxZ = Math.max(z, z + dz * LOOKAHEAD_TICKS);
        for (var box : boxes) {
            long volume = (box.maxX - box.minX + 1L) * (box.maxY - box.minY + 1L) * (box.maxZ - box.minZ + 1L);
            if (volume > 4096 - visited || !loaded.test(box)) return null;
            visited += (int)volume;
            for (var pos : BlockPos.betweenClosed(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)) {
                if (needed == null && pos.getY() != layer) continue;
                // The swept rectangle covers every player position along the forecast. A diagonal
                // may protect an extra stack, but no reachable corner can be returned prematurely.
                double nearestX = Math.clamp(pos.getX() + .5, minX, maxX);
                double nearestZ = Math.clamp(pos.getZ() + .5, minZ, maxZ);
                if (!this.range.contains(pos, nearestX, this.y, nearestZ, this.feetY)) continue;
                var item = material.apply(pos);
                if (item == null) {
                    if (!includePartialSupplies) return Demand.STOPPED_AT_UNKNOWN;
                    needed = null;
                    continue;
                }
                if (item == Items.AIR) continue;
                if (needed != null) needed.add(item);
                if (PrintPlanner.isGuideStock(item)) {
                    // A known material can protect a loan without widening the ordered supply lookahead.
                    hasGuidedPlacement = true;
                } else if (item != requested && pos.getY() == layer && !pending.test(pos)) {
                    var priority = this.supplyPriority(pos);
                    if (priority != null) {
                        supplies.merge(item, priority, (a, b) -> SUPPLY_PRIORITY.compare(a, b) <= 0 ? a : b);
                    }
                }
            }
        }
        return new Demand(needed == null ? null : Set.copyOf(needed), supplies.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(SUPPLY_PRIORITY)).map(Map.Entry::getKey).toList(), hasGuidedPlacement);
    }
}
