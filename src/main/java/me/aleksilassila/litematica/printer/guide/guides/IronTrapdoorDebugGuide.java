package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.IronTrapdoorDebugAction;
import net.minecraft.world.level.block.Blocks;

public final class IronTrapdoorDebugGuide extends Guide {
    public IronTrapdoorDebugGuide(SchematicBlockContext context) { super(context); }

    @Override protected boolean canExecute() {
        return requiredState.is(Blocks.IRON_TRAPDOOR);
    }

    @Override protected Result onBuildActionWrongState(BlockMatchResult state) {
        if (!IronTrapdoorDebugAction.allowed(client.player)) return Result.PASS;
        if (!IronTrapdoorDebugAction.canTarget(context)) return Result.SKIP;
        var property = IronTrapdoorDebugAction.nextProperty(requiredState, currentState);
        if (property == null || !IronTrapdoorDebugAction.retryAllowed(context)) return Result.SKIP;
        return Result.success(new IronTrapdoorDebugAction(property, currentState, requiredState));
    }
}
