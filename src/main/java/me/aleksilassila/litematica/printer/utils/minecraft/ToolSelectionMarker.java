package me.aleksilassila.litematica.printer.utils.minecraft;

import java.util.List;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Acknowledged by vanilla before ticking the player after the preceding packet. */
public final class ToolSelectionMarker {
    public static final int NO_PASSIVE_HAND = -2;

    private ToolSelectionMarker() { }

    public static int send(Minecraft client, int slot) {
        if (!NetworkUtils.canSendPacketBatch()) return -1;
        var hand = markerHand(client);
        if (hand == null) return NO_PASSIVE_HAND;
        var look = NetworkUtils.getScopedLookOverride();
        var runtime = RuntimeAccess.currentOrNull();
        if (look == null && runtime != null && runtime.actionBroker() != null) look = runtime.actionBroker().getLook();
        float yaw = look == null ? client.player.getYRot() : look.yaw;
        float pitch = look == null ? client.player.getXRot() : look.pitch;
        return sendAfter(new ServerboundSetCarriedItemPacket(slot), hand, yaw, pitch);
    }

    public static int sendLook(Minecraft client, PlayerLook look, boolean useHeldPiston) {
        if (!NetworkUtils.canSendPacketBatch()) return -1;
        var offhand = InventoryUtils.getOffhandStack(client.player);
        var hand = offhand.isEmpty() || isPassivePiston(offhand) ? InteractionHand.OFF_HAND
                : useHeldPiston && isPassivePiston(client.player.getMainHandItem()) ? InteractionHand.MAIN_HAND : null;
        return hand == null ? NO_PASSIVE_HAND : sendAfter(
                NetworkUtils.createLookPacketIgnoringQueuedLook(client.player, look), hand, look.yaw, look.pitch);
    }

    private static int sendAfter(Packet<?> precedingPacket, InteractionHand hand, float yaw, float pitch) {
        // Air-use acknowledges the same native player-tick boundary without reading or changing
        // the server's hidden destroyPos. Never use an item that could consume, equip or activate.
        var packet = NetworkUtils.createPacket(sequence -> new ServerboundUseItemPacket(hand, sequence, yaw, pitch));
        if (!(packet instanceof ServerboundUseItemPacket marker)) return -1;
        if (!NetworkUtils.sendPacketBatch(List.of(precedingPacket, marker))) return -1;
        //#if MC >= 260300
        //$$ return marker.sequence();
        //#else
        return marker.getSequence();
        //#endif
    }

    private static boolean isPassivePiston(ItemStack stack) {
        return (stack.is(Items.PISTON) || stack.is(Items.STICKY_PISTON)) && hasPassiveUse(stack);
    }

    private static InteractionHand markerHand(Minecraft client) {
        var offhand = InventoryUtils.getOffhandStack(client.player);
        if (offhand.isEmpty() || offhand.is(Items.PISTON) && hasPassiveUse(offhand)) return InteractionHand.OFF_HAND;
        var tool = client.player.getMainHandItem();
        var id = BuiltInRegistries.ITEM.getKey(tool.getItem());
        String path = id.getPath();
        boolean vanillaTool = id.getNamespace().equals("minecraft") && (path.endsWith("_pickaxe")
                || path.endsWith("_axe") || path.endsWith("_shovel") || path.endsWith("_hoe") || tool.is(Items.SHEARS));
        return vanillaTool && hasPassiveUse(tool) ? InteractionHand.MAIN_HAND : null;
    }

    private static boolean hasPassiveUse(ItemStack stack) {
        return !stack.has(DataComponents.CONSUMABLE) && !stack.has(DataComponents.EQUIPPABLE)
                && !stack.has(DataComponents.BLOCKS_ATTACKS)
                && !stack.has(DataComponents.KINETIC_WEAPON)
                ;
    }

}
