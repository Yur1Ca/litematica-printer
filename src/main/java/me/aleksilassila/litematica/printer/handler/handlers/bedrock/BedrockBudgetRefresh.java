package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;

/** Costs incurred after the refresh request must survive its delayed inventory reply. */
final class BedrockBudgetRefresh {
    final InventorySyncPackets.SyncFence fence;
    final int[] countCosts = new int[41];
    final int[] toolCosts = new int[9];

    BedrockBudgetRefresh(InventorySyncPackets.SyncFence fence) { this.fence = fence; }
}
