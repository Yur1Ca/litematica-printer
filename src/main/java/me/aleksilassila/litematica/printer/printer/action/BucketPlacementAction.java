package me.aleksilassila.litematica.printer.printer.action;

import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.utils.minecraft.BucketPlacement;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Buckets use a vanilla ray-based USE_ITEM, never a synthetic block placement. */
public final class BucketPlacementAction extends Action {
    private final BlockState goal;

    public BucketPlacementAction(PlayerLook look, BlockState goal) {
        this.goal = goal;
        this.playerLook = look;
        this.setItem(BucketPlacement.bucketFor(goal));
        this.setShift(false);
    }

    @Override public boolean requiresExactLook() { return true; }
    @Override public Direction getValidSide(ClientLevel world, BlockPos pos) { return Direction.DOWN; }

    @Override
    public boolean queueAction(ActionPort broker, BlockPos pos, Direction side, boolean shift,
                               LocalPlayer player, Item[] expectedItems) {
        if (!broker.queueClick(pos, Direction.DOWN, Vec3.ZERO, false, 1, expectedItems,
                ActionPort.ActionSource.PRINT)) return false;
        if (broker.setBucketPlacement(goal)) return true;
        broker.cancelQueue();
        return false;
    }
}
