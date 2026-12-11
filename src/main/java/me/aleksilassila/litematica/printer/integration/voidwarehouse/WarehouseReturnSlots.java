package me.aleksilassila.litematica.printer.integration.voidwarehouse;

import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** 只选择账本足以覆盖的整格物品。主背包先于快捷栏，同一区域按最近一次消耗时间排序。 */
final class WarehouseReturnSlots {
    private WarehouseReturnSlots() {}

    private static final int MAIN_INVENTORY_SLOTS = 36;

    static List<Integer> chooseSlots(
            LocalPlayer player, int wanted, boolean skipRequested, Set<Item> blocked,
            Supplier<List<Item>> requestedItems, Map<Item, Integer> injected, Map<Item, Long> lastTouched
    ) {
        if (player == null) {
            return List.of();
        }
        Inventory inventory = player.getInventory();
        int size = Math.min(MAIN_INVENTORY_SLOTS, inventory.getContainerSize());
        int selected = InventoryUtils.getSelectedSlot(inventory);
        Set<Item> skip = skipRequested ? new HashSet<>(requestedItems.get()) : new HashSet<>();
        skip.addAll(blocked);
        // 账本按件数走：一种物品只允许上交「账本完整覆盖」的那些格，用掉一格就减掉一格
        Map<Item, Integer> budget = new HashMap<>(injected);
        // LRU：最冷的先退。先按「最后被用掉的时刻」给物品排序，再在每一趟里按这个顺序挑槽位。
        List<Item> order = coldFirst(budget.keySet(), lastTouched);
        List<Integer> slots = new ArrayList<>();

        // 两趟：先主背包（35→9），再快捷栏（8→0）。快捷栏是打印机取料的落点，能不动就不动。
        int hotbarSize = Math.min(9, size);
        for (int pass = 0; pass < 2 && slots.size() < wanted; pass++) {
            int from = pass == 0 ? size - 1 : hotbarSize - 1;
            int to = pass == 0 ? hotbarSize : 0;
            for (Item item : order) {
                if (slots.size() >= wanted) {
                    break;
                }
                if (skip.contains(item)) {
                    continue;
                }
                // PrinterTakeService delivers the item's default component stack.
                ItemStack sample = new ItemStack(item);
                for (int slot = from; slot >= to && slots.size() < wanted; slot--) {
                    if (slot == selected) {
                        continue;
                    }
                    ItemStack stack = inventory.getItem(slot);
                    if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, sample)) {
                        continue;
                    }
                    Integer left = budget.get(item);
                    if (left == null || left <= 0) {
                        continue;
                    }
                    if (left < stack.getCount()) {
                        // 这一格装的不全是仓库货（可能下层垫着玩家自己的同种材料）。
                        // 协议只能整格上交，所以宁可跳过，也不能把玩家的存货一起退走。
                        continue;
                    }
                    slots.add(slot);
                    budget.put(item, left - stack.getCount());
                }
            }
        }
        return slots;
    }

    private static List<Item> coldFirst(Collection<Item> items, Map<Item, Long> lastTouched) {
        List<Item> list = new ArrayList<>(items);
        long[] touched = new long[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Long tick = lastTouched.get(list.get(i));
            touched[i] = tick == null ? Long.MIN_VALUE : tick;
        }
        int[] order = evictionOrder(touched);
        List<Item> sorted = new ArrayList<>(list.size());
        for (int index : order) {
            sorted.add(list.get(index));
        }
        return sorted;
    }

    static int[] evictionOrder(long[] lastTouched) {
        Integer[] indexes = new Integer[lastTouched.length];
        for (int i = 0; i < indexes.length; i++) {
            indexes[i] = i;
        }
        Arrays.sort(indexes, (a, b) -> Long.compare(lastTouched[a], lastTouched[b]));
        int[] order = new int[indexes.length];
        for (int i = 0; i < indexes.length; i++) {
            order[i] = indexes[i];
        }
        return order;
    }

    static Map<Item, Integer> measure(LocalPlayer player, List<Integer> slots) {
        Map<Item, Integer> batch = new LinkedHashMap<>();
        if (player == null) {
            return batch;
        }
        Inventory inventory = player.getInventory();
        for (int slot : slots) {
            if (slot < 0 || slot >= inventory.getContainerSize()) {
                continue;
            }
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            batch.merge(stack.getItem(), stack.getCount(), Integer::sum);
        }
        return batch;
    }

    static int countHeld(Inventory inventory, Item item) {
        int size = Math.min(MAIN_INVENTORY_SLOTS, inventory.getContainerSize());
        int total = 0;
        ItemStack sample = new ItemStack(item);
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, sample)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    static int countFreeSlots(Inventory inventory) {
        int size = Math.min(MAIN_INVENTORY_SLOTS, inventory.getContainerSize());
        int free = 0;
        for (int slot = 0; slot < size; slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                free++;
            }
        }
        return free;
    }

    static int countWarehouseSlots(Inventory inventory, Map<Item, Integer> injected) {
        int size = Math.min(MAIN_INVENTORY_SLOTS, inventory.getContainerSize());
        int count = 0;
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            Integer pending = injected.get(stack.getItem());
            if (pending != null && pending > 0
                    && ItemStack.isSameItemSameComponents(stack, new ItemStack(stack.getItem()))) {
                count++;
            }
        }
        return count;
    }
}
