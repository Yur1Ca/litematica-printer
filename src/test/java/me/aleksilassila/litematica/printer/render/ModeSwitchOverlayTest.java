package me.aleksilassila.litematica.printer.render;

import me.aleksilassila.litematica.printer.enums.PrintModeType;
import org.junit.jupiter.api.Test;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static me.aleksilassila.litematica.printer.enums.PrintModeType.*;
import static org.junit.jupiter.api.Assertions.*;

class ModeSwitchOverlayTest {
    private final ModeSwitchOverlay overlay = new ModeSwitchOverlay();

    @Test
    void selectedModeSettlesAtTheBottomWithTheNextFourAboveIt() {
        overlay.select(MINE, 0);
        assertEquals(PRINTER.ordinal(), overlay.bottomIndex(0));
        int bottom = (int) overlay.bottomIndex(MILLISECONDS.toNanos(200));
        assertArrayEquals(new PrintModeType[]{MINE, FLUID, FILL, COVER, BEDROCK},
                java.util.stream.IntStream.range(bottom, bottom + 5)
                        .mapToObj(ModeSwitchOverlay::modeAt).toArray(PrintModeType[]::new));
    }

    @Test
    void tappingAgainMidSlideContinuesFromTheSamePositionAcrossWrap() {
        overlay.select(BEDROCK, 0);
        long nextTap = MILLISECONDS.toNanos(50);
        float before = overlay.bottomIndex(nextTap);
        assertTrue(before > COVER.ordinal() && before < BEDROCK.ordinal());
        overlay.select(PRINTER, nextTap);
        assertEquals(before, overlay.bottomIndex(nextTap) + PrintModeType.values().length, 0.00001F);
        assertEquals(BEDROCK, ModeSwitchOverlay.modeAt(-1));
        assertEquals(PRINTER.ordinal(), overlay.bottomIndex(MILLISECONDS.toNanos(300)));
    }

    @Test
    void latestTapRenewsTheDisplayThenFadesOut() {
        overlay.select(MINE, 0);
        assertEquals(1F, overlay.opacity(MILLISECONDS.toNanos(1000)));
        assertEquals(0.5F, overlay.opacity(MILLISECONDS.toNanos(1450)), 0.001F);
        long nextTap = MILLISECONDS.toNanos(1500);
        overlay.select(FLUID, nextTap);
        assertEquals(1F, overlay.opacity(nextTap));
        assertEquals(0F, overlay.opacity(nextTap + MILLISECONDS.toNanos(1700)));
    }
}
