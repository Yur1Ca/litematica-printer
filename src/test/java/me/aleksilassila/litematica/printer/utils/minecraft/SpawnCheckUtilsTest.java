package me.aleksilassila.litematica.printer.utils.minecraft;

import net.minecraft.world.entity.EntityType;
import me.aleksilassila.litematica.printer.enums.CoverMobType;
//#if MC > 260100
//$$ import net.minecraft.world.entity.EntityTypes;
//#endif
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

class SpawnCheckUtilsTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void resolvesEntityTypesByStableRegistryId() throws Exception {
        Method resolver = SpawnCheckUtils.class.getDeclaredMethod("resolveEntityType", String.class);
        resolver.setAccessible(true);

        //#if MC > 260100
        //$$ assertSame(EntityTypes.CREEPER, resolver.invoke(null, "minecraft:creeper"));
        //$$ assertSame(EntityTypes.WITHER_SKELETON, resolver.invoke(null, "minecraft:wither_skeleton"));
        //$$ assertSame(EntityTypes.SLIME, resolver.invoke(null, "minecraft:slime"));
        //#else
        assertSame(EntityType.CREEPER, resolver.invoke(null, "minecraft:creeper"));
        assertSame(EntityType.WITHER_SKELETON, resolver.invoke(null, "minecraft:wither_skeleton"));
        assertSame(EntityType.SLIME, resolver.invoke(null, "minecraft:slime"));
        //#endif
    }

    @Test
    void clearanceDependsOnSelectedMobProfile() {
        assertFalse(SpawnCheckUtils.hasClearance(CoverMobType.WITHER_SKELETON, y -> y < 2));
        assertTrue(SpawnCheckUtils.hasClearance(CoverMobType.WITHER_SKELETON, y -> y < 3));
        assertFalse(SpawnCheckUtils.hasClearance(CoverMobType.CREEPER, y -> y < 1));
        assertTrue(SpawnCheckUtils.hasClearance(CoverMobType.CREEPER, y -> y < 2));
        assertTrue(SpawnCheckUtils.hasClearance(CoverMobType.SMALL_SLIME, y -> y == 0));
        assertFalse(SpawnCheckUtils.hasClearance(CoverMobType.SMALL_SLIME, y -> false));
    }
}
