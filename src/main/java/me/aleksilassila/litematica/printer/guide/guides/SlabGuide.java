package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * 台阶
 */
public class SlabGuide extends Guide {

    /** 台阶类型：SLAB_TYPE（从 requiredState 提取） */
    private final SlabType slabType;

    public SlabGuide(SchematicBlockContext context) {
        super(context);
        this.slabType = getProperty(requiredState, SlabBlock.TYPE).orElseThrow();
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        // 双层缺失时先铺下半砖，已有半砖的合并由 onBuildActionWrongState 处理。
        var sides = PrinterUtils.getSlabSides(level, blockPos, slabType, slabType == SlabType.DOUBLE);
        Action action = new Action();
        if (action.clicksSupportBlock()) {
            // 点击同材半砖的缺口会合并支撑格，原版不会把物品放进目标格。
            SlabType firstHalf = slabType == SlabType.TOP ? SlabType.TOP : SlabType.BOTTOM;
            Direction side = firstHalf == SlabType.TOP ? Direction.UP : Direction.DOWN;
            var support = level.getBlockState(blockPos.relative(side));
            if (support.is(requiredBlock) && support.getValue(SlabBlock.TYPE) == firstHalf) {
                sides.remove(side);
            }
        }
        return Result.success(action.setSides(sides));
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {

        // DOUBLE：在已有单层台阶上点击另一面来合并成双层
        // 使用 ClickAction 直接点击方块本身，因为普通 Action 的 getValidSide
        // 会检查相邻方块是否可点击——台阶上方通常是空气，UP 面会被过滤掉
        if (slabType == SlabType.DOUBLE) {
            if (currentState.hasProperty(SlabBlock.TYPE)) {
                SlabType current = getProperty(currentState, SlabBlock.TYPE).orElse(SlabType.BOTTOM);
                if (current == SlabType.DOUBLE) return Result.SKIP;
                // 点击面应该是当前台阶的「缺失面」：BOTTOM 台阶缺上方 → 点 UP，TOP 台阶缺下方 → 点 DOWN
                Direction clickFace = current == SlabType.BOTTOM ? Direction.UP : Direction.DOWN;
                return Result.success(new ClickAction()
                        .setSides(clickFace)
                        .setItem(requiredBlock.asItem()));
            }
        }

        return Result.SKIP;
    }
}
