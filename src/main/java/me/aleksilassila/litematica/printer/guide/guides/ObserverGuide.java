package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 侦测器
 */
public class ObserverGuide extends Guide {

    public ObserverGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, ObserverBlock.FACING).orElseThrow();

        if (!Configs.Print.SAFELY_OBSERVER.getBooleanValue()) {
            return Result.success(placementAction(facing));
        }

        // 安全放置模式
        SchematicBlockContext input = context.offset(facing);          // 输入端（侦测面）
        SchematicBlockContext output = context.offset(facing.getOpposite()); // 输出端（红点面）

        // 获取输入端方块需要忽略的属性
        List<Property<?>> inputPropertiesToIgnore = new ArrayList<>();
        if (input.requiredState.getBlock() instanceof WallBlock) {
            BlockStateUtils.getWallFacingProperty(facing.getOpposite()).ifPresent(inputPropertiesToIgnore::add);
        }
        if (input.requiredState.getBlock() instanceof CrossCollisionBlock) {
            BlockStateUtils.getCrossCollisionBlock(facing.getOpposite()).ifPresent(inputPropertiesToIgnore::add);
        }

        BlockMatchResult inputState = compareInput(input, inputPropertiesToIgnore.toArray(new Property<?>[0]));
        if (inputState != BlockMatchResult.CORRECT) {
            if (inputState != BlockMatchResult.WRONG_STATE && !output.requiredState.isAir()
                    && output.currentState.isAir() && input.requiredState.getBlock() instanceof WallBlock) {
                return Result.success(placementAction(facing).setCooldownTicksOverride(2));
            }
            // Completing a face-to-face pair would start an observer clock, even with air behind it.
            boolean facingPair = input.requiredState.is(Blocks.OBSERVER)
                    && input.requiredState.getValue(ObserverBlock.FACING) == facing.getOpposite();
            return waitFor(facingPair ? "facing_pair" : "input", input);
        }

        SchematicBlockContext blocker = findChainBlocker(input);
        if (blocker != null) {
            return waitFor(blocker.blockPos.equals(blockPos) ? "cycle" : "chain", blocker);
        }
        if (BlockMatchResult.compare(output) != BlockMatchResult.CORRECT) {
            // 侦测器隔空激活活塞检查
            for (Direction direction : Direction.values()) {
                if (direction == facing) continue;
                SchematicBlockContext offset = output.offset(direction);
                if (offset.requiredState.getBlock() instanceof PistonBaseBlock && !offset.currentState.isAir()) {
                    return waitFor("output_piston", offset);
                }
            }
        }

        return Result.success(placementAction(facing));
    }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return waitFor("observer_state", context);
    }

    private Result waitFor(String reason, SchematicBlockContext blocker) {
        if (PrinterDebug.OBSERVER_WAIT.sample()) {
            PrinterDebug.log("observer wait pos={} facing={} reason={} blocker={} required={} actual={}",
                    blockPos, requiredState.getValue(ObserverBlock.FACING), reason, blocker.blockPos,
                    blocker.requiredState, blocker.currentState);
        }
        return Result.SKIP;
    }

    private static BlockMatchResult compareInput(SchematicBlockContext input, Property<?>... ignored) {
        // Cave air needs no placement. Do not treat unloaded/void cells or replaceable blocks as ready.
        if (input.requiredState.is(Blocks.AIR) && input.currentState.is(Blocks.CAVE_AIR)
                || input.requiredState.is(Blocks.CAVE_AIR) && input.currentState.is(Blocks.AIR)) {
            return BlockMatchResult.CORRECT;
        }
        return BlockMatchResult.compare(input, ignored);
    }

    private static Action placementAction(Direction facing) {
        return new Action()
                .setLookDirection(facing)
                .setNeedWaitModifyLook();
    }

    static boolean isObserverInputChainReady(SchematicBlockContext start) {
        return compareInput(start) == BlockMatchResult.CORRECT && findChainBlocker(start) == null;
    }

    private static @Nullable SchematicBlockContext findChainBlocker(SchematicBlockContext start) {

        Set<BlockPos> visited = new HashSet<>();
        SchematicBlockContext temp = start;
        while (temp.requiredState.getBlock() instanceof ObserverBlock) {
            if (!visited.add(temp.blockPos)) {
                return null;
            }
            Direction tempFacing = BlockStateUtils.getProperty(temp.requiredState, ObserverBlock.FACING).orElse(null);
            if (tempFacing == null) {
                return temp;
            }
            SchematicBlockContext offset = temp.offset(tempFacing);
            if (compareInput(offset) != BlockMatchResult.CORRECT) {
                return offset;
            }
            temp = offset;
        }
        return fallingSupportBlocker(temp);
    }

    /** Matching air below sand is not support; check the terminal input even when output already matches. */
    private static @Nullable SchematicBlockContext fallingSupportBlocker(SchematicBlockContext start) {
        SchematicBlockContext current = start;
        while (current.requiredState.getBlock() instanceof FallingBlock
                || current.currentState.getBlock() instanceof FallingBlock) {
            if (current.blockPos.getY() <= current.level.getMinY()) return current;
            BlockPos pos = current.blockPos.below();
            if (!current.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return current;
            SchematicBlockContext below = current.offset(Direction.DOWN);
            var runtime = me.aleksilassila.litematica.printer.runtime.RuntimeAccess.currentOrNull();
            if (FallingBlock.isFree(below.currentState) || !below.currentState.getFluidState().isEmpty()
                    || runtime != null && runtime.interactionUtils().isBreakPending(pos)) return below;
            // Natural terrain can be a real support even when omitted from the schematic.
            // Extra-block removal would make that support unstable.
            if (below.requiredState.isAir()) {
                if (Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()) return below;
            } else if (BlockMatchResult.compare(below) != BlockMatchResult.CORRECT) {
                return below;
            }
            current = below;
        }
        return null;
    }
}
