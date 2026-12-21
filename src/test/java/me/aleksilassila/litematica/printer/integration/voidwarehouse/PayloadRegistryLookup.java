package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Fabric 6.4 looks codecs up by ID and no longer infers the payload type. */
final class PayloadRegistryLookup {
    private PayloadRegistryLookup() {}

    @SuppressWarnings("unchecked")
    static <T extends CustomPacketPayload> CustomPacketPayload.TypeAndCodec<? super RegistryFriendlyByteBuf, T> get(
            PayloadTypeRegistryImpl<RegistryFriendlyByteBuf> registry, CustomPacketPayload.Type<T> type) {
        //#if MC >= 260400
        //$$ var entry = registry.get(type.id());
        //$$ if (entry != null && !type.equals(entry.type())) throw new AssertionError(entry.type());
        //$$ return (CustomPacketPayload.TypeAndCodec<RegistryFriendlyByteBuf, T>) entry;
        //#else
        return registry.get(type);
        //#endif
    }
}
