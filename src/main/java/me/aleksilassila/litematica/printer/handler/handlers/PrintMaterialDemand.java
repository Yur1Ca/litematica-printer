package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.litematica.world.ChunkSchematicState;
import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
import me.aleksilassila.litematica.printer.handler.handlers.print.MovingPrintWindow;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.utils.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/** Computes current and upcoming supply needs without taking ownership of a container. */
final class PrintMaterialDemand {
    private PrintMaterialDemand() {}

    static @Nullable Item heldBatchMaterial(PrintHandler print) {
        if (print.player() == null) return null;
        var hand = print.player().getMainHandItem();
        int reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
        if (hand.isEmpty() || hand.getCount() > reserve || print.level() == null) {
            print.reservedHand = null;
            print.reserveCheckTick = Long.MIN_VALUE;
            return hand.getItem();
        }
        if (PrintReservePolicy.perStackEnabled()) {
            // A protected hand says nothing about other stacks of this material.
            print.reservedHand = null;
            print.reserveCheckTick = Long.MIN_VALUE;
            return hand.isDamageableItem() || print.player().getAbilities().instabuild ? hand.getItem() : null;
        }
        long tick = print.level().getGameTime();
        if (tick != print.reserveCheckTick || print.checkedHand != hand.getItem() || print.checkedCount != hand.getCount() || print.checkedLimit != reserve) {
            print.checkedHand = hand.getItem();
            print.checkedCount = hand.getCount();
            print.checkedLimit = reserve;
            print.reserveCheckTick = tick;
            print.reservedHand = MaterialSelector.getConsumableSurplus(print.player(), hand, null, reserve) > 0 ? null : hand.getItem();
        }
        return print.reservedHand == null ? hand.getItem() : null;
    }

    /** Queried at a group change when no reachable position matches the current hand. */
    static Set<Item> carriedBatchMaterials(PrintHandler print) {
        if (print.player() == null || print.level() == null || print.player().getAbilities().instabuild) return Set.of();
        int reserve = Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
        long tick = print.level().getGameTime();
        boolean perStack = PrintReservePolicy.perStackEnabled();
        if (print.looseTick != tick || print.looseReserve != reserve || print.loosePerStack != perStack) {
            print.loosePerStack = perStack;
            print.looseCounts.clear();
            int usableWithoutReserve = Math.max(1, reserve + 1);
            for (var stack : InventoryUtils.getMainStacks(print.player().getInventory())) {
                if (stack.isEmpty() || !VoidWarehouseTriggerItem.isUsableAsMaterial(stack)) continue;
                if (perStack && PrintReservePolicy.allowance(stack, reserve) <= 0) continue;
                print.looseCounts.addTo(stack.getItem(), stack.isDamageableItem() ? usableWithoutReserve : stack.getCount());
            }
            var offhand = print.player().getOffhandItem();
            if (!offhand.isEmpty() && (reserve < 0 || offhand.isDamageableItem() || perStack && offhand.getCount() > reserve)
                    && VoidWarehouseTriggerItem.isUsableAsMaterial(offhand)) {
                print.looseCounts.addTo(offhand.getItem(), usableWithoutReserve);
            }
            print.looseCounts.values().removeIf((int count) -> count <= reserve);
            print.looseReserve = reserve;
            print.looseTick = tick;
        }
        return print.looseCounts.keySet();
    }

    /** Only independent, ordinary placements may change order within a prefetched layer. */
    static @Nullable Item batchMaterial(PrintHandler print, BlockPos pos) {
        WorldSchematic schematic = print.litematica().schematicWorld();
        if (schematic == null || print.level() == null) return null;
        return batchMaterial(print, pos, print.level().getBlockState(pos), schematic.getBlockState(pos));
    }

    private static @Nullable Item batchMaterial(PrintHandler print, BlockPos pos, BlockState current, BlockState state) {
        boolean stableFloor = false;
        if (current.isAir() && state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            BlockPos below = pos.below();
            stableFloor = print.level().getBlockState(below).isFaceSturdy(print.level(), below, Direction.UP);
        }
        return PrintPlanner.batchMaterial(current, state, stableFloor);
    }

    static List<Item> upcomingOrdinaryMaterials(PrintHandler print) {
        if (print.player() == null || print.mc().player != print.player() || print.level() == null || print.mc().level != print.level()
                || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()) return List.of();
        var window = print.updateMovement();
        Item requested = print.targets.ordinarySupplyRequest();
        if (requested != null) {
            var local = localMovingDemand(print, requested, window, false);
            if (local != null && local.completeSupplyForecast()) {
                var carried = carriedBatchMaterials(print);
                // The opened box limits the batch after matching its own slots.
                return local.supplies().stream().filter(item -> !PrintHandler.isOrderedRedstoneSupply(item) && !carried.contains(item)).toList();
            }
        }
        return print.targets.upcomingOrdinaryMaterials((pos, item) -> print.inSelection(pos)
                && !print.hudStats().isPrintPlacementPending(pos) && batchMaterial(print, pos) == item
                && !print.shouldSkipRequiredState(print.litematica().schematicWorld().getBlockState(pos)));
    }

    static List<Item> additionalMaterialsInOpenBox(PrintHandler print) {
        return print.additionalMaterialsInOpenBox(false);
    }

    static List<Item> additionalMaterialsInOpenBox(PrintHandler print, boolean reclaimingSpace) {
        Item requested = print.targets.activeOrdinarySupplyRequest();
        if (requested == null) return List.of();
        var demand = localMovingDemand(print, requested, MovingPrintWindow.of(print.player()), true);
        if (demand == null || reclaimingSpace && demand.hasGuidedPlacement()) return List.of();
        var carried = carriedBatchMaterials(print);
        return demand.supplies().stream().filter(item -> !carried.contains(item)
                && (demand.completeSupplyForecast() || !PrintHandler.isOrderedRedstoneSupply(item))).toList();
    }

    static @Nullable Set<Item> movingReturnDemand(PrintHandler print, Item requested) {
        var demand = localMovingDemand(print, requested, MovingPrintWindow.of(print.player()), false);
        return demand == null ? null : demand.protectedItems();
    }

    private static @Nullable MovingPrintWindow.Demand localMovingDemand(PrintHandler print, Item requested, MovingPrintWindow window, boolean includePartialSupplies) {
        if (window == null || requested == null || print.player() == null || print.mc().player != print.player() || print.level() == null
                || print.mc().level != print.level() || !Configs.Print.PRINT_SORT_TARGETS.getBooleanValue()
                || !Configs.Core.WORK_SWITCH.getBooleanValue() || !ConfigUtils.isPrintMode()) return null;
        var origin = print.isExecutingPlacementMaterial(requested) ? print.ctx.blockPos : print.targets.withdrawalFor(requested);
        if (origin == null || !print.canReach(origin) || !print.inSelection(origin)) return null;
        var schematic = print.litematica().schematicWorld();
        PrinterBox bounds = window.protectionBounds();
        if (bounds == null || !bounds.contains(origin) || schematic == null) return null;
        var live = print.level().getBlockState(origin);
        var goal = schematic.getBlockState(origin);
        // An initial redstone placement can need room even though its order prevents material batching.
        if (batchMaterial(print, origin, live, goal) != requested && !(live.isAir() && PrintHandler.isOrderedRedstoneSupply(requested)
                && goal.getBlock().asItem() == requested && !print.shouldSkipRequiredState(goal))) return null;
        var boxes = print.scanSources(bounds);
        if (boxes.stream().noneMatch(box -> box.contains(origin))) return null;
        long tick = print.level().getGameTime();
        var cache = print.localDemand;
        if (cache != null && cache.tick() == tick && cache.schematic() == schematic && cache.requested() == requested
                && cache.origin().equals(origin) && cache.window().equals(window) && cache.boxes().equals(boxes)
                && (!includePartialSupplies || cache.value() != MovingPrintWindow.Demand.STOPPED_AT_UNKNOWN)) return cache.value();
        var demand = window.localDemand(boxes, requested, origin.getY(), includePartialSupplies, box -> {
            for (int x = box.minX >> 4; x <= box.maxX >> 4; x++) {
                for (int z = box.minZ >> 4; z <= box.maxZ >> 4; z++) {
                    var chunk = schematic.getChunk(x, z);
                    if (!print.level().hasChunk(x, z) || chunk == null || !chunk.getState().atLeast(ChunkSchematicState.FILLED)) return false;
                }
            }
            return true;
        }, pos -> {
            var required = schematic.getBlockState(pos);
            if (required.isAir() || print.shouldSkipRequiredState(required)) return net.minecraft.world.item.Items.AIR;
            var current = print.level().getBlockState(pos);
            if (BlockMatchResult.matchesPlacement(required, current)) return Items.AIR;
            Item material = batchMaterial(print, pos, current, required);
            if (material != null) return material;
            // These guides consume their block's item, even when their placement order matters.
            Item orderedMaterial = required.getBlock().asItem();
            if (PrintHandler.isOrderedRedstoneSupply(orderedMaterial)) return orderedMaterial;
            return current.isAir() ? PrintPlanner.guideStock(required) : null;
        }, pos -> print.hudStats().isPrintPlacementPending(pos) || !print.level().getBlockState(pos).isAir());
        print.localDemand = new PrintHandler.LocalDemandCache(tick, schematic, window, requested, origin, boxes, demand);
        return demand;
    }
}
