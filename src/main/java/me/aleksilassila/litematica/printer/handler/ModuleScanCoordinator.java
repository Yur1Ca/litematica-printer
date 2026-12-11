package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.enums.ScanState;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Admits the complete workset each tick; scan sessions own sleeping, repair and progress. */
final class ModuleScanCoordinator {
    interface Host {
        List<PrinterBox> scanSourceBoxes(PrinterBox interactionBox);

        FeatureModuleBase.IterationOutcome runIteration(PrinterBox interactionBox);
    }

    private final Host host;
    @Nullable private final AtomicReference<PrinterBox> externalScanBoxRef;
    private ScanState state = ScanState.FULL;

    ModuleScanCoordinator(Host host, @Nullable AtomicReference<PrinterBox> externalScanBoxRef) {
        this.host = host;
        this.externalScanBoxRef = externalScanBoxRef;
    }

    @Nullable AtomicReference<PrinterBox> scanBoxReference() { return this.externalScanBoxRef; }

    ScanState state() { return this.state; }

    void reset() {
        this.requestFullScan();
        this.updateExternalBox(null);
    }

    void requestFullScan() { this.state = ScanState.FULL; }

    void clearScopeDiagnostics() {
        this.state = ScanState.LAZY;
        this.updateExternalBox(null);
    }

    boolean run(PrinterBox interactionBox) {
        PrinterBox sourceBox = PrinterBox.enclosing(this.host.scanSourceBoxes(interactionBox));
        this.updateExternalBox(sourceBox);
        if (sourceBox == null) {
            this.state = ScanState.LAZY;
            return false;
        }
        // Never narrow the session's scope to a dirty region or gate it on idle/waiting timers.
        // A completed source returns cheaply; due repair and newly eligible work resume locally.
        FeatureModuleBase.IterationOutcome outcome = this.host.runIteration(interactionBox);
        this.state = !outcome.scanPaused() && !outcome.interrupt()
                && !outcome.didWork() && !outcome.foundCandidate() ? ScanState.LAZY : ScanState.FULL;
        return outcome.interrupt();
    }

    private void updateExternalBox(@Nullable PrinterBox box) {
        if (this.externalScanBoxRef != null) this.externalScanBoxRef.set(box);
    }
}
