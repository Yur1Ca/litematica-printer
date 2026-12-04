package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RedstoneSide;

/**
 * 红石线
 */
public class RedstoneWireGuide extends Guide {
    public RedstoneWireGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return canToggleIsolatedWire(context, currentState)
                ? Result.success(new ClickAction().setItem(Items.AIR))
                : Result.SKIP;
    }

    public static boolean canToggleIsolatedWire(SchematicBlockContext context, BlockState observed) {
        BlockState goal = context.requiredState;
        if (!observed.is(goal.getBlock())) return false;
        boolean toDot = allSides(goal, RedstoneSide.NONE) && allSides(observed, RedstoneSide.SIDE);
        boolean toCross = allSides(goal, RedstoneSide.SIDE) && allSides(observed, RedstoneSide.NONE);
        if (!toDot && !toCross) return false;

        var level = context.level;
        var pos = context.blockPos;
        var above = pos.above();
        var dot = Blocks.REDSTONE_WIRE.defaultBlockState();
        // An UP shape update runs vanilla's right-click connection calculation. Only an isolated wire stays a dot.
        return dot.updateShape(level, level, pos, Direction.UP, above, level.getBlockState(above), level.getRandom()) == dot;
    }

    private static boolean allSides(BlockState state, RedstoneSide value) {
        return state.getValue(BlockStateProperties.NORTH_REDSTONE) == value
                && state.getValue(BlockStateProperties.EAST_REDSTONE) == value
                && state.getValue(BlockStateProperties.SOUTH_REDSTONE) == value
                && state.getValue(BlockStateProperties.WEST_REDSTONE) == value;
    }
}
