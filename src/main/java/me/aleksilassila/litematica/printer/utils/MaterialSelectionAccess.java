package me.aleksilassila.litematica.printer.utils;

import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Execution capabilities needed by material selection, without exposing inventory protocol state. */
interface MaterialSelectionAccess {
    boolean isWaitingForSwitch();

    boolean setPickedItemToHand(int slot, ItemStack stack, Minecraft client, boolean useSwappedHand);

    boolean setPickedItemToHand(ItemStack stack, Minecraft client);

    boolean markSwitchIfNeeded(Item item);

    void requestItems(Item[] items, MaterialRequest.Source source, LocalPlayer reservePlayer);

    void requestEmptyShulker(Item item, LocalPlayer reservePlayer);
}
