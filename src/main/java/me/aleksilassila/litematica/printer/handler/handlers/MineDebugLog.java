package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.Reference;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class MineDebugLog {
    public static final boolean ENABLED = Boolean.getBoolean("litematica.printer.mineDebug");

    private MineDebugLog() {
    }

    public static void write(String message) {
        if (ENABLED) Reference.LOGGER.info("[PrinterMine] {}", message);
    }

    public static void reset() {
    }

    public static String pos(BlockPos pos) {
        if (pos == null) {
            return "null";
        }
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    public static String describeState(BlockState state) {
        return state.getBlock() + " " + state;
    }
}
