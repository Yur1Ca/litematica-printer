package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

final class TestPayloads {
    private TestPayloads() {}

    static <T extends CustomPacketPayload> CustomPacketPayload.TypeAndCodec<RegistryFriendlyByteBuf, T> lookup(
            PayloadTypeRegistryImpl<RegistryFriendlyByteBuf> registry, CustomPacketPayload.Type<T> key) {
        //#if MC >= 260400
        // Fabric now indexes by identifier and erases the payload type.
        //$$ var entry = registry.get(key.id());
        //$$ if (entry != null && !key.equals(entry.type())) throw new AssertionError(key);
        //$$ @SuppressWarnings("unchecked")
        //$$ var typed = (CustomPacketPayload.TypeAndCodec<RegistryFriendlyByteBuf, T>) entry;
        //$$ return typed;
        //#else
        return registry.get(key);
        //#endif
    }
}
