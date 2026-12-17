package me.aleksilassila.litematica.printer.integration.inventory;

import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.client.player.LocalPlayer;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.LeavesBlock;

import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Immutable, tokenized request for one logical material requirement. */
public record MaterialRequest(
        long token,
        List<Item> acceptedItems,
        Item preferredItem,
        int minimumCount,
        Source source,
        boolean emptyShulkerOnly,
        DataComponentPatch requiredComponents,
        Map<Item, Integer> otherReserveMinimums,
        int stackReserve
) {
    public MaterialRequest(long token, List<Item> acceptedItems, Item preferredItem, int minimumCount, Source source,
                           boolean emptyShulkerOnly, DataComponentPatch requiredComponents, Map<Item, Integer> otherReserveMinimums) {
        this(token, acceptedItems, preferredItem, minimumCount, source, emptyShulkerOnly,
                requiredComponents, otherReserveMinimums, -1);
    }
    public MaterialRequest(long token, List<Item> acceptedItems, Item preferredItem, int minimumCount, Source source,
                           boolean emptyShulkerOnly, DataComponentPatch requiredComponents) {
        this(token, acceptedItems, preferredItem, minimumCount, source, emptyShulkerOnly, requiredComponents, null);
    }
    public MaterialRequest(long token, List<Item> acceptedItems, Item preferredItem, int minimumCount, Source source) {
        this(token, acceptedItems, preferredItem, minimumCount, source, false);
    }
    public MaterialRequest(long token, List<Item> acceptedItems, Item preferredItem, int minimumCount, Source source,
                           boolean emptyShulkerOnly) {
        this(token, acceptedItems, preferredItem, minimumCount, source, emptyShulkerOnly, null);
    }
    public MaterialRequest {
        if (token <= 0L) throw new IllegalArgumentException("token must be positive");
        if (acceptedItems == null || acceptedItems.isEmpty()) {
            throw new IllegalArgumentException("acceptedItems must not be empty");
        }
        LinkedHashSet<Item> normalized = new LinkedHashSet<>();
        for (Item item : acceptedItems) {
            if (item == null) throw new IllegalArgumentException("acceptedItems must not contain null");
            normalized.add(item);
        }
        acceptedItems = List.copyOf(normalized);
        if (preferredItem == null || !acceptedItems.contains(preferredItem)) {
            throw new IllegalArgumentException("preferredItem must be accepted");
        }
        if (minimumCount <= 0) throw new IllegalArgumentException("minimumCount must be positive");
        if (source == null) throw new IllegalArgumentException("source must not be null");
        if (otherReserveMinimums != null) otherReserveMinimums = Map.copyOf(otherReserveMinimums);
    }

    public static MaterialRequest single(long token, Item item, int minimumCount, Source source) {
        return new MaterialRequest(token, List.of(item), item, minimumCount, source);
    }

    public static MaterialRequest pick(long token, ItemStack stack) {
        if (stack == null || stack.isEmpty()) throw new IllegalArgumentException("pick stack must not be empty");
        var components = stack.getComponentsPatch();
        return new MaterialRequest(token, List.of(stack.getItem()), stack.getItem(), 1, Source.PICK_BLOCK,
                false, components);
    }

    public boolean hasCustomComponents() {
        return requiredComponents != null && !requiredComponents.isEmpty();
    }

    public boolean accepts(Item item) {
        return item != null && this.acceptedItems.contains(item);
    }

    /** One newly delivered consumable is enough to retry selection, even for single-item providers. */
    MaterialRequest forReservedPrint(LocalPlayer player) {
        int reserve = PrintReservePolicy.activeStackReserve();
        if (reserve >= 0) {
            // Provider completion requires an actually consumable stack, not a sum of protected stacks.
            return new MaterialRequest(token, acceptedItems, preferredItem, 1, source,
                    emptyShulkerOnly, requiredComponents, Map.of(), reserve);
        }
        int preferredMinimum = 1;
        Map<Item, Integer> others = acceptedItems.size() == 1 ? Map.of() : new HashMap<>();
        for (ItemStack stack : InventoryUtils.getMainStacks(player.getInventory())) {
            if (!acceptsStack(stack) || stack.isDamageableItem()) continue;
            if (stack.is(preferredItem)) preferredMinimum += stack.getCount();
            else others.put(stack.getItem(), others.getOrDefault(stack.getItem(), 1) + stack.getCount());
        }
        return new MaterialRequest(token, acceptedItems, preferredItem, preferredMinimum, source,
                emptyShulkerOnly, requiredComponents, others);
    }

    public boolean isReservedPrint() { return otherReserveMinimums != null; }

    public Item findAvailableItem(LocalPlayer player) {
        if (isReservedPrint()) {
            if (player == null) return null;
            if (stackReserve >= 0) {
                for (Item item : acceptedItems) {
                    for (ItemStack stack : InventoryUtils.getMainStacks(player.getInventory())) {
                        if (stack.is(item) && acceptsStack(stack)
                                && PrintReservePolicy.allowance(stack, stackReserve) > 0) return item;
                    }
                    ItemStack offhand = player.getOffhandItem();
                    if (offhand.is(item) && acceptsStack(offhand)
                            && PrintReservePolicy.allowance(offhand, stackReserve) > 0) return item;
                }
                return null;
            }
            for (Item item : acceptedItems) {
                int needed = item == preferredItem ? minimumCount : otherReserveMinimums.getOrDefault(item, 1);
                for (ItemStack stack : InventoryUtils.getMainStacks(player.getInventory())) {
                    if (!stack.is(item) || !acceptsStack(stack)) continue;
                    needed -= stack.getCount();
                    if (stack.isDamageableItem() || needed <= 0) return item;
                }
                ItemStack offhand = player.getOffhandItem();
                if (offhand.is(item) && offhand.isDamageableItem() && acceptsStack(offhand)) return item;
            }
            return null;
        }
        if (requiredComponents != null) {
            if (player == null) return null;
            for (ItemStack stack : InventoryUtils.getMainStacks(player.getInventory())) {
                if (acceptsStack(stack)) return preferredItem;
            }
            return acceptsStack(player.getOffhandItem()) ? preferredItem : null;
        }
        for (Item item : acceptedItems) {
            if (InventoryUtils.playerHasItemInInventory(player, item, this::acceptsStack, minimumCount)) return item;
        }
        return null;
    }

    public boolean acceptsStack(ItemStack stack) {
        return stack != null && !stack.isEmpty() && accepts(stack.getItem())
                && (requiredComponents == null || requiredComponents.equals(stack.getComponentsPatch()))
                && acceptsPrintProperties(stack)
                && me.aleksilassila.litematica.printer.utils.VoidWarehouseTriggerItem.isUsableAsMaterial(stack)
                && (!this.emptyShulkerOnly || isEmptyShulker(stack));
    }

    public boolean acceptsPrintProperties(ItemStack stack) {
        return source != Source.PRINT || requiredComponents != null || !isNaturalLeafStack(stack);
    }

    // A Creative stack can override vanilla's persistent leaf state even after switching to Survival.
    public static boolean isNaturalLeafStack(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item) || !(item.getBlock() instanceof LeavesBlock)) return false;
        var properties = stack.get(DataComponents.BLOCK_STATE);
        return properties != null && Boolean.FALSE.equals(properties.get(LeavesBlock.PERSISTENT));
    }

    public static boolean isEmptyShulker(net.minecraft.world.item.ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem() instanceof net.minecraft.world.item.BlockItem item
                && item.getBlock() instanceof net.minecraft.world.level.block.ShulkerBoxBlock
                && fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(stack, -1).stream()
                        .allMatch(net.minecraft.world.item.ItemStack::isEmpty);
    }

    public enum Source {
        PRINT, FILL, FLUID, MINE, COVER, BEDROCK,
        PICK_BLOCK,
        OTHER
    }
}
