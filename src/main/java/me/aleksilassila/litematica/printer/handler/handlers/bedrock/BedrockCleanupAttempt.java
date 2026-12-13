package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** State of one cleanup from tool selection through server confirmation or retry. */
final class BedrockCleanupAttempt {
    final BlockPos pos;
    final Direction direction;
    final BlockState state;
    final long startTick;
    final ItemStack tool;
    final ItemStack startedTool;
    final int toolSlot;
    final boolean fallback;
    long stopTick;
    long retryAtTick;
    boolean retryPaused;
    boolean retryNeeded;
    boolean abortRequested;
    boolean discardAfterAbort;

    BedrockCleanupAttempt(BlockPos pos, Direction direction, BlockState state, long tick,
                   boolean open, boolean fallback, ItemStack tool, int toolSlot) {
        this.pos = pos;
        this.direction = direction;
        this.state = state;
        this.startTick = tick;
        this.tool = normalizedTool(tool);
        this.startedTool = tool.copy();
        this.toolSlot = toolSlot;
        this.fallback = fallback;
        this.stopTick = open ? -1 : tick;
    }

    boolean awaitingClear(long now) {
        return stopTick >= 0 && now >= stopTick && now - stopTick < BedrockNetworkSync.DEFAULT_CONFIRMATION_TIMEOUT_TICKS
                && !fallback && !retryNeeded && !retryPaused && !abortRequested && !discardAfterAbort;
    }

    static ItemStack normalizedTool(ItemStack stack) {
        if (stack.isEmpty()) return ItemStack.EMPTY;
        var copy = stack.copy();
        copy.setCount(1);
        copy.setDamageValue(0);
        return copy;
    }

    static boolean sameTool(ItemStack first, ItemStack second) {
        return ItemStack.isSameItemSameComponents(first, second);
    }
}
