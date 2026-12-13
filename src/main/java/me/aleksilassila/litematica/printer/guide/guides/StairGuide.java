package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * 楼梯
 */
public class StairGuide extends Guide {

    public StairGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // Neighbours determine the corner. Placing the same stairs again cannot change it.
        return requiredState.setValue(StairBlock.SHAPE, currentState.getValue(StairBlock.SHAPE)).equals(currentState)
                ? Result.SKIP : Result.PASS;
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, StairBlock.FACING).orElse(null);
        Half half = getProperty(requiredState, StairBlock.HALF).orElse(null);
        if (facing == null || half == null) return Result.PASS;

        Map<Direction, Vec3> sides = new HashMap<>();
        Direction vertical = half == Half.TOP ? Direction.UP : Direction.DOWN;
        sides.put(vertical, Vec3.ZERO);
        // Vertical clicks determine the half by their face; lateral clicks use height.
        // Leave the configured support-free placement path intact.
        if (!me.aleksilassila.litematica.printer.config.Configs.Print.PLACE_IN_AIR.getBooleanValue()) {
            Vec3 lateral = new Vec3(0, half == Half.TOP ? 0.75 : -0.75, 0);
            for (Direction side : Direction.Plane.HORIZONTAL) sides.put(side, lateral);
        }
        return Result.success(new Action().setSides(sides).setLookDirection(facing));
    }
}
