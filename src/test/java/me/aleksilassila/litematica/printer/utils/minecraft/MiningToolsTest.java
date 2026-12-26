package me.aleksilassila.litematica.printer.utils.minecraft;

import java.util.List;
import me.aleksilassila.litematica.printer.Reference;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MiningToolsTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void copperToolsAreEligibleForBlockTransformations() {
        assertTrue(List.of(Reference.HOE_ITEMS).contains(Items.COPPER_HOE));
        assertTrue(List.of(Reference.SHOVEL_ITEMS).contains(Items.COPPER_SHOVEL));
        assertTrue(List.of(Reference.AXE_ITEMS).contains(Items.COPPER_AXE));
    }

    @Test void miningFatigueMatchesVanillaForLevelsOneThroughFive() {
        assertEquals(0.3F, PlayerUtils.miningFatigueMultiplier(0));
        assertEquals(0.09F, PlayerUtils.miningFatigueMultiplier(1));
        //#if MC >= 260300
        //$$ assertEquals(0.027F, PlayerUtils.miningFatigueMultiplier(2));
        //$$ assertEquals(0.0081F, PlayerUtils.miningFatigueMultiplier(3));
        //$$ assertEquals(0.00243F, PlayerUtils.miningFatigueMultiplier(4));
        //#else
        assertEquals(0.0027F, PlayerUtils.miningFatigueMultiplier(2));
        assertEquals(0.00081F, PlayerUtils.miningFatigueMultiplier(3));
        assertEquals(0.00081F, PlayerUtils.miningFatigueMultiplier(4));
        //#endif
    }
}
