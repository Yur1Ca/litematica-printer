package me.aleksilassila.litematica.printer.handler.handlers;

import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigOptionList;
import me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming;
import me.aleksilassila.litematica.printer.enums.*;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.scan.ScanEngine;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.*;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.function.Predicate;

/** Live tick state and iteration operations shared by mining and printing. Never cache the player or world across ticks. */
abstract class IterationHandler extends FeatureModuleBase {
    IterationHandler(PrinterRuntime runtime, String id, PrintModeType mode,
                     ConfigBoolean enabled, ConfigOptionList selection) {
        super(runtime, id, mode, enabled, selection, true);
    }

    final RuntimeTiming timing() { return this.timing; }
    final ScanEngine scanEngine() { return this.scanEngine; }
    final ActionPort actionBroker() { return this.actionBroker; }
    final HudStatsManager hudStats() { return this.hudStats; }
    final MissingMaterialTracker missingMaterials() { return this.missingMaterials; }
    final LitematicaAdapter litematica() { return this.litematica; }
    final Minecraft mc() { return this.mc; }
    final ClientLevel level() { return this.level; }
    final LocalPlayer player() { return this.player; }
    final ClientPacketListener connection() { return this.connection; }
    final MultiPlayerGameMode gameMode() { return this.gameMode; }

    final List<PrinterBox> scanSources(PrinterBox playerInteractionBox) {
        return this.getScanSourceBoxes(playerInteractionBox);
    }

    final boolean canReach(BlockPos pos) {
        return this.canReachIterationPosition(pos);
    }

    final boolean inSelection(BlockPos pos) {
        return this.isInSelectionRange(pos);
    }

    final boolean acceptsPreview(BlockPos pos) {
        return this.isPreviewPositionAllowed(pos);
    }

    final boolean inSchematic(BlockPos pos) {
        return this.isSchematicBlock(pos);
    }

    final int scanLimit() {
        return this.getScanGuardLimit();
    }

    final Iterable<BlockPos> filteredPositions(PrinterBox playerInteractionBox, ScanIntent intent, Predicate<BlockPos> candidatePredicate) {
        return this.getCachedFilteredIterationPositions(playerInteractionBox, intent, candidatePredicate);
    }

    final Predicate<BlockPos> reachFilter() {
        return this.createScanReachPredicate();
    }

    final Predicate<BlockPos> selectionFilter() {
        return this.createSelectionRangePredicate();
    }

    final void consumeExecution(boolean consumed) {
        this.setIterationConsumedEffectiveExecution(consumed);
    }

    final long actionNanos() {
        return this.additionalIterationActionNanos();
    }

    final void recordActionTime(long nanos) {
        this.recordIterationActionNanos(nanos);
    }
}
