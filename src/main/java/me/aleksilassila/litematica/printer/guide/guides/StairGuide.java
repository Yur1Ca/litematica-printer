package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.Vec3;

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
        return statesEqualIgnoreProperties(requiredState, currentState, StairBlock.SHAPE, BlockStateProperties.WATERLOGGED)
                ? Result.SKIP : Result.PASS;
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, StairBlock.FACING).orElse(null);
        Half half = getProperty(requiredState, StairBlock.HALF).orElse(null);
        if (facing == null || half == null) return Result.PASS;

        Action action = new Action().setLookDirection(facing);
        Direction vertical = half == Half.TOP ? Direction.UP : Direction.DOWN;
        if (!action.clicksSupportBlock()) return Result.success(action.setSides(vertical));

        // 保留原来的两个支撑面及优先级，其余侧面只作备选。楼梯朝向由视角决定。
        if (half == Half.TOP) action.setSides(vertical, facing.getOpposite());
        else action.setSides(facing, vertical);
        Vec3 lateral = new Vec3(0, half == Half.TOP ? 0.75 : -0.75, 0);
        for (Direction side : Direction.Plane.HORIZONTAL) action.getSides().put(side, lateral);
        return Result.success(action);
    }
}
