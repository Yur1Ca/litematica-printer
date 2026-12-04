package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.handler.handlers.PrintHandler;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;

/**
 * Compatibility ABI for TakeItOut versions that still read the printer target
 * through the pre-runtime class name. PrinterRuntime drives the actual scheduler.
 */
@Deprecated(forRemoval = false)
public final class ClientPlayerTickManager {
    public static final PrintHandler PRINT = RuntimeAccess.get().modules().print();

    //#if MC <= 260100
    /** Legacy TIO requires both HEAD and TAIL injection points on this ABI. */
    public static void tick() {
    }
    //#endif

    private ClientPlayerTickManager() {
    }
}
