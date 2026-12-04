package me.aleksilassila.litematica.printer.utils.mods;

import java.lang.reflect.Field;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/** Read-only compatibility with requests initiated by Take It Out itself. */
public final class TakeItOutUtils {
    private static final boolean LOADED = ModLoadUtils.isLoadMod("takeitout");
    private static final Identifier CARRIED_BOX_CHANNEL = Identifier.fromNamespaceAndPath("takeitout", "getstack");

    private TakeItOutUtils() {}

    public static boolean isLoaded() { return LOADED; }

    public static boolean canNativePickBlock() {
        return LOADED && Minecraft.getInstance().getConnection() != null
                && ClientPlayNetworking.canSend(CARRIED_BOX_CHANNEL);
    }

    public static boolean isAwaitingStack() {
        return !getAwaitingStack().isEmpty();
    }

    public static ItemStack getAwaitingStack() {
        if (Awaiting.FIELD != null) {
            try {
                if (Awaiting.FIELD.get(null) instanceof ItemStack stack) return stack;
            } catch (IllegalAccessException | LinkageError ignored) {
                // An incompatible optional mod must not block our inventory.
            }
        }
        return ItemStack.EMPTY;
    }

    private static final class Awaiting {
        static final Field FIELD = findField();

        private static Field findField() {
            if (!LOADED) return null;
            try {
                return Class.forName("net.maxbel.takeitout.client.TakeitoutClient", false,
                        TakeItOutUtils.class.getClassLoader()).getField("awaitingStack");
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return null;
            }
        }
    }
}
