package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.item.Items;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.Blocks;

/**
 * 下界传送门
 */
public class NetherPortalGuide extends Guide {

    public NetherPortalGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction.Axis requiredAxis = getProperty(requiredState, NetherPortalBlock.AXIS)
                .orElse(Direction.Axis.X);
        if (hasEmptyFrameOnAxis(level, blockPos, requiredAxis)) {
            return Result.success(new Action()
                    .setItems(Items.FIRE_CHARGE, Items.FLINT_AND_STEEL)
                    .setSides(Direction.DOWN)
                    .setRequiresSupport());
        }
        return Result.SKIP;
    }

    /**
     * Vanilla findEmptyPortalShape also searches the perpendicular axis.
     * Validate the requested plane, then reject already active/partial portal
     * cells within its interior. The ignition target must be on the floor.
     */
    static boolean hasEmptyFrameOnAxis(BlockGetter level, BlockPos pos, Direction.Axis axis) {
        if (!axis.isHorizontal() || !level.getBlockState(pos.below()).is(Blocks.OBSIDIAN)
                || !PortalShape.findAnyShape(level, pos, axis).isValid()) return false;
        Direction horizontal = axis == Direction.Axis.X ? Direction.EAST : Direction.SOUTH;
        BlockPos first = pos;
        for (int i = 0; i < 21; i++) {
            BlockPos neighbor = first.relative(horizontal.getOpposite());
            if (level.getBlockState(neighbor).is(Blocks.OBSIDIAN)) break;
            first = neighbor;
        }
        int width = 0;
        while (width <= 21 && !level.getBlockState(first.relative(horizontal, width)).is(Blocks.OBSIDIAN)) width++;
        if (width < 2 || width > 21) return false;
        for (int y = 0; y <= 21; y++) {
            boolean top = true;
            for (int x = 0; x < width; x++) {
                var cell = level.getBlockState(first.relative(horizontal, x).above(y));
                if (cell.is(Blocks.NETHER_PORTAL)) return false;
                if (!cell.is(Blocks.OBSIDIAN)) top = false;
            }
            if (top) return y >= 3;
        }
        return false;
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return Result.SKIP;
    }
}
