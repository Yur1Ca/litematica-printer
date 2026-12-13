package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 门放置
 */
public class DoorGuide extends Guide {

    /**
     * 门的铰链侧：DOOR_HINGE
     */
    private final @Nullable DoorHingeSide doorHinge;

    /**
     * 门/床的上/下段：DOUBLE_BLOCK_HALF
     */
    private final @Nullable DoubleBlockHalf doubleBlockHalf;

    public DoorGuide(SchematicBlockContext context) {
        super(context);
        this.doorHinge = getProperty(requiredState, BlockStateProperties.DOOR_HINGE).orElse(null);
        this.doubleBlockHalf = getProperty(requiredState, BlockStateProperties.DOUBLE_BLOCK_HALF).orElse(null);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, DoorBlock.FACING).orElse(null);
        if (facing == null || doorHinge == null || doubleBlockHalf == null) return Result.PASS;

        // 只放置门的下半，上半由游戏自动生成
        if (doubleBlockHalf == DoubleBlockHalf.UPPER) return Result.PASS;

        BlockPos upperPos = blockPos.above();

        // Use the floor as the click target so the lateral hit offset is preserved.
        // Vanilla chooses RIGHT on a tie when the hit is toward clockwise(facing).
        // Supply a world-axis offset; dispatch scales it by 0.5 without rotating it.
        Direction hitSide = doorHinge == DoorHingeSide.RIGHT
                ? facing.getClockWise() : facing.getCounterClockWise();
        Vec3 hingeVec = new Vec3(hitSide.getStepX() * 0.25, 0, hitSide.getStepZ() * 0.25);

        // 检查左右方块占用情况，决定是否可以放置
        Direction left = facing.getCounterClockWise();
        Direction right = facing.getClockWise();
        BlockState leftState = level.getBlockState(blockPos.relative(left));
        BlockState leftUpperState = level.getBlockState(upperPos.relative(left));
        BlockState rightState = level.getBlockState(blockPos.relative(right));
        BlockState rightUpperState = level.getBlockState(upperPos.relative(right));

        int occupancy = (leftState.isCollisionShapeFullBlock(level, blockPos.relative(left)) ? -1 : 0)
                + (leftUpperState.isCollisionShapeFullBlock(level, upperPos.relative(left)) ? -1 : 0)
                + (rightState.isCollisionShapeFullBlock(level, blockPos.relative(right)) ? 1 : 0)
                + (rightUpperState.isCollisionShapeFullBlock(level, upperPos.relative(right)) ? 1 : 0);

        boolean isLeftDoor = leftState.getBlock() instanceof DoorBlock
                && getProperty(leftState, BlockStateProperties.DOUBLE_BLOCK_HALF).orElse(null) == DoubleBlockHalf.LOWER;
        boolean isRightDoor = rightState.getBlock() instanceof DoorBlock
                && getProperty(rightState, BlockStateProperties.DOUBLE_BLOCK_HALF).orElse(null) == DoubleBlockHalf.LOWER;

        if (resolveHinge(occupancy, isLeftDoor, isRightDoor, doorHinge) != doorHinge
                && !LitematicaUtils.canSetDoorHinge()) {
            // Do not fall through to DefaultGuide, which ignores the hinge.
            return Result.SKIP;
        }

        return Result.success(new Action().setSides(Direction.DOWN, hingeVec)
                .setLookDirection(facing).setRequiresSupport());
    }

    // Mirrors vanilla DoorBlock's neighbor precedence; the click decides only on a tie.
    static DoorHingeSide resolveHinge(int occupancy, boolean leftDoor, boolean rightDoor,
                                      DoorHingeSide hitHinge) {
        if ((!leftDoor || rightDoor) && occupancy <= 0) {
            if ((!rightDoor || leftDoor) && occupancy >= 0) {
                return hitHinge;
            }
            return DoorHingeSide.LEFT;
        }
        return DoorHingeSide.RIGHT;
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        // 铁门 / 铁活板门无法手动交互
        if (requiredState.is(Blocks.IRON_DOOR) || requiredState.is(Blocks.IRON_TRAPDOOR)) {
            return Result.SKIP;
        }
        if (!getProperty(requiredState, DoorBlock.FACING).equals(getProperty(currentState, DoorBlock.FACING))
                || !getProperty(requiredState, BlockStateProperties.DOOR_HINGE)
                .equals(getProperty(currentState, BlockStateProperties.DOOR_HINGE))) {
            return Result.SKIP;
        }
        // 开关状态不一致 → 右键点击切换
        if (!getProperty(requiredState, BlockStateProperties.OPEN).equals(getProperty(currentState, BlockStateProperties.OPEN))) {
            return Result.success(new ClickAction());
        }
        return Result.SKIP;
    }
}
