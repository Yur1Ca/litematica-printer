package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.properties.BedPart;

/**
 * 床
 */
public class BedGuide extends Guide {
    public BedGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, BedBlock.FACING).orElseThrow();
        BedPart bedPart = getProperty(requiredState, BedBlock.PART).orElseThrow();
        // 只放置床尾，床头自动生成
        if (bedPart == BedPart.HEAD) {
            return Result.SKIP;
        }
        BlockPos head = blockPos.relative(facing);
        if (!level.hasChunk(head.getX() >> 4, head.getZ() >> 4)) return Result.SKIP;
        var plannedHead = schematic.getBlockState(head);
        var liveHead = level.getBlockState(head);
        if (plannedHead.getBlock() != requiredBlock
                || plannedHead.getValue(BedBlock.PART) != BedPart.HEAD
                || plannedHead.getValue(BedBlock.FACING) != facing
                || !liveHead.canBeReplaced() || !liveHead.getFluidState().isEmpty()) {
            return Result.SKIP;
        }
        return Result.success(new Action().setLookDirection(facing));
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return Result.SKIP;
    }
}
