package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.world.level.block.LeverBlock;

/**
 * 拉杆
 */
public class LeverGuide extends Guide {

    public LeverGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // 右键只能切换电源，安装面或朝向不符时可能接通另一条线路。
        if (currentState.cycle(LeverBlock.POWERED).equals(requiredState)) {
            return Result.success(new ClickAction());
        }
        return Result.SKIP;
    }
}
