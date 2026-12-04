package me.aleksilassila.litematica.printer.integration.quickshulker;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.ShulkerBoxBlock;

public class QuickShulkerSupport {
    public static boolean isSafeHotbarTarget(int hotbarSlot, int sourceMenuSlot, ItemStack stack) {
        return hotbarSlot >= 0 && hotbarSlot < 9 && hotbarSlot + 36 != sourceMenuSlot
                && !(stack.getItem() instanceof BlockItem item && item.getBlock() instanceof ShulkerBoxBlock);
    }

    public static boolean canRecoverCursor(ItemStack opened, ItemStack carried, ItemStack originalSlot) {
        return !opened.isEmpty() && originalSlot.isEmpty() && ItemStack.matches(opened, carried);
    }

    public static boolean acceptsMenu(net.minecraft.world.inventory.MenuType<?> type, boolean clickMode) {
        return type == net.minecraft.world.inventory.MenuType.SHULKER_BOX
                || clickMode && type == net.minecraft.world.inventory.MenuType.GENERIC_9x3;
    }
}
