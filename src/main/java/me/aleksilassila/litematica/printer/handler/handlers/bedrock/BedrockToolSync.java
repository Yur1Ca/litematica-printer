package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.ToolSelectionMarker;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.Objects;

/** Waits for a native server player-tick boundary after a modern main-hand tool selection. */
final class BedrockToolSync {
    private final Minecraft client;
    private Object connection;
    private Object player;
    private Object level;
    private Object epoch;
    private Signature observed;
    private Signature confirmed;
    private Signature pending;
    private int pendingSequence = -1;
    private RuntimeTiming timing;

    BedrockToolSync(Minecraft client) { this.client = client; }

    private boolean bindContext() {
        var listener = this.client.getConnection();
        Object currentConnection = listener == null ? null : listener.getConnection();
        var runtime = RuntimeAccess.currentOrNull();
        Object currentEpoch = runtime == null ? null : runtime.epoch();
        if (this.connection != currentConnection || this.player != this.client.player
                || this.level != this.client.level || !Objects.equals(this.epoch, currentEpoch)) {
            this.reset();
            this.connection = currentConnection;
            this.player = this.client.player;
            this.level = this.client.level;
            this.epoch = currentEpoch;
            this.timing = runtime == null ? null : runtime.timing();
        }
        return this.connection != null && this.player != null && this.level != null;
    }

    private Signature currentSignature() {
        if (this.client.player == null) return null;
        var inventory = this.client.player.getInventory();
        int slot = InventoryUtils.getSelectedSlot(inventory);
        if (!Inventory.isHotbarSlot(slot)) return null;
        var stack = inventory.getItem(slot);
        if (stack.isEmpty()) return null;
        var normalized = stack.copy();
        normalized.setCount(1);
        normalized.setDamageValue(0);
        return new Signature(slot, normalized);
    }

    void onMainHandSelection() {
        if (!this.bindContext()) {
            this.invalidateTool();
            this.observed = null;
            return;
        }
        var current = this.currentSignature();
        if (!same(this.observed, current)) {
            this.invalidateTool();
            this.observed = current;
        }
    }

    boolean prepare() {
        this.onMainHandSelection();
        if (this.observed == null || this.connection == null) return false;
        if (same(this.confirmed, this.observed)) return true;
        if (this.pendingSequence >= 0) return false;
        this.pendingSequence = ToolSelectionMarker.send(this.client, this.observed.slot());
        if (this.pendingSequence >= 0) {
            this.pending = this.observed;
            if (this.timing != null) this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_TOOL_MARKERS, 1);
        }
        return false;
    }

    int pendingMarker() { return this.pendingSequence; }

    boolean isPending() {
        this.onMainHandSelection();
        return this.pendingSequence >= 0;
    }

    void acknowledged(Object connection, int sequence) {
        this.onMainHandSelection();
        if (this.connection != connection || this.pendingSequence < 0 || sequence < this.pendingSequence
                || !same(this.pending, this.observed)) return;
        this.confirmed = this.pending;
        if (this.timing != null) this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_TOOL_ACKS, 1);
        this.pending = null;
        this.pendingSequence = -1;
    }

    void invalidateTool() {
        if (this.timing != null && this.pendingSequence >= 0) {
            this.timing.count("bedrock", RuntimeTiming.Reason.BEDROCK_TOOL_INVALIDATIONS, 1);
        }
        this.confirmed = null;
        this.pending = null;
        this.pendingSequence = -1;
    }

    void reset() {
        this.timing = null;
        this.invalidateTool();
        this.observed = null;
        this.connection = null;
        this.player = null;
        this.level = null;
        this.epoch = null;
    }

    private static boolean same(Signature first, Signature second) {
        if (first == null || second == null) return first == second;
        return first.slot() == second.slot() && ItemStack.isSameItemSameComponents(first.stack(), second.stack());
    }

    private record Signature(int slot, ItemStack stack) { }
}
