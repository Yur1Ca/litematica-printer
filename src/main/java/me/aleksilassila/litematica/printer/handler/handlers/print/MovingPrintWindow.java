package me.aleksilassila.litematica.printer.handler.handlers.print;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.utils.ConfigUtils.InteractionRange;
import org.jetbrains.annotations.Nullable;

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
    static final int MAX_CANDIDATES = 128;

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
        if (this.inRange(pos, 0)) return this.inRange(pos, 3) ? this.exitOrder(pos) : Double.POSITIVE_INFINITY;
        return this.inRange(pos, LOOKAHEAD_TICKS) ? 4 * this.reach() + this.exitOrder(pos) : Double.POSITIVE_INFINITY;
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

    public record Demand(Set<Item> protectedItems, List<Item> supplies) {}

    /** A single local pass serves both eviction protection and the current layer's purchase order. */
    public @Nullable Demand localDemand(List<PrinterBox> boxes, Item requested, int layer,
                                        Predicate<PrinterBox> loaded, Function<BlockPos, Item> material, Predicate<BlockPos> pending) {
        if (boxes.isEmpty()) return null;
        int visited = 0;
        var needed = new HashSet<Item>();
        needed.add(requested);
        var supplies = new LinkedHashMap<Item, Double>();
        double minX = Math.min(x, x + dx * LOOKAHEAD_TICKS), maxX = Math.max(x, x + dx * LOOKAHEAD_TICKS);
        double minZ = Math.min(z, z + dz * LOOKAHEAD_TICKS), maxZ = Math.max(z, z + dz * LOOKAHEAD_TICKS);
        for (var box : boxes) {
            long volume = (box.maxX - box.minX + 1L) * (box.maxY - box.minY + 1L) * (box.maxZ - box.minZ + 1L);
            if (volume > 4096 - visited || !loaded.test(box)) return null;
            visited += (int)volume;
            for (var pos : BlockPos.betweenClosed(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)) {
                // The swept rectangle covers every player position along the forecast. A diagonal
                // may protect an extra stack, but no reachable corner can be returned prematurely.
                double nearestX = Math.clamp(pos.getX() + .5, minX, maxX);
                double nearestZ = Math.clamp(pos.getZ() + .5, minZ, maxZ);
                if (!this.range.contains(pos, nearestX, this.y, nearestZ, this.feetY)) continue;
                var item = material.apply(pos);
                if (item == null) return null;
                if (item == Items.AIR) continue;
                needed.add(item);
                if (item != requested && pos.getY() == layer && !pending.test(pos)) {
                    double priority = this.supplyOrder(pos);
                    if (Double.isFinite(priority)) supplies.merge(item, priority, Math::min);
                }
            }
        }
        return new Demand(Set.copyOf(needed), supplies.entrySet().stream()
                .sorted(Map.Entry.comparingByValue()).map(Map.Entry::getKey).toList());
    }
}
