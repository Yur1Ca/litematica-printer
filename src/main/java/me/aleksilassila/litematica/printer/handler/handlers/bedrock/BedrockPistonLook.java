package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.HashMap;
import java.util.Map;

/** Owns the one-tick rotation wait for horizontal piston placement. */
final class BedrockPistonLook {
    private final Map<BlockPos, PendingHorizontalPlacement> placements = new HashMap<>();

    void clear() {
        placements.clear();
        NetworkUtils.clearScopedLookOverride();
    }

    void cancel(BlockPos pistonPos) {
        if (this.placements.remove(pistonPos) != null) {
            NetworkUtils.clearScopedLookOverride();
        }
    }

    boolean pending(BlockPos pistonPos) {
        return pistonPos != null && placements.containsKey(pistonPos.immutable());
    }

    boolean await(LocalPlayer player, BlockPos pistonPos, Direction facing, PlayerLook look, boolean consumeReadyPlacement) {
        Direction lookDirection = DirectionUtils.orderedByNearest(look.getYaw(), look.getPitch())[0];
        BlockPos pendingKey = pistonPos.immutable();
        if (!lookDirection.getAxis().isHorizontal()) {
            placements.remove(pendingKey);
            NetworkUtils.clearScopedLookOverride();
            return false;
        }

        PendingHorizontalPlacement pendingPlacement = placements.get(pendingKey);
        if (pendingPlacement != null && facing == pendingPlacement.facing()) {
            NetworkUtils.setScopedLookOverride(look);
            if (!isHorizontalLookReady(pendingPlacement)) {
                return true;
            }

            if (consumeReadyPlacement) {
                placements.remove(pendingKey);
            }

            return false;
        }

        long sentTick = RuntimeAccess.get().currentTick();
        placements.put(pendingKey, new PendingHorizontalPlacement(facing, sentTick));
        NetworkUtils.setScopedLookOverride(look);
        NetworkUtils.sendLookPacketIgnoringQueuedLook(player, look);
        return true;
    }

    private boolean isHorizontalLookReady(PendingHorizontalPlacement pendingPlacement) {
        long now = RuntimeAccess.get().currentTick();
        // Movement and interaction packets share the ordered game connection.  Sending the
        // placement on the following client tick is sufficient and keeps the original safety
        // boundary without treating an unrelated inbound packet as an acknowledgement.
        return now > pendingPlacement.sentTick();
    }

    private record PendingHorizontalPlacement(Direction facing, long sentTick) {
    }
}
