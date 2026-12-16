package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.phys.Vec3;

/**
 * 藤蔓/发光地衣
 */
public class VineGuide extends Guide {

    public VineGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        return placeOnAttachedFace(false);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return placeOnAttachedFace(true);
    }

    private Result placeOnAttachedFace(boolean extending) {
        Action action = null;
        for (Direction direction : Direction.values()) {
            if (!MultifaceBlock.hasFace(requiredState, direction)
                    || extending && MultifaceBlock.hasFace(currentState, direction)) continue;
            if (!MultifaceBlock.canAttachTo(level, blockPos, direction)) {
                // 悬挂藤蔓也可以沿上方已有的同一面向下延伸。
                if (!(requiredBlock instanceof VineBlock) || !direction.getAxis().isHorizontal()) continue;
                var above = level.getBlockState(blockPos.above());
                if (!above.is(requiredBlock) || !MultifaceBlock.hasFace(above, direction)) continue;
            }
            if (action == null) {
                action = new Action().setSides(direction);
                if (!action.clicksSupportBlock()) return Result.success(action.setLookDirection(direction));
                action.setShift();
            } else {
                action.getSides().put(direction, Vec3.ZERO);
            }
        }
        return action == null ? Result.SKIP : Result.success(action);
    }
}
