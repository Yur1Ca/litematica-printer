package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * 攀爬植物
 */
public class ClimbingPlantGuide extends Guide {

    public ClimbingPlantGuide(SchematicBlockContext context) {
        super(context);
    }

    public static boolean isStemLeaf(BlockState goal, BlockState actual) {
        return goal.is(Blocks.BIG_DRIPLEAF_STEM) && actual.is(Blocks.BIG_DRIPLEAF)
                && goal.getValue(BlockStateProperties.HORIZONTAL_FACING) == actual.getValue(BlockStateProperties.HORIZONTAL_FACING);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        if (requiredState.is(Blocks.BIG_DRIPLEAF_STEM)) {
            var above = schematic.getBlockState(blockPos.above());
            if (!above.is(Blocks.BIG_DRIPLEAF_STEM) && !above.is(Blocks.BIG_DRIPLEAF)) return Result.SKIP;
            var facing = requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING);
            // 叠放会继承下方叶片或茎的朝向，转动视角只能决定第一片的朝向。
            var below = level.getBlockState(blockPos.below());
            if ((below.is(Blocks.BIG_DRIPLEAF) || below.is(Blocks.BIG_DRIPLEAF_STEM))
                    && below.getValue(BlockStateProperties.HORIZONTAL_FACING) != facing
                    && LitematicaUtils.usePrecisionPlacement(blockPos, requiredState) == null) return Result.SKIP;
            var action = new Action().setItem(Items.BIG_DRIPLEAF).setLookDirection(facing.getOpposite());
            if (action.clicksSupportBlock()) action.setShift();
            return Result.success(action);
        }
        if (requiredBlock instanceof net.minecraft.world.level.block.CaveVinesBlock
                || requiredBlock instanceof net.minecraft.world.level.block.CaveVinesPlantBlock) {
            return Result.success(new Action().setItem(Items.GLOW_BERRIES).setRequiresSupport());
        }
        if (requiredBlock instanceof net.minecraft.world.level.block.WeepingVinesBlock
                || requiredBlock instanceof net.minecraft.world.level.block.WeepingVinesPlantBlock) {
            return Result.success(new Action().setItem(Items.WEEPING_VINES).setRequiresSupport());
        }
        if (requiredBlock instanceof net.minecraft.world.level.block.TwistingVinesBlock
                || requiredBlock instanceof net.minecraft.world.level.block.TwistingVinesPlantBlock) {
            return Result.success(new Action().setItem(Items.TWISTING_VINES).setRequiresSupport());
        }
        return Result.SKIP;
    }

    @Override
    protected Result onBuildActionWrongBlock(BlockMatchResult state) {
        if (requiredBlock == Blocks.TWISTING_VINES_PLANT && currentBlock == Blocks.TWISTING_VINES
                || requiredBlock == Blocks.WEEPING_VINES_PLANT && currentBlock == Blocks.WEEPING_VINES
                || requiredBlock == Blocks.CAVE_VINES_PLANT && currentBlock == Blocks.CAVE_VINES) {
            return Result.SKIP;
        }
        return Result.PASS;
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        if ((requiredBlock instanceof net.minecraft.world.level.block.WeepingVinesBlock
                || requiredBlock instanceof net.minecraft.world.level.block.TwistingVinesBlock
                || requiredBlock instanceof net.minecraft.world.level.block.CaveVinesBlock)
                && requiredState.getValue(net.minecraft.world.level.block.GrowingPlantHeadBlock.AGE) == 25
                && currentState.getValue(net.minecraft.world.level.block.GrowingPlantHeadBlock.AGE) < 25) {
            return Result.success(new me.aleksilassila.litematica.printer.printer.action.ClickAction().setItem(Items.SHEARS));
        }
        return Result.SKIP;
    }
}
