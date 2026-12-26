package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.phys.Vec3;

/**
 * 藤蔓、发光地衣、树脂团和幽匿脉络共用附着面。只有藤蔓能沿上方同向的藤蔓向下延伸。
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
        if (hasUnwantedFace()) {
            // DefaultGuide 忽略带六面方向属性的方块，多出来的面无法靠继续贴放消除，需直接走自动破坏。
            if (Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue()
                    && InteractionUtils.canBreakBlock(blockPos)
                    && InteractionUtils.breakRestriction(currentState)) {
                InteractionUtils.getRuntime().add(context);
            }
            return Result.SKIP;
        }
        return placeOnAttachedFace(true);
    }

    private boolean hasUnwantedFace() {
        for (Direction direction : Direction.values()) {
            if (MultifaceBlock.hasFace(currentState, direction)
                    && !MultifaceBlock.hasFace(requiredState, direction)) {
                return true;
            }
        }
        return false;
    }

    private Result placeOnAttachedFace(boolean extending) {
        Action attachedAction = null;
        Action hangingAction = null;
        for (Direction direction : Direction.values()) {
            if (!MultifaceBlock.hasFace(requiredState, direction)
                    || extending && MultifaceBlock.hasFace(currentState, direction)) continue;
            if (MultifaceBlock.canAttachTo(level, blockPos, direction)) {
                // 存在实体支撑面时始终点击支撑方块，避免空置点击可替换格导致原版按玩家视角贴错面。
                if (attachedAction == null) {
                    attachedAction = new Action().setSides(direction).setRequiresSupport().setShift();
                } else {
                    attachedAction.getSides().put(direction, Vec3.ZERO);
                }
            } else if (requiredBlock instanceof VineBlock && direction.getAxis().isHorizontal()) {
                // 悬挂藤蔓也可以沿上方已有的同一面向下延伸。
                var above = level.getBlockState(blockPos.above());
                if (!above.is(requiredBlock) || !MultifaceBlock.hasFace(above, direction)) continue;
                if (hangingAction == null) {
                    hangingAction = new Action().setSides(direction);
                    if (!hangingAction.clicksSupportBlock()) {
                        hangingAction.setLookDirection(direction);
                    } else {
                        hangingAction.setShift();
                    }
                } else if (hangingAction.clicksSupportBlock()) {
                    hangingAction.getSides().put(direction, Vec3.ZERO);
                }
            }
        }
        if (attachedAction != null) return Result.success(attachedAction);
        return hangingAction == null ? Result.SKIP : Result.success(hangingAction);
    }
}
