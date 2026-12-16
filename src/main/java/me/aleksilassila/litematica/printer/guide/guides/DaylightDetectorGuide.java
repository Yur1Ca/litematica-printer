package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.world.level.block.DaylightDetectorBlock;

/**
 * 阳光探测器交互指南
 */
public class DaylightDetectorGuide extends Guide {

    public DaylightDetectorGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        boolean requiredInverted = getProperty(requiredState, DaylightDetectorBlock.INVERTED).orElseThrow();
        boolean currentInverted = getProperty(currentState, DaylightDetectorBlock.INVERTED).orElseThrow();

        // 原版切换反转模式后会按现场光照重新计算信号强度。
        if (requiredInverted != currentInverted) {
            return Result.success(new ClickAction());
        }
        return Result.SKIP;
    }
}
