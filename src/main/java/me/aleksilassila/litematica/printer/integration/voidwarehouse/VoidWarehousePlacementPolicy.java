package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Keeps inventory-dependent item interactions outside the warehouse placement protocol. */
public final class VoidWarehousePlacementPolicy {
    private VoidWarehousePlacementPolicy() { }

    public enum Route { INVENTORY, DIRECT, WAIT, MATERIAL_UNAVAILABLE }

    public static boolean supports(Action action, @Nullable Item[] items, @Nullable Vec3 precisionHit) {
        return action.getClickRepeatCount() == 1
                && action.getRequiredStackPredicate() == null
                && (precisionHit == null || isFinite(precisionHit))
                && supportsItems(items)
                && (!(action instanceof ClickAction) || mergesInPlace(items));
    }

    /**
     * A second slab merges into the double slab inside the ordinary placement primitive:
     * {@code SlabBlock#canBeReplaced} accepts the click, the context keeps the clicked block as its
     * position and {@code getStateForPlacement} answers with the double slab. Every other click
     * action needs the clicked block's own use-on hook, which this protocol never invokes.
     */
    private static boolean mergesInPlace(Item[] items) {
        for (Item item : items) {
            if (!(((BlockItem) item).getBlock() instanceof SlabBlock)) return false;
        }
        return items.length > 0;
    }

    private static boolean isFinite(Vec3 hit) {
        return Double.isFinite(hit.x) && Double.isFinite(hit.y) && Double.isFinite(hit.z);
    }

    public static boolean supportsItems(@Nullable Item[] items) {
        if (items == null || items.length == 0 || items.length > 8) return false;
        for (Item item : items) {
            if (!supportsItem(item)) return false;
        }
        return true;
    }

    static boolean supportsItem(@Nullable Item item) {
        // Subclasses can return buckets, open screens or perform their own useOn operation.
        if (item == null || item.getClass() != BlockItem.class) return false;
        var block = ((BlockItem) item).getBlock();
        return !(block instanceof ShulkerBoxBlock || block instanceof BedBlock
                || block instanceof DoorBlock || block instanceof DoublePlantBlock);
    }
}
