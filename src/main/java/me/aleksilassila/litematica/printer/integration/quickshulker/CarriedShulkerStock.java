package me.aleksilassila.litematica.printer.integration.quickshulker;

import fi.dy.masa.malilib.util.InventoryUtils;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.QuickShulkerModeType;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Read-only stock in carried shulker boxes. Box components are immutable. */
public final class CarriedShulkerStock {
    record BoxContents(ItemContainerContents component, List<ItemStack> items, Map<Item, Integer> counts) { }
    private final BoxContents[] boxes = new BoxContents[41]; // main inventory, hotbar and offhand

    @Nullable
    public Item find(LocalPlayer player, Item[] candidates, int reserve) {
        return enabled() ? find(player, candidates, reserve, currentStorage()) : null;
    }

    /** Find a particular stack without opening a box or selecting its reserved restore slots. */
    public @Nullable ItemStack findMatching(LocalPlayer player, Predicate<ItemStack> matches) {
        if (!enabled()) return null;
        var inventory = player.getInventory();
        var storage = currentStorage();
        int size = Math.min(inventory.getContainerSize(), boxes.length);
        for (int slot = 0; slot < size; slot++) {
            if (slot >= 36 && slot != 40) continue;
            var stack = inventory.getItem(slot);
            var box = this.contents(slot, stack);
            if (box == null) continue;
            int reserved = reservedSlots(player, slot, stack, box, storage);
            for (int inner = 0; inner < box.items.size(); inner++) {
                var item = box.items.get(inner);
                if ((reserved & (1 << inner)) == 0 && !item.isEmpty()
                        && VoidWarehouseTriggerItem.isUsableAsMaterial(item) && matches.test(item)) return item;
            }
        }
        return null;
    }

    private static boolean enabled() {
        return Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && (Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue() != QuickShulkerModeType.INVOKE
                || ModLoadUtils.isQuickShulkerLoaded());
    }

    private static @Nullable OrderedStorageController currentStorage() {
        var runtime = RuntimeAccess.currentOrNull();
        var adapter = runtime == null ? null : runtime.quickShulkerAdapter();
        return adapter == null ? null : adapter.orderedStorage();
    }

    @Nullable
    Item find(LocalPlayer player, Item[] candidates, int reserve, @Nullable OrderedStorageController storage) {
        var inventory = player.getInventory();
        int size = Math.min(inventory.getContainerSize(), boxes.length);
        int stackReserve = reserve > 0 && PrintReservePolicy.perStackEnabled() ? reserve : -1;
        for (Item candidate : candidates) {
            int available = 0;
            boolean boxed = false;
            for (int slot = 0; slot < size; slot++) {
                if (slot >= 36 && slot != 40) continue;
                ItemStack stack = inventory.getItem(slot);
                if (stackReserve < 0 && reserve > 0 && slot < 36 && stack.is(candidate) && VoidWarehouseTriggerItem.isUsableAsMaterial(stack)) {
                    available += stack.getCount();
                }
                int count = countInBox(player, slot, stack, candidate, storage, stackReserve);
                if (stackReserve >= 0) {
                    if (count > 0) return candidate;
                    continue;
                }
                boxed |= count > 0;
                available += count;
                if (boxed && available > reserve) return candidate;
            }
        }
        return null;
    }

    private int countInBox(LocalPlayer player, int slot, ItemStack stack, Item candidate,
                           @Nullable OrderedStorageController storage, int stackReserve) {
        var box = this.contents(slot, stack);
        if (box == null) return 0;
        int count = box.counts.getOrDefault(candidate, 0);
        if (count == 0) return 0;
        int reserved = reservedSlots(player, slot, stack, box, storage);
        if (stackReserve >= 0) {
            for (int i = 0; i < Math.min(27, box.items.size()); i++) {
                ItemStack inner = box.items.get(i);
                if ((reserved & (1 << i)) == 0 && inner.is(candidate)
                        && VoidWarehouseTriggerItem.isUsableAsMaterial(inner)
                        && PrintReservePolicy.allowance(inner, stackReserve) > 0) return 1;
            }
            return 0;
        }
        while (reserved != 0) {
            ItemStack protectedStack = box.items.get(Integer.numberOfTrailingZeros(reserved));
            if (protectedStack.is(candidate) && VoidWarehouseTriggerItem.isUsableAsMaterial(protectedStack)) {
                count -= protectedStack.getCount();
            }
            reserved &= reserved - 1;
        }
        return count;
    }

    static boolean isShulkerBox(ItemStack stack) {
        return stack.getItem() instanceof BlockItem block && block.getBlock() instanceof ShulkerBoxBlock;
    }

    private @Nullable BoxContents contents(int slot, ItemStack stack) {
        if (stack.getCount() != 1 || !isShulkerBox(stack)) {
            boxes[slot] = null;
            return null;
        }
        return decodedContents(slot, stack);
    }

    /** The live component still decides whether this snapshot is current. */
    @Nullable BoxContents decodedContents(int slot, ItemStack stack) {
        boolean cacheable = slot >= 0 && slot < boxes.length;
        var component = stack.get(DataComponents.CONTAINER);
        if (component == null) {
            if (cacheable) boxes[slot] = null;
            return null;
        }
        var box = cacheable ? boxes[slot] : null;
        if (box == null || box.component != component) {
            var counts = new HashMap<Item, Integer>();
            var items = InventoryUtils.getStoredItems(stack, -1);
            for (ItemStack inner : items) {
                if (!inner.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(inner)) {
                    counts.merge(inner.getItem(), inner.getCount(), Integer::sum);
                }
            }
            box = new BoxContents(component, items, counts);
            if (cacheable) boxes[slot] = box;
        }
        return box;
    }

    private static int reservedSlots(LocalPlayer player, int slot, ItemStack stack, BoxContents box,
                                     @Nullable OrderedStorageController storage) {
        if (storage == null || !Configs.Placement.STORE_ORDERLY.getBooleanValue()) return 0;
        int menuSlot = player.inventoryMenu.findSlot(player.getInventory(), slot).orElse(-1);
        // A return can release its reserved source slot while the box component stays the same.
        return storage.reservedSourceSlots(menuSlot, stack, box.items);
    }
}
