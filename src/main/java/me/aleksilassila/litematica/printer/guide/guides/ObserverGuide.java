package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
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
            if (input.requiredState.getBlock() instanceof FallingBlock) return waitFor("falling_support", blocker);
            return waitFor(blocker.blockPos.equals(blockPos) ? "cycle" : "chain", blocker);
        }
        if (BlockMatchResult.compare(output) != BlockMatchResult.CORRECT) {
            // 侦测器隔空激活活塞检查
            for (Direction direction : Direction.values()) {
                if (direction == facing) continue;
                SchematicBlockContext offset = output.offset(direction);
                if (offset.requiredState.getBlock() instanceof PistonBaseBlock && !offset.currentState.isAir()) {
                    if (direction == facing.getOpposite() && canStartStraightChain(input, output, offset)) continue;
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

    private boolean canStartStraightChain(SchematicBlockContext input, SchematicBlockContext output,
                                          SchematicBlockContext piston) {
        // The same-facing follower must wait for us. Placing it later on our output
        // cannot update the clear sensing face on the opposite side.
        return output.requiredState.equals(requiredState) && !requiredState.getValue(ObserverBlock.POWERED)
                && piston.currentState.equals(piston.requiredState)
                && isKnownAir(input) && isKnownAir(context) && isKnownAir(output);
    }

    private static boolean isKnownAir(SchematicBlockContext context) {
        return context.currentState.is(Blocks.AIR) || context.currentState.is(Blocks.CAVE_AIR);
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
        if (!(start.requiredState.getBlock() instanceof ObserverBlock)) return fallingSupportBlocker(start);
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

    private static @Nullable SchematicBlockContext fallingSupportBlocker(SchematicBlockContext input) {
        if (!(input.currentState.getBlock() instanceof FallingBlock)) return null;
        if (!input.level.hasChunk(input.blockPos.getX() >> 4, input.blockPos.getZ() >> 4)) return input;
        var runtime = RuntimeAccess.currentOrNull();
        var current = input;
        while (current.currentState.getBlock() instanceof FallingBlock) {
            if (current.blockPos.getY() <= current.level.getMinY()) return current;
            var below = current.offset(Direction.DOWN);
            // 原版允许含水的实体支撑。投影以外的地形也可承重，但不能依赖待拆的方块。
            if (FallingBlock.isFree(below.currentState)
                    || runtime != null && runtime.interactionUtils().isBreakPending(below.blockPos)) return below;
            if (below.requiredState.isAir()) {
                if (Configs.Print.BREAK_EXTRA_BLOCK.getBooleanValue()
                        && LitematicaUtils.isSchematicBlock(below.blockPos)
                        && ConfigUtils.isPositionInSelectionRange(below.client.player, below.blockPos,
                                Configs.Print.PRINT_SELECTION_TYPE)) return below;
            } else if (below.requiredState.is(Blocks.REDSTONE_WIRE)) {
                // 支撑位置只要求接线形状正确，信号强度会随电路变化。
                if (!BlockMatchResult.matchesPlacementConfirmation(below.requiredState, below.currentState)) return below;
            } else if (BlockMatchResult.compare(below) != BlockMatchResult.CORRECT) {
                var signal = deviceSignal(below.requiredState.getBlock());
                if (signal == null || !statesEqualIgnoreProperties(below.requiredState, below.currentState, signal)) return below;
            }
            current = below;
        }
        return null;
    }
}
