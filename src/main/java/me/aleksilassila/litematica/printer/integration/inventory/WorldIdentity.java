package me.aleksilassila.litematica.printer.integration.inventory;

import net.minecraft.client.Minecraft;

/** Stable world and dimension keys for persisted inventory state. */
public final class WorldIdentity {
    private WorldIdentity() {
    }

    public static String worldId(Minecraft client) {
        if (client.getSingleplayerServer() != null) {
            return "singleplayer:" + client.getSingleplayerServer().getWorldData().getLevelName();
        }
        String address = client.getCurrentServer() == null ? null : client.getCurrentServer().ip;
        if (address == null && client.getConnection() != null && client.getConnection().getConnection() != null) {
            address = String.valueOf(client.getConnection().getConnection().getRemoteAddress());
        }
        if (address != null) return "multiplayer:" + address;
        // If mappings hide the server identity, prefer a session-scoped key over
        // accidentally sharing coordinates between unrelated worlds.
        return "session:" + System.identityHashCode(client.level);
    }

    public static String dimensionId(Minecraft client) {
        return client.level == null ? "unknown" : String.valueOf(client.level.dimension());
    }
}
