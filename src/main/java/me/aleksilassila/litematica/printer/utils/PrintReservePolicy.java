package me.aleksilassila.litematica.printer.utils;

import me.aleksilassila.litematica.printer.config.Configs;
import net.minecraft.world.item.ItemStack;

/** Independent stack allowance shared by selection, send-time checks and restocking. */
public final class PrintReservePolicy {
    private PrintReservePolicy() {}

    public static boolean perStackEnabled() {
        return Configs.Print.PRINT_RESERVE_ITEMS.getBooleanValue()
                && Configs.Print.PRINT_RESERVE_PER_STACK.getBooleanValue();
    }

    public static int activeStackReserve() {
        return perStackEnabled() ? Configs.Print.PRINT_RESERVE_ITEM_COUNT.getIntegerValue() : -1;
    }

    public static int allowance(ItemStack stack, int reserve) {
        if (stack.isEmpty()) return 0;
        if (reserve < 0 || stack.isDamageableItem()) return Integer.MAX_VALUE;
        return Math.max(0, stack.getCount() - reserve);
    }

    public static boolean protects(ItemStack stack) {
        int reserve = activeStackReserve();
        return reserve > 0 && !stack.isEmpty() && !stack.isDamageableItem() && stack.getCount() <= reserve;
    }
}
