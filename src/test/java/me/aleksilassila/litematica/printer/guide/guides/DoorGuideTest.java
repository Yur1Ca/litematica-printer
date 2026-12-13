package me.aleksilassila.litematica.printer.guide.guides;

import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.level.block.state.properties.DoorHingeSide.LEFT;
import static net.minecraft.world.level.block.state.properties.DoorHingeSide.RIGHT;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DoorGuideTest {
    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    @Test
    void balancedNeighborsUseRequestedHitSide() {
        for (DoorHingeSide hinge : DoorHingeSide.values()) {
            assertEquals(hinge, DoorGuide.resolveHinge(0, false, false, hinge));
            assertEquals(hinge, DoorGuide.resolveHinge(0, true, true, hinge));
        }
    }

    @Test
    void solidNeighborsOverrideHitSide() {
        assertEquals(RIGHT, DoorGuide.resolveHinge(2, false, false, LEFT));
        assertEquals(LEFT, DoorGuide.resolveHinge(-2, false, false, RIGHT));
    }

    @Test
    void adjacentDoorsAndOccupancyFollowVanillaPrecedence() {
        assertEquals(RIGHT, DoorGuide.resolveHinge(-1, true, false, LEFT));
        assertEquals(LEFT, DoorGuide.resolveHinge(0, false, true, RIGHT));
        assertEquals(RIGHT, DoorGuide.resolveHinge(1, false, true, LEFT));
    }
}
