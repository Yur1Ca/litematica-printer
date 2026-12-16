package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.world.level.block.CocoaBlock;

/**
 * 可可豆
 */
public class CocoaGuide extends Guide {

    public CocoaGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        var cocoaFacing = getProperty(requiredState, CocoaBlock.FACING).orElseThrow();
        Action action = new Action().setSides(cocoaFacing);
        // 点击可替换的目标格时，原版按视角选择第一根可附着的原木。
        if (!action.clicksSupportBlock()) action.setLookDirection(cocoaFacing);
        return Result.success(action);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // AGE 由生长决定，环境决定 → 跳过
        return Result.SKIP;
    }
}
