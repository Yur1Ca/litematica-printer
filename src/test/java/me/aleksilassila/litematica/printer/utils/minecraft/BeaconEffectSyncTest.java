//#if MC < 260200
package me.aleksilassila.litematica.printer.utils.minecraft;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.effect.MobEffects;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BeaconEffectSyncTest {
    @Test void unlockedPrimaryRegenerationKeepsTheSecondaryButton() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var field = BeaconEffectSync.class.getDeclaredField("UNLOCKED_BEACON_EFFECTS");
        field.setAccessible(true);
        var rows = (List<?>) field.get(null);
        assertEquals(List.of(MobEffects.REGENERATION, MobEffects.RESISTANCE), rows.get(1));
        assertEquals(List.of(MobEffects.REGENERATION), rows.get(3));
    }
}
//#endif
