package me.aleksilassila.litematica.printer.guide.guides;

import fi.dy.masa.litematica.world.WorldSchematic;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;

import java.util.HashMap;
import java.util.Map;

/**
 * 铁轨。
 */
public class RailGuide extends Guide {
    private static final int MAX_REPAIR_ATTEMPTS = 3;
    private static final int PENDING_REPAIR_TICKS = 40;
    private static final RailShape[] SHAPES = RailShape.values();
    private static final Map<RailRepairKey, Integer> repairAttempts = new HashMap<>();
    private static final Map<GlobalPos, PendingRepair> pendingRepairs = new HashMap<>();
    private static final Map<RailRepairKey, StableRepair> stableRepairs = new HashMap<>();

    public RailGuide(SchematicBlockContext context) {
        super(context);
    }

    public static void clearRepairState() {
        repairAttempts.clear();
        pendingRepairs.clear();
        stableRepairs.clear();
    }

    /** Re-arm only after a correct shape survives the existing repair observation window.
     * This visits repaired rails only; a completed scan need not repeatedly yield correct blocks. */
    public static void tickRepairState(ClientLevel level, WorldSchematic schematic) {
        if (!Configs.Print.REPAIR_RAIL_SHAPE.getBooleanValue()) {
            clearRepairState();
            return;
        }
        var iterator = stableRepairs.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            StableRepair stable = entry.getValue();
            RailGuide guide = stable.guide;
            if (guide.level != level || guide.schematic != schematic || finishStableRepair(entry.getKey(), stable)) {
                iterator.remove();
            }
        }
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        clearPendingRepair();
        clearAtThisRail(stableRepairs);

        RailShape railShape = getRailShape(requiredState);
        if (railShape == null) return Result.PASS;

        Action action = new Action();
        switch (railShape) {
            case EAST_WEST, ASCENDING_EAST -> action.setLookDirection(Direction.EAST);
            case NORTH_SOUTH, ASCENDING_NORTH -> action.setLookDirection(Direction.NORTH);
            case ASCENDING_WEST -> action.setLookDirection(Direction.WEST);
            case ASCENDING_SOUTH -> action.setLookDirection(Direction.SOUTH);
            default -> {
            }
        }
        return Result.success(action);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        if (!Configs.Print.REPAIR_RAIL_SHAPE.getBooleanValue()) {
            clearAtThisRail(repairAttempts);
            clearPendingRepair();
            clearAtThisRail(stableRepairs);
            return Result.SKIP;
        }

        RailShape requiredShape = getRailShape(requiredState);
        RailShape currentShape = getRailShape(currentState);
        if (requiredShape == null || currentShape == null) {
            return Result.SKIP;
        }
        if (requiredShape == currentShape) {
            clearPendingRepair();
            if (!repairAttempts.isEmpty()) observeCorrectShape(requiredShape);
            return Result.SKIP;
        }

        RailRepairKey key = repairKey(requiredShape);
        stableRepairs.remove(key);
        if (isRepairPending(key) || repairAttempts.getOrDefault(key, 0) >= MAX_REPAIR_ATTEMPTS
                || !railConnectionsReady(key.requiredShape())
                || !InteractionUtils.canBreakBlock(blockPos)
                || !InteractionUtils.breakRestriction(currentState)) {
            return Result.SKIP;
        }

        PendingRepair pending = new PendingRepair(key.requiredShape());
        pendingRepairs.put(key.location(), pending);
        if (!InteractionUtils.getRuntime().add(key.pos(), () -> stillNeedsRepair(key, pending), () -> {
            if (pendingRepairs.get(key.location()) != pending) return;
            repairAttempts.merge(key, 1, Integer::sum);
            pending.startedAt = level.getGameTime();
        })) {
            pendingRepairs.remove(key.location(), pending);
        }
        return Result.SKIP;
    }

    @Override
    protected Result onBuildActionCorrect(BlockMatchResult state) {
        clearPendingRepair();
        if (!repairAttempts.isEmpty()) observeCorrectShape(getRailShape(requiredState));
        return Result.PASS;
    }

    private void observeCorrectShape(RailShape shape) {
        RailRepairKey key = repairKey(shape);
        if (!repairAttempts.containsKey(key)) return;
        if (!Configs.Print.REPAIR_RAIL_SHAPE.getBooleanValue()) {
            stableRepairs.remove(key);
            return;
        }
        StableRepair stable = stableRepairs.computeIfAbsent(key, ignored -> new StableRepair(this));
        if (finishStableRepair(key, stable)) stableRepairs.remove(key);
    }

    private static boolean finishStableRepair(RailRepairKey key, StableRepair stable) {
        RailGuide guide = stable.guide;
        if (!guide.isMatchingShape(key)) return true;
        // Keep observing a correct rail while old work drains. The completed scan may never yield it again.
        if (InteractionUtils.getRuntime().isBreakPending(key.pos())
                || RuntimeAccess.get().hudStats().isPrintPlacementPending(key.pos())) {
            stable.since = null;
            return false;
        }
        long now = guide.level.getGameTime();
        if (stable.since == null || now < stable.since) stable.since = now;
        if (now - stable.since < PENDING_REPAIR_TICKS) return false;
        repairAttempts.remove(key);
        pendingRepairs.remove(key.location());
        return true;
    }

    private boolean isMatchingShape(RailRepairKey key) {
        if (client.level != level || !level.hasChunk(blockPos.getX() >> 4, blockPos.getZ() >> 4)
                || !schematic.getBlockState(blockPos).equals(requiredState)) return false;
        BlockState actual = level.getBlockState(blockPos);
        return actual.is(requiredBlock) && getRailShape(actual) == key.requiredShape();
    }

    private boolean stillNeedsRepair(RailRepairKey key, PendingRepair pending) {
        if (!Configs.Print.REPAIR_RAIL_SHAPE.getBooleanValue() || !ConfigUtils.isEnable() || !ConfigUtils.isPrintMode()
                || client.level != level || pendingRepairs.get(key.location()) != pending
                || !level.hasChunk(blockPos.getX() >> 4, blockPos.getZ() >> 4)
                || !schematic.getBlockState(blockPos).equals(requiredState)) return false;
        BlockState actual = level.getBlockState(blockPos);
        return actual.is(requiredBlock) && getRailShape(actual) != key.requiredShape()
                && railConnectionsReady(key.requiredShape());
    }

    private static RailShape getRailShape(BlockState state) {
        return state.getBlock() instanceof BaseRailBlock rail ? state.getValue(rail.getShapeProperty()) : null;
    }

    private boolean isRepairPending(RailRepairKey key) {
        if (InteractionUtils.getRuntime().isBreakPending(key.pos())) return true;
        PendingRepair pending = pendingRepairs.get(key.location());
        if (pending == null) {
            return false;
        }
        if (pending.shape == key.requiredShape() && pending.startedAt != null
                && level.getGameTime() - pending.startedAt < PENDING_REPAIR_TICKS) {
            return true;
        }
        pendingRepairs.remove(key.location());
        return false;
    }

    private void clearPendingRepair() {
        if (!pendingRepairs.isEmpty()) pendingRepairs.remove(location());
    }

    private void clearAtThisRail(Map<RailRepairKey, ?> entries) {
        if (entries.isEmpty()) return;
        GlobalPos location = location();
        for (RailShape shape : SHAPES) entries.remove(new RailRepairKey(location, shape));
    }

    private RailRepairKey repairKey(RailShape shape) {
        return new RailRepairKey(location(), shape);
    }

    private GlobalPos location() {
        return GlobalPos.of(level.dimension(), blockPos.immutable());
    }

    private boolean railConnectionsReady(RailShape shape) {
        return switch (shape) {
            case NORTH_SOUTH -> connectionReady(blockPos.north(), false) && connectionReady(blockPos.south(), false);
            case EAST_WEST -> connectionReady(blockPos.west(), false) && connectionReady(blockPos.east(), false);
            case ASCENDING_EAST -> BaseRailBlock.isRail(level, blockPos.east().above()) && connectionReady(blockPos.west(), false);
            case ASCENDING_WEST -> BaseRailBlock.isRail(level, blockPos.west().above()) && connectionReady(blockPos.east(), false);
            case ASCENDING_NORTH -> BaseRailBlock.isRail(level, blockPos.north().above()) && connectionReady(blockPos.south(), false);
            case ASCENDING_SOUTH -> BaseRailBlock.isRail(level, blockPos.south().above()) && connectionReady(blockPos.north(), false);
            case SOUTH_EAST -> connectionReady(blockPos.south(), true) && connectionReady(blockPos.east(), true);
            case SOUTH_WEST -> connectionReady(blockPos.south(), true) && connectionReady(blockPos.west(), true);
            case NORTH_WEST -> connectionReady(blockPos.north(), true) && connectionReady(blockPos.west(), true);
            case NORTH_EAST -> connectionReady(blockPos.north(), true) && connectionReady(blockPos.east(), true);
        };
    }

    private boolean connectionReady(BlockPos pos, boolean required) {
        // RailState resolves a neighboring column at the same height, then above, then below.
        if (BaseRailBlock.isRail(schematic, pos)) return BaseRailBlock.isRail(level, pos);
        BlockPos upper = pos.above();
        if (BaseRailBlock.isRail(schematic, upper)) return BaseRailBlock.isRail(level, upper);
        BlockPos lower = pos.below();
        if (BaseRailBlock.isRail(schematic, lower)) return BaseRailBlock.isRail(level, lower);
        // A straight end may stand alone. A curve needs both arms, including existing track outside the projection.
        return !required || BaseRailBlock.isRail(level, pos) || BaseRailBlock.isRail(level, upper) || BaseRailBlock.isRail(level, lower);
    }

    private record RailRepairKey(GlobalPos location, RailShape requiredShape) {
        BlockPos pos() { return location.pos(); }
    }

    private static final class PendingRepair {
        private final RailShape shape;
        private Long startedAt;

        private PendingRepair(RailShape shape) {
            this.shape = shape;
        }
    }

    private static final class StableRepair {
        private final RailGuide guide;
        private Long since;

        private StableRepair(RailGuide guide) {
            this.guide = guide;
        }
    }
}
