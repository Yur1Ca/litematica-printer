package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.PrinterDebug;

final class BedrockDiagnostics {
    private BedrockDiagnostics() { }

    static void trace(PrinterDebug event, BedrockTarget target, Object reason) {
        if (event.sample()) {
            PrinterDebug.log("bedrock event={} target={} status={} reason={} age={} executeTick={} attempted={} timeoutTicks={}",
                    event, target.getBedrockPos(), target.currentStatus(), reason, target.tickTimes(), target.executeTick(),
                    target.hasTried(), target.postExecuteSyncTimeoutTicks());
        }
    }
}
