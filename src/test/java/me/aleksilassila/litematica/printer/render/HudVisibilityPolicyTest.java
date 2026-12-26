package me.aleksilassila.litematica.printer.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HudVisibilityPolicyTest {
    @Test
    void hidesEveryPrinterHudWhenTheMasterSwitchIsOff() {
        assertFalse(HudVisibilityPolicy.shouldRender(false, true, true, false));
        assertFalse(HudVisibilityPolicy.shouldRender(false, true, false, false));
        assertFalse(HudVisibilityPolicy.shouldRender(false, false, true, false));
    }

    @Test
    void requiresAtLeastOneHudToggleWhenTheMasterSwitchIsOn() {
        assertTrue(HudVisibilityPolicy.shouldRender(true, true, false, false));
        assertTrue(HudVisibilityPolicy.shouldRender(true, false, true, false));
        assertFalse(HudVisibilityPolicy.shouldRender(true, false, false, false));
    }

    @Test
    void f1HidesWorkAndMissingMaterialsTogetherOrSeparately() {
        assertFalse(HudVisibilityPolicy.shouldRender(true, true, true, true));
        assertFalse(HudVisibilityPolicy.shouldRender(true, true, false, true));
        assertFalse(HudVisibilityPolicy.shouldRender(true, false, true, true));
    }
}
