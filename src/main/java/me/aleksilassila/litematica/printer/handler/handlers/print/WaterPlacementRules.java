package me.aleksilassila.litematica.printer.handler.handlers.print;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.guides.ClimbingPlantGuide;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
//#if MC >= 260300
//$$ import net.minecraft.tags.BlockTags;
//#endif
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

import java.util.function.BooleanSupplier;

/** Stateless ice support, timing and placement rules. The task owns all acknowledgements. */
final class WaterPlacementRules {
    private WaterPlacementRules() {}

    private static final int STALL_PADDING_TICKS = 8;
    static final int MIN_STALL_TICKS = 12;
    private static final int MAX_STALL_TICKS = 40;

    static int getStallLimit(ClientLevel level, BlockState currentState, BlockPos pos) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return MIN_STALL_TICKS;
        }
        float progressPerTick = currentState.getDestroyProgress(player, level, pos);
        if (progressPerTick <= 0.0F) {
            return MIN_STALL_TICKS;
        }
        int estimatedTicks = (int) Math.ceil(1.0F / progressPerTick);
        return Math.max(MIN_STALL_TICKS, Math.min(MAX_STALL_TICKS, estimatedTicks + STALL_PADDING_TICKS));
    }

    static WaterStageResolver.Observation observe(
            WaterTaskStage stage,
            BlockPos pos,
            ClientLevel level,
            BlockState requiredState,
            BlockState currentState
    ) {
        if (isWorkflowComplete(requiredState, currentState)) {
            return WaterStageResolver.Observation.COMPLETE;
        }
        if (BlockStateUtils.isCorrectWaterLevel(requiredState, currentState)) {
            return WaterStageResolver.Observation.WATER_READY;
        }
        if ((stage == WaterTaskStage.WAIT_FINAL_CONFIRM || stage == WaterTaskStage.WAIT_FINAL_CHANGE)
                && isDryWaterloggedBlock(requiredState, currentState)) {
            return WaterStageResolver.Observation.DRY_FINAL_BLOCK;
        }
        if (!canIceBecomeWaterSource(level, pos)) {
            return WaterStageResolver.Observation.WITHOUT_WATER_SUPPORT;
        }
        if (currentState.getBlock() instanceof IceBlock) {
            return WaterStageResolver.Observation.ICE;
        }
        if (BlockStateUtils.isReplaceable(currentState)) {
            return WaterStageResolver.Observation.REPLACEABLE_WITH_SUPPORT;
        }
        return WaterStageResolver.Observation.BLOCKED;
    }

    @SuppressWarnings("deprecation")
    static boolean canFormNaturalSource(ClientLevel level, BlockPos pos, BlockState current) {
        BlockState below = level.getBlockState(pos.below());
        if (!below.isSolid() && !isWaterSource(below)) return false;
        int sources = 0;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos neighbour = pos.relative(side);
            BlockState state = level.getBlockState(neighbour);
            if (!isWaterSource(state) || Shapes.mergedFaceOccludes(current.getCollisionShape(level, pos),
                    state.getCollisionShape(level, neighbour), side)) continue;
            if (++sources == 2) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWaterSource(BlockState state) {
        var fluid = state.getFluidState();
        //#if MC >= 260400
        //$$ return fluid.isSourceOfType(Fluids.WATER);
        //#else
        return fluid.isSource() && fluid.getType().isSame(Fluids.WATER);
        //#endif
    }

    static boolean isCandidate(SchematicBlockContext context) {
        if (!BlockStateUtils.isWaterBlock(context.requiredState)
                || context.client.gameMode == null
                || context.client.gameMode.getPlayerMode().isCreative()
                || shouldSkipWaterloggedTarget(context.requiredState)
                || !Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue()
                || isWorkflowComplete(context.requiredState, context.currentState)) {
            return false;
        }
        if (context.currentState.getBlock() instanceof IceBlock) {
            return true;
        }
        return isWaterloggedTarget(context.requiredState)
                || BlockStateUtils.isReplaceable(context.currentState);
    }

    static boolean canIceBecomeWaterSource(ClientLevel level, BlockPos pos) {
        return !level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos)
                && supportsIceWater(level.getBlockState(pos.below()));
    }

    static boolean canReachIceFace(LocalPlayer player, BlockPos support, Direction face) {
        // Ice always clicks the shared face center. The server's extra block-box allowance
        // does not mean that this point is within the player's actual reach.
        double reach = player.blockInteractionRange();
        Vec3 hit = Vec3.atCenterOf(support).relative(face, 0.5D);
        return player.getEyePosition().distanceToSqr(hit) <= reach * reach;
    }

    @SuppressWarnings("deprecation")
    static boolean supportsIceWater(BlockState belowState) {
        // Match IceBlock.playerDestroy: collision and contained fluid do not imply water support.
        //#if MC >= 260300
        //$$ return belowState.is(BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE) || belowState.liquid();
        //#else
        return belowState.blocksMotion() || belowState.liquid();
        //#endif
    }

    static boolean shouldSkipWaterloggedTarget(BlockState requiredState) {
        return Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue() && isWaterloggedTarget(requiredState);
    }

    static boolean isWaterloggedTarget(BlockState requiredState) {
        return requiredState.hasProperty(BlockStateProperties.WATERLOGGED)
                && requiredState.getValue(BlockStateProperties.WATERLOGGED);
    }

    static boolean isDryWaterloggedBlock(BlockState requiredState, BlockState currentState) {
        return isWaterloggedTarget(requiredState)
                && currentState.getBlock() == requiredState.getBlock()
                && !isWaterloggedTarget(currentState);
    }

    static boolean isWorkflowComplete(BlockState requiredState, BlockState currentState) {
        if (isWaterloggedTarget(requiredState)) {
            // 同向的临时叶片此时已含水，叠放上一片后才会变成茎。
            return isWaterloggedTarget(currentState) && (currentState.getBlock() == requiredState.getBlock()
                    || ClimbingPlantGuide.isStemLeaf(requiredState, currentState));
        }
        return BlockStateUtils.isCorrectWaterLevel(requiredState, currentState);
    }

    static @Nullable BooleanSupplier collisionCheck(@Nullable PrintTaskAction handle, SchematicBlockContext context,
            Action action, Direction side, Item[] items, @Nullable Vec3 protocolHit, boolean warehouse) {
        if (handle instanceof WaterPrintTask.IcePlacement) {
            return () -> unobstructed(context, Blocks.ICE.defaultBlockState());
        }
        BlockState goal = context.requiredState;
        if (!(handle instanceof WaterPrintTask.FinalPlacement) || action.getClass() != Action.class
                || items.length != 1 || items[0] != goal.getBlock().asItem()) return null;
        // Only these vanilla placement shapes are determined by the click, look and immediate neighbours.
        var block = goal.getBlock();
        if (block.getClass() != StairBlock.class && block.getClass() != SlabBlock.class) return null;
        if (goal.hasProperty(SlabBlock.TYPE) && goal.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) return null;
        if (warehouse && protocolHit != null) return () -> unobstructed(context, goal);
        return () -> {
            var player = context.client.player;
            if (player == null) return false;
            // A stair or slab lies within its cell. Resolve its exact shape only if an entity occupies the cell.
            if (unobstructed(context, Blocks.ICE.defaultBlockState())) return true;
            // Both vanilla blocks only read the face and fractional hit Y. Rotation changes horizontal offsets only.
            Vec3 hit = protocolHit != null ? protocolHit : Vec3.atCenterOf(context.blockPos)
                    .add(0, action.getSides().get(side).y * 0.5, 0);
            var placement = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, items[0].getDefaultInstance(),
                    new BlockHitResult(hit, side.getOpposite(), context.blockPos, false)) {
                @Override public Direction getHorizontalDirection() {
                    return action.getPlayerLook() == null ? super.getHorizontalDirection()
                            : Direction.fromYRot(action.getPlayerLook().yaw);
                }
            };
            if (!context.blockPos.equals(placement.getClickedPos())) return true;
            BlockState actual = block.getStateForPlacement(placement);
            // An ordinary server may or may not decode the precision hit. Leave ambiguous states to it.
            return actual == null || protocolHit != null && actual != goal || unobstructed(context, actual);
        };
    }

    private static boolean unobstructed(SchematicBlockContext context, BlockState state) {
        return context.level.isUnobstructed(state, context.blockPos, CollisionContext.placementContext(context.client.player));
    }
}
