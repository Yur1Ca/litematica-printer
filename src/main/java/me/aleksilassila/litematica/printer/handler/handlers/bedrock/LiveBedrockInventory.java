package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

record LiveBedrockInventory(Minecraft client) implements BedrockInventorySession.InventoryAccess {
    @Override
    public boolean selectOffhand(Item item) { return BedrockInventory.switchToOffhand(item); }

    @Override
    public boolean selectOffhandSlot(int inventorySlot) {
        var player = client.player;
        if (player == null || client.gameMode == null || inventorySlot < 0 || inventorySlot >= 36
                || player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()) return false;
        int menuSlot = inventorySlot < 9 ? inventorySlot + 36 : inventorySlot;
        return InventoryUtils.swapInventorySlotToOffhand(client, menuSlot);
    }

    @Override
    public boolean materialRequiresInventorySwap(Item item) { return BedrockInventory.materialRequiresInventorySwap(item); }

    @Override
    public boolean selectMaterial(Item item) { return BedrockInventory.switchToItem(item); }

    @Override
    public boolean toolRequiresInventorySwap(BlockState state, boolean cleanup) {
        return BedrockInventory.toolRequiresInventorySwap(state, cleanup);
    }

    @Override
    public boolean selectTool(BlockState state, boolean cleanup) {
        return cleanup ? BedrockInventory.switchToCleanupTool(state) : BedrockInventory.switchToBestTool(state);
    }
}
