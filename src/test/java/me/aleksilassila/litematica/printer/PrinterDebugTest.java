package me.aleksilassila.litematica.printer;

import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PrinterDebugTest {
    @Test void highVolumeSuccessCannotHideTheFirstFailureOrBypassTheWindow() {
        var success = new PrinterDebug.Window();
        var failure = new PrinterDebug.Window();
        assertTrue(success.admit(0));
        for (int n = 0; n < 10_000; n++) assertFalse(success.admit(n));
        assertTrue(failure.admit(10_000));
        assertFalse(success.admit(4_999_999_999L));
        assertTrue(success.admit(5_000_000_000L));
    }

    @Test void jvmFlagControlsFormattingAndTheActualInfoLog() {
        boolean legacy = Boolean.getBoolean("litematica.printer.inventoryDebug") || Boolean.getBoolean("litematica.printer.mineDebug")
                || Boolean.getBoolean("litematica.printer.bedrockDebug");
        boolean expected = Boolean.parseBoolean(System.getProperty("print.debug", Boolean.toString(legacy)));
        assertEquals(expected, PrinterDebug.ENABLED);
        List<String> lines = new ArrayList<>();
        Logger logger = (Logger) LogManager.getLogger(Reference.MOD_ID);
        var capture = new AbstractAppender("printer-debug-test", null, null, true, Property.EMPTY_ARRAY) {
            @Override public void append(LogEvent event) { lines.add(event.getMessage().getFormattedMessage()); }
        };
        capture.start();
        logger.addAppender(capture);
        try {
            var window = new PrinterDebug.Window();
            int reads = 0;
            if (!expected) PrinterDebug.log("disabled");
            if (window.sample()) PrinterDebug.log("test request={}", ++reads);
            assertEquals(expected ? 1 : 0, reads);
            assertEquals(expected ? List.of("[PrinterDebug] test request=1") : List.of(), lines);
        } finally {
            logger.removeAppender(capture);
            capture.stop();
        }
    }
}
