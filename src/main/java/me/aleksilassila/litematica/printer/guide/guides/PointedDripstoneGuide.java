package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;

import static net.minecraft.world.level.block.PointedDripstoneBlock.THICKNESS;
import static net.minecraft.world.level.block.PointedDripstoneBlock.TIP_DIRECTION;

public final class PointedDripstoneGuide extends Guide {
    public PointedDripstoneGuide(SchematicBlockContext context) { super(context); }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        // 含水目标跳过了通用存活检查。原版支撑不足时会改用相反方向。
        if (isWaterBlock(requiredState) && !requiredState.canSurvive(level, blockPos)) return Result.SKIP;
        var direction = requiredState.getValue(TIP_DIRECTION);
        var other = level.getBlockState(blockPos.relative(direction));
        if (!other.is(requiredBlock) || other.getValue(TIP_DIRECTION) == direction) return Result.PASS;

        // 原版在放置第二个相向尖端时按潜行决定是否合并。借用对面的尖端可避开交互支撑。
        var action = new Action().setLookDirection(direction.getOpposite());
        return switch (requiredState.getValue(THICKNESS)) {
            case TIP -> Result.success(action.setShift());
            case TIP_MERGE -> Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue()
                    ? Result.SKIP : Result.success(action.setSides(direction));
            default -> Result.PASS;
        };
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // 对面的尖端尚未放置时，第一个尖端还无法合并。
        var direction = requiredState.getValue(TIP_DIRECTION);
        return switch (requiredState.getValue(THICKNESS)) {
            case TIP_MERGE -> currentState.getValue(TIP_DIRECTION) == direction
                    && !level.getBlockState(blockPos.relative(direction)).is(requiredBlock) ? Result.SKIP : Result.PASS;
            default -> Result.PASS;
        };
    }
}
