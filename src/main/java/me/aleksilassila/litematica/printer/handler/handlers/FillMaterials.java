package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.FallingBlock;

record FillMaterials(Item[] items, boolean ready) {
    static FillMaterials select(LocalPlayer player, ClientLevel level, BlockPos pos, boolean handheld, Item[] materials) {
        if (handheld) return new FillMaterials(materials, true);
        if (!InventoryUtils.switchToItems(player, materials, MaterialRequest.Source.FILL)) return new FillMaterials(materials, false);
        if (materials.length > 1 && unsupportedFallingMaterial(player, level, pos) != null) {
            // A non-falling alternative can fill this cell without a floor.
            for (Item candidate : materials) {
                if (candidate instanceof BlockItem block && !(block.getBlock() instanceof FallingBlock)
                        && InventoryUtils.playerHasItemInInventory(player, candidate)) {
                    Item[] alternative = {candidate};
                    return new FillMaterials(alternative, InventoryUtils.switchToItems(player, alternative, MaterialRequest.Source.FILL));
                }
            }
        }
        return new FillMaterials(materials, true);
    }

    static FallingBlock unsupportedFallingMaterial(LocalPlayer player, ClientLevel level, BlockPos target) {
        return Configs.Placement.FALLING_CHECK.getBooleanValue()
                && player.getMainHandItem().getItem() instanceof BlockItem item
                && item.getBlock() instanceof FallingBlock block && FallingBlock.isFree(level.getBlockState(target.below()))
                ? block : null;
    }
}
