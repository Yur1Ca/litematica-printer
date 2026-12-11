package me.aleksilassila.litematica.printer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Check sample() before reading or formatting diagnostic arguments. */
public enum PrinterDebug {
    PAUSE, RESUME, MATERIAL_REQUEST, MATERIAL_RESULT, MATERIAL_FALLBACK, MATERIAL_MISSING, MATERIAL_TIMEOUT,
    BOX_OPEN, BOX_READY, BOX_REJECTED, BOX_SWAP, BOX_CONFIRMED, BOX_TIMEOUT, INVENTORY_RECOVERY,
    RETURN_OPEN, RETURN_DONE, RETURN_FAILED, CONTAINER_OPEN, CONTAINER_DONE, CONTAINER_PAUSED,
    PICK, TIO_WAIT, EASY_PLACE, EASY_PLACE_CANCEL, PLACE_SENT, PLACE_REJECTED, PLACE_CONFIRMED,
    PLACE_MISMATCH, PLACE_TIMEOUT, OBSERVER_WAIT, WORKFLOW, WATER_STAGE, WATER_RETRY, ICE_FACE_WAIT,
    TOOL_SWITCH, MINE_START, MINE_PROGRESS, MINE_TIMEOUT, BEDROCK_START, BEDROCK_RETRY, BEDROCK_TIMEOUT, BEDROCK_END,
    WAREHOUSE_SEND, WAREHOUSE_RESULT, WAREHOUSE_FALLBACK, WAREHOUSE_SYNC, WAREHOUSE_TAKE,
    WAREHOUSE_RETURN, WAREHOUSE_QUERY, WAREHOUSE_QUERY_RESULT;

    public static final boolean ENABLED = enabledAtStartup();
    private static final Logger LOGGER = ENABLED ? LoggerFactory.getLogger(Reference.MOD_ID) : null;
    private final Window window = new Window();

    private static boolean enabledAtStartup() {
        String flag = System.getProperty("print.debug");
        if (flag != null) return Boolean.parseBoolean(flag);
        return Boolean.getBoolean("litematica.printer.inventoryDebug")
                || Boolean.getBoolean("litematica.printer.mineDebug")
                || Boolean.getBoolean("litematica.printer.bedrockDebug");
    }

    public boolean sample() { return this.window.sample(); }

    public static void log(String format, Object... arguments) {
        if (!ENABLED) return;
        try {
            LOGGER.info("[PrinterDebug] " + format, arguments);
        } catch (RuntimeException ignored) {
            // A logging backend failure must not cancel an inventory or placement transaction.
        }
    }

    public static void resetSamples() {
        for (PrinterDebug event : values()) event.window.reset();
    }

    /** Independent windows keep a successful action from hiding a timeout or another feature. */
    public static final class Window {
        private boolean sampled;
        private long last;

        public boolean sample() { return ENABLED && admit(System.nanoTime()); }

        synchronized boolean admit(long now) {
            if (sampled && now - last < 5_000_000_000L) return false;
            sampled = true;
            last = now;
            return true;
        }

        private synchronized void reset() { sampled = false; }
    }
}
