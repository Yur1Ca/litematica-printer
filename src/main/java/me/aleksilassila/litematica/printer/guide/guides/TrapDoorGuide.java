package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;
import java.util.EnumMap;
import java.util.Map;

/**
 * 活板门
 */
public class TrapDoorGuide extends Guide {

    public TrapDoorGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, TrapDoorBlock.FACING).orElse(null);
        Half half = getProperty(requiredState, TrapDoorBlock.HALF).orElse(Half.BOTTOM);
        if (facing == null) return Result.SKIP;

        Map<Direction, Vec3> sides = new EnumMap<>(Direction.class);
        sides.put(half == Half.TOP ? Direction.UP : Direction.DOWN, Vec3.ZERO);
        // On a horizontal face vanilla uses the clicked face as the facing, not yaw.
        if (!me.aleksilassila.litematica.printer.config.Configs.Print.PLACE_IN_AIR.getBooleanValue()) {
            sides.put(facing.getOpposite(), new Vec3(0, half == Half.TOP ? 0.75 : -0.75, 0));
        }
        return Result.success(new Action().setSides(sides).setLookDirection(facing.getOpposite()));
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // This geometry-only guide must never hand a wrong-state trapdoor to the
        // destructive default fallback. Redstone, water, and iron are protected.
        if (requiredState.is(Blocks.IRON_TRAPDOOR)
                || currentState.getValue(BlockStateProperties.POWERED)
                || requiredState.getValue(BlockStateProperties.POWERED)
                || !currentState.getFluidState().isEmpty()
                || !requiredState.getFluidState().isEmpty()) return Result.SKIP;
        if (requiredState.getValue(TrapDoorBlock.FACING) != currentState.getValue(TrapDoorBlock.FACING)
                || requiredState.getValue(TrapDoorBlock.HALF) != currentState.getValue(TrapDoorBlock.HALF)) {
            return Result.SKIP;
        }
        // 开关状态不一致 → 右键点击切换
        if (!getProperty(requiredState, TrapDoorBlock.OPEN)
                .equals(getProperty(currentState, BlockStateProperties.OPEN))) {
            return Result.success(new ClickAction());
        }
        return Result.SKIP;
    }
}
