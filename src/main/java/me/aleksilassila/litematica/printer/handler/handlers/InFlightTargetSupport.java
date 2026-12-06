package me.aleksilassila.litematica.printer.handler.handlers;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Shared in-flight and retry target reconciliation for block-placement handlers. */
public final class InFlightTargetSupport {
    private InFlightTargetSupport() {
    }

    public static void onBlockUpdated(
            BlockPos pos,
            Set<BlockPos> inFlightTargets,
            Map<BlockPos, Long> inFlightSince,
            Set<BlockPos> retryTargets,
            Predicate<BlockPos> stillTarget
    ) {
        boolean pending = inFlightTargets.remove(pos);
        if (pending) {
            inFlightSince.remove(pos);
        }
        if (pending || retryTargets.contains(pos)) {
            if (!stillTarget.test(pos)) {
                retryTargets.remove(pos);
            } else if (pending) {
                retryTargets.add(pos);
            }
        }
    }

    public static void refresh(
            @Nullable ClientLevel level,
            Set<BlockPos> inFlightTargets,
            Map<BlockPos, Long> inFlightSince,
            Set<BlockPos> retryTargets,
            Predicate<BlockPos> stillTarget
    ) {
        if (level == null) {
            return;
        }
        long now = level.getGameTime();
        List<BlockPos> stale = new ArrayList<>();
        for (Map.Entry<BlockPos, Long> entry : inFlightSince.entrySet()) {
            BlockPos pos = entry.getKey();
            if (!inFlightTargets.contains(pos) || !stillTarget.test(pos)) {
                stale.add(pos);
            } else if (now > entry.getValue()) {
                retryTargets.add(pos);
                stale.add(pos);
            }
        }
        for (BlockPos pos : stale) {
            inFlightTargets.remove(pos);
            inFlightSince.remove(pos);
        }
    }
}
