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
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;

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

        Direction vertical = half == Half.TOP ? Direction.UP : Direction.DOWN;
        Action action = new Action().setSides(vertical).setLookDirection(facing.getOpposite());
        if (action.clicksSupportBlock()) {
            // 优先使用原来的上下支撑。侧放时由点击面决定朝向。
            action.getSides().put(facing.getOpposite(), new Vec3(0, half == Half.TOP ? 0.75 : -0.75, 0));
        }
        return Result.success(action);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // A hand toggle changes OPEN only and preserves any water in the trapdoor.
        if (requiredState.is(Blocks.IRON_TRAPDOOR)
                || requiredState.getValue(TrapDoorBlock.FACING) != currentState.getValue(TrapDoorBlock.FACING)
                || requiredState.getValue(TrapDoorBlock.HALF) != currentState.getValue(TrapDoorBlock.HALF)) {
            return Result.SKIP;
        }
        if (!requiredState.getValue(TrapDoorBlock.OPEN).equals(currentState.getValue(TrapDoorBlock.OPEN))) {
            return Result.success(new ClickAction());
        }
        return Result.SKIP;
    }
}
