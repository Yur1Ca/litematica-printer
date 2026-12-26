package me.aleksilassila.litematica.printer.utils.minecraft;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
//#if MC >= 260100
import net.minecraft.tags.BlockTags;
//#else
//$$ import net.minecraft.world.level.block.IceBlock;
//#endif
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Source-water ray checks adapted from BiliXWhite/litematica-printer@6cef6d31. */
public final class WaterSurfacePlacement {
    private WaterSurfacePlacement() { }

    private static boolean isIceSupport(BlockState state) {
        //#if MC >= 260100
        return state.is(BlockTags.SUPPORTS_LILY_PAD);
        //#else
        //$$ return state.getBlock() instanceof IceBlock;
        //#endif
    }

    public static PlayerLook aim(LocalPlayer player, ClientLevel level, BlockPos target) {
        BlockPos below = target.below();
        BlockState support = level.getBlockState(below);
        double height = isIceSupport(support) ? 1.0D : support.getFluidState().getHeight(level, below) - .001;
        Vec3 delta = new Vec3(target.getX() + .5, below.getY() + height, target.getZ() + .5)
                .subtract(player.getEyePosition());
        double horizontal = Math.hypot(delta.x, delta.z);
        return new PlayerLook(horizontal < 1.0e-6 ? player.getYRot() : (float)Math.toDegrees(Math.atan2(-delta.x, delta.z)),
                (float)-Math.toDegrees(Math.atan2(delta.y, horizontal)));
    }

    public static boolean canPlace(LocalPlayer player, ClientLevel level, BlockPos target, PlayerLook look) {
        if (player == null || level == null || look == null || !level.getBlockState(target).canBeReplaced()) return false;
        BlockState support = level.getBlockState(target.below());
        if (!isIceSupport(support) && !BlockStateUtils.hasSourceWaterFluid(support)) return false;
        double range = player.blockInteractionRange();
        if (!Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()) {
            range = Math.max(range, Configs.Core.WORK_RANGE.getIntegerValue());
        }
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(Vec3.directionFromRotation(look.pitch, look.yaw).scale(range));
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target.below());
    }
}
