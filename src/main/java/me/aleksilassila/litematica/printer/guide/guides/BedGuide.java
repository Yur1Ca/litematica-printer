package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.properties.BedPart;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;

/**
 * 床
 */
public class BedGuide extends Guide {
    public BedGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = requiredState.getValue(HORIZONTAL_FACING);
        BedPart bedPart = requiredState.getValue(BED_PART);
        // 只放置床尾，床头自动生成
        if (bedPart == BedPart.HEAD) {
            return Result.SKIP;
        }
        BlockPos head = blockPos.relative(facing);
        if (!level.hasChunk(head.getX() >> 4, head.getZ() >> 4)) return Result.SKIP;
        var plannedHead = schematic.getBlockState(head);
        var liveHead = level.getBlockState(head);
        if (plannedHead.getBlock() != requiredBlock
                || plannedHead.getValue(BED_PART) != BedPart.HEAD
                || plannedHead.getValue(HORIZONTAL_FACING) != facing
                || !liveHead.canBeReplaced()) {
            return Result.SKIP;
        }
        return Result.success(new Action().setLookDirection(facing));
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return Result.SKIP;
    }
}
