package me.aleksilassila.litematica.printer.utils.minecraft;

import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.config.BucketPrintOptions;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Select and revalidate the exact cell a vanilla filled-bucket ray would affect. */
public final class BucketPlacement {
    private BucketPlacement() {}

    public static @Nullable Item bucketFor(BlockState goal) {
        if (isWaterlogged(goal)) return Items.WATER_BUCKET;
        if (!goal.getFluidState().isSource()) return null;
        if (goal.is(Blocks.WATER)) return Items.WATER_BUCKET;
        if (goal.is(Blocks.LAVA)) return Items.LAVA_BUCKET;
        return null;
    }

    /** Only missing stock can select ice. A blocked bucket pour must still wait for a safe target. */
    public static boolean enabledFor(BlockState goal) {
        return enabledFor(goal, Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue(),
                Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue(),
                BucketPrintOptions.WATER.getBooleanValue(), BucketPrintOptions.LAVA.getBooleanValue());
    }

    public static boolean enabledFor(BlockState goal, boolean iceMode, boolean skipWaterlogged,
                                     boolean waterEnabled, boolean lavaEnabled) {
        if (!waterEnabled && !lavaEnabled) return false;
        Item bucket = bucketFor(goal);
        if (bucket == Items.LAVA_BUCKET) return lavaEnabled;
        if (bucket != Items.WATER_BUCKET || !waterEnabled || skipWaterlogged && isWaterlogged(goal)) return false;
        if (!iceMode) return true;
        var client = Minecraft.getInstance();
        return client != null && InventoryUtils.playerHasItemInInventory(client.player, Items.WATER_BUCKET);
    }

    private static boolean isWaterlogged(BlockState state) {
        return state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED);
    }

    public static boolean needsBucket(BlockState goal, BlockState current) {
        return needsBucket(goal, current, false);
    }

    public static boolean needsBucket(@Nullable LocalPlayer player, BlockState goal, BlockState current) {
        return needsBucket(goal, current, usesOrdinarySurvivalLeaves(player));
    }

    static boolean usesOrdinarySurvivalLeaves(@Nullable LocalPlayer player) {
        var client = Minecraft.getInstance();
        return player != null && client != null && client.player == player && client.gameMode != null
                && client.gameMode.getPlayerMode() == GameType.SURVIVAL
                && player.getAbilities().mayBuild && !player.getAbilities().instabuild;
    }

    public static BlockState expectedAfterPour(SchematicBlockContext context) {
        BlockState goal = context.requiredState;
        if (!(goal.getBlock() instanceof LeavesBlock)) return goal;
        // A queued pour can wait for rotation. Water preserves the leaf present at dispatch.
        return waterloggedGoalForPlacement(goal, context.level.getBlockState(context.blockPos),
                usesOrdinarySurvivalLeaves(context.client.player));
    }

    /** Survival's ordinary placement sets PERSISTENT. Keep the schematic itself unchanged. */
    static BlockState waterloggedGoalForPlacement(BlockState goal, BlockState current, boolean ordinarySurvivalLeaves) {
        if (ordinarySurvivalLeaves && isWaterlogged(goal) && goal.getBlock() instanceof LeavesBlock
                && current.is(goal.getBlock()) && !goal.getValue(LeavesBlock.PERSISTENT)
                && current.getValue(LeavesBlock.PERSISTENT)) {
            return goal.setValue(LeavesBlock.PERSISTENT, true);
        }
        return goal;
    }

    static boolean needsBucket(BlockState goal, BlockState current, boolean ordinarySurvivalLeaves) {
        if (bucketFor(goal) == null) return false;
        if (isWaterlogged(goal)) {
            return current.getBlock() instanceof LiquidBlockContainer
                    && waterloggedGoalForPlacement(goal, current, ordinarySurvivalLeaves)
                    .setValue(BlockStateProperties.WATERLOGGED, false).equals(current);
        }
        // Never overwrite another fluid, a solid block, or an already present source.
        return current.isAir() || (current.getBlock() == goal.getBlock()
                && !current.getFluidState().isSource());
    }

    public static @Nullable PlayerLook aim(@Nullable LocalPlayer player, ClientLevel level,
                                           BlockPos target, BlockState goal) {
        if (player == null || !needsBucket(player, goal, level.getBlockState(target))) return null;
        if (isWaterlogged(goal)) {
            PlayerLook look = lookAt(player, Vec3.atCenterOf(target));
            if (canPour(player, level, target, goal, look)) return look;
        }
        for (Direction side : Direction.values()) {
            BlockPos neighbor = target.relative(side);
            Vec3 hit = Vec3.atCenterOf(neighbor)
                    .add(-side.getStepX() * .499, -side.getStepY() * .499, -side.getStepZ() * .499);
            PlayerLook look = lookAt(player, hit);
            if (canPour(player, level, target, goal, look)) return look;
        }
        return null;
    }

    private static PlayerLook lookAt(LocalPlayer player, Vec3 point) {
        Vec3 delta = point.subtract(player.getEyePosition());
        double horizontal = Math.hypot(delta.x, delta.z);
        return new PlayerLook(horizontal < 1e-6 ? player.getYRot()
                : (float) Math.toDegrees(Math.atan2(-delta.x, delta.z)),
                (float) -Math.toDegrees(Math.atan2(delta.y, horizontal)));
    }

    static boolean acceptsWater(@Nullable LocalPlayer player, BlockGetter level, BlockPos target, BlockState current) {
        return current.getBlock() instanceof LiquidBlockContainer container
                //#if MC >= 260400
                //$$ && container.canPlaceLiquid(player, level, target, current, Fluids.WATER.getSource());
                //#else
                && container.canPlaceLiquid(player, level, target, current, Fluids.WATER);
                //#endif
    }

    public static boolean canPour(@Nullable LocalPlayer player, @Nullable ClientLevel level,
                                  BlockPos target, BlockState goal, @Nullable PlayerLook look) {
        if (player == null || level == null || look == null) return false;
        BlockState current = level.getBlockState(target);
        if (!needsBucket(player, goal, current)) return false;
        if (bucketFor(goal) == Items.WATER_BUCKET
                && level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, target)) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(Vec3.directionFromRotation(look.pitch, look.yaw)
                .scale(player.blockInteractionRange()));
        // Filled buckets ignore fluids when ray tracing, unlike empty buckets.
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK) return false;
        BlockPos clicked = hit.getBlockPos();
        // Vanilla can fall back to the adjacent cell if the clicked block refuses water.
        if (isWaterlogged(goal)) return clicked.equals(target) && acceptsWater(player, level, target, current);
        BlockState support = level.getBlockState(clicked);
        // Restrict to solid supports: a waterloggable or replaceable clicked block could
        // consume the bucket in its own cell instead of the adjacent schematic target.
        return clicked.relative(hit.getDirection()).equals(target)
                && !support.canBeReplaced()
                && !(support.getBlock() instanceof LiquidBlockContainer)
                && support.isCollisionShapeFullBlock(level, clicked);
    }
}
