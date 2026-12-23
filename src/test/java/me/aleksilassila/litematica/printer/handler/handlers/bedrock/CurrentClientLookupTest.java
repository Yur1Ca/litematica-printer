package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CurrentClientLookupTest {
    @BeforeAll static void bootstrap() {
        BedrockPlacementRegressionTest.bootstrap();
    }

    @Test void helpersFollowTheInstalledClientWithoutPatchingTheirFields() throws Exception {
        try (var fixture = new BedrockPlacementRegressionTest.Fixture()) {
            var target = new BlockPos(0, 64, 0);
            assertTrue(BedrockInventory.hasAtLeast(Items.PISTON, 2));
            assertTrue(PlayerUtils.isWithinWorkInteractedEuclideanRange(target, 4.5));
            assertTrue(NetworkUtils.canSendPacketBatch());

            // Replace only the singleton. The previous player and connection are still usable.
            var disconnected = fixture.allocate(Minecraft.class);
            BedrockPlacementRegressionTest.set(null, Minecraft.class, "instance", disconnected);
            assertSame(disconnected, Minecraft.getInstance());
            assertAll(
                    () -> assertFalse(BedrockInventory.hasAtLeast(Items.PISTON, 2), "previous inventory"),
                    () -> assertFalse(PlayerUtils.isWithinWorkInteractedEuclideanRange(target, 4.5), "previous player"),
                    () -> assertFalse(NetworkUtils.canSendPacketBatch(), "previous connection"));
        }
    }
}
