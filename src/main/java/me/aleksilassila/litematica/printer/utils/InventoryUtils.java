package me.aleksilassila.litematica.printer.utils;

import fi.dy.masa.litematica.util.EntityUtils;
import fi.dy.masa.malilib.gui.Message;
import fi.dy.masa.malilib.util.InfoUtils;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.EasyPlaceUtilsAccessor;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.mixin_extension.MultiPlayerGameModeExtension;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaPickSlotAdapter;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import me.aleksilassila.litematica.printer.utils.mods.QuickShulkerBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.function.Predicate;

import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;

import static fi.dy.masa.malilib.util.InventoryUtils.*;

@SuppressWarnings({"DataFlowIssue", "SpellCheckingInspection", "GrazieInspection"})
public class InventoryUtils {
    private static final Minecraft client = Minecraft.getInstance();
    private static final int OFFHAND_SLOT_INDEX = 40;
    public static int getSelectedSlot(Inventory inventory) {
        return inventory.getSelectedSlot();
    }

    public static void setSelectedSlot(Inventory inventory, int slot) {
        inventory.setSelectedSlot(slot);
    }

    public static NonNullList<ItemStack> getMainStacks(Inventory inventory) {
        return inventory.getNonEquipmentItems();
    }

    public static boolean isMaterialSlot(int slot) {
        return MaterialSelector.isMaterialSlot(slot);
    }

    /** Basic vanilla items cannot place a block if the target of a right click changed. */
    public static boolean isPassiveInteractionItem(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem().getClass() == Item.class && stack.getComponentsPatch().isEmpty()
                && BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals("minecraft");
    }

    public static boolean playerHasAccessToItem(LocalPlayer playerEntity, Item item) {
        return playerHasAccessToItems(playerEntity, item);
    }

    public static boolean playerHasItemInInventory(LocalPlayer playerEntity, Item item) {
        return playerHasItemInInventory(playerEntity, item, VoidWarehouseTriggerItem::isUsableAsMaterial);
    }

    public static boolean playerHasItemInInventory(LocalPlayer playerEntity, Item item,
                                                    java.util.function.Predicate<ItemStack> predicate) {
        return playerHasItemInInventory(playerEntity, item, predicate, 1);
    }

    public static boolean playerHasItemInInventory(LocalPlayer playerEntity, Item item,
                                                    java.util.function.Predicate<ItemStack> predicate,
                                                    int minimumCount) {
        if (playerEntity == null || item == null) {
            return false;
        }
        if (PlayerUtils.getAbilities(playerEntity).instabuild) {
            return true;
        }
        Inventory inventory = playerEntity.getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (!isMaterialSlot(slot)) continue;
            ItemStack stack = inventory.getItem(slot);
            if (stack.is(item) && predicate.test(stack)) {
                count += stack.getCount();
                if (count >= minimumCount) return true;
            }
        }
        return false;
    }

    public static boolean playerHasAccessToItems(LocalPlayer playerEntity, Item... items) {
        if (items == null || items.length == 0) return true;
        if (playerEntity == null) return false;
        if (PlayerUtils.getAbilities(playerEntity).instabuild) return true;
        if (!playerEntity.containerMenu.equals(playerEntity.inventoryMenu)) return false;
        Inventory inventory = playerEntity.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (!isMaterialSlot(i)) continue;
            ItemStack stack = inventory.getItem(i);
            if (VoidWarehouseTriggerItem.isTrigger(stack)) continue;
            Item inventoryItem = stack.getItem();
            for (Item item : items) {
                if (inventoryItem == item) {
                    return true;
                }
            }
        }
        QuickShulkerBridge.requestItems(items, MaterialRequest.Source.PRINT);
        return false;
    }

    public static boolean setPickedItemToHand(ItemStack stack, Minecraft mc) {
        return mc.player != null && setPickedItemToHand(findLooseSlot(mc.player, stack), stack, mc);
    }

    public static int findLooseSlot(LocalPlayer player, ItemStack stack) {
        int slot = player.getInventory().findSlotMatchingItem(stack);
        if (slot >= 0 || stack.isEmpty()) return slot;
        return ItemStack.isSameItemSameComponents(player.getOffhandItem(), stack) ? OFFHAND_SLOT_INDEX : -1;
    }

    /** A real block pick uses vanilla's hotbar preference and swaps the slot we actually found. */
    public static boolean pickBlockToHand(Minecraft mc, ItemStack picked) {
        var player = mc.player;
        var inventory = player.getInventory();
        int slot = findLooseSlot(player, picked);
        if (slot < 0) return false;
        int hotbar = slot;
        if (!Inventory.isHotbarSlot(slot)) {
            hotbar = inventory.getSuitableHotbarSlot();
            // Player-menu slots 9..35 have the same indices as main inventory slots.
            clickInventorySwap(mc, slot == OFFHAND_SLOT_INDEX ? InventoryMenu.SHIELD_SLOT : slot, hotbar);
            if (!ItemStack.isSameItemSameComponents(inventory.getItem(hotbar), picked)) return true;
        }
        if (hotbar != inventory.getSelectedSlot()) setHotbarSlot(hotbar, inventory);
        return true;
    }

    public static void setHotbarSlot(int slot, Inventory inventory) {
        setSelectedSlot(inventory, slot);
        syncSelectedHotbarSlot();
    }

    public static void syncSelectedHotbarSlot() {
        LocalPlayer player = client.player;
        ClientPacketListener connection = client.getConnection();
        if (player == null || connection == null) {
            return;
        }
        int slot = getSelectedSlot(player.getInventory());
        connection.send(new ServerboundSetCarriedItemPacket(slot));
        if (client.gameMode instanceof MultiPlayerGameModeExtension mode) mode.litematica_printer$recordSentHotbarSlot(slot);
    }

    public static boolean setPickedItemToHand(int sourceSlot, ItemStack stack, Minecraft mc) {
        return setPickedItemToHand(sourceSlot, stack, mc, false);
    }

    static boolean setPickedItemToHand(int sourceSlot, ItemStack stack, Minecraft mc, boolean useSwappedHand) {
        if (mc.player == null) return false;
        Player player = mc.player;
        Inventory inventory = player.getInventory();
        // 目标物品在热键栏中
        if (Inventory.isHotbarSlot(sourceSlot)) {
            setHotbarSlot(sourceSlot, inventory);
            return true;
        }
        // A window-0 inventory swap is discarded while another menu is active. Do not
        // change the selected slot or claim success for a click vanilla will ignore.
        if (player.containerMenu != player.inventoryMenu || useSwappedHand && !player.inventoryMenu.getCarried().isEmpty()) return false;
        boolean creative = EntityUtils.isCreativeMode(player);
        if (!creative && !isMaterialSlot(sourceSlot)) return false;
        if (InventoryUtilsAccessor.getPICK_BLOCKABLE_SLOTS().isEmpty()) {
            showMessageWithCooldown(Message.MessageType.WARNING, "litematica.message.warn.pickblock.no_valid_slots_configured");
            return false;
        }
        int hotbarSlot = InventoryUtilsAccessor.getEmptyPickBlockableHotbarSlot(inventory);
        if (hotbarSlot == -1) {
            hotbarSlot = LitematicaPickSlotAdapter.selectNextAvailable(player);
        }
        if (hotbarSlot == -1) {
            showMessageWithCooldown(Message.MessageType.WARNING, "litematica.message.warn.pickblock.no_suitable_slot_found");
            return false;
        }
        setHotbarSlot(hotbarSlot, inventory);
        if (mc.gameMode == null) return false;
        if (creative) {
            getMainStacks(inventory).set(hotbarSlot, stack.copy());
            mc.gameMode.handleCreativeModeItemAdd(player.getMainHandItem(), 36 + hotbarSlot);
            return true;
        }
        EasyPlaceUtilsAccessor.callSetEasyPlaceLastPickBlockTime();
        int menuSlot = sourceSlot == OFFHAND_SLOT_INDEX ? InventoryMenu.SHIELD_SLOT : sourceSlot;
        boolean swapped = clickInventorySwap(mc, menuSlot, hotbarSlot);
        if (useSwappedHand && !swapped) {
            RuntimeAccess.get().inventorySwitchGuard().markSwitchIfNeeded(stack.getItem());
            return false;
        }
        return true;
    }

    /** 获取玩家副手的物品栈。 */
    public static ItemStack getOffhandStack(Player player) {
        // 直接通过固定槽位40获取，无版本专属字段依赖
        return player.getInventory().getItem(OFFHAND_SLOT_INDEX);
    }

    /**
     * 将指定物品切换/设置到副手（核心方法，无选中格子逻辑）
     *
     * @param stack 要放到副手的物品栈
     * @param mc    Minecraft实例
     * @return 是否切换成功
     */
    public static boolean setItemToOffhand(ItemStack stack, Minecraft mc) {
        if (mc.player == null) return false;
        Player player = mc.player;

        // 1. 检查副手已有该物品，直接返回成功（避免重复操作）
        boolean isAlreadyInOffhand = areStacksEqual(stack, getOffhandStack(player));
        if (isAlreadyInOffhand) {
            return true;
        }
        if (player.containerMenu != player.inventoryMenu) {
            return false;
        }

        // 2. 创造模式：直接设置副手物品（无需交换）
        if (EntityUtils.isCreativeMode(player)) {
            player.getInventory().setItem(OFFHAND_SLOT_INDEX, stack.copy());
            client.gameMode.handleCreativeModeItemAdd(getOffhandStack(player), OFFHAND_SLOT_INDEX);
            return true;
        }

        // 3. 生存模式：找到物品所在槽位，交换到副手
        int sourceSlot = findSlotWithItem(player.inventoryMenu, stack, true);
        if (sourceSlot == -1) {
            InfoUtils.showGuiOrInGameMessage(Message.MessageType.WARNING, "litematica.message.warn.pickblock.no_suitable_slot_found");
            return false;
        }

        if (client.gameMode == null) {
            return false;
        }
        return swapInventorySlotToOffhand(mc, sourceSlot);
    }

    public static boolean swapInventorySlotToOffhand(Minecraft mc, int menuSlot) {
        var player = mc.player;
        if (player == null || mc.gameMode == null || player.containerMenu != player.inventoryMenu
                || !player.inventoryMenu.getCarried().isEmpty()) return false;
        clickInventorySwap(mc, menuSlot, OFFHAND_SLOT_INDEX);
        return true;
    }

    private static boolean clickInventorySwap(Minecraft mc, int menuSlot, int handSlot) {
        var player = mc.player;
        var inventory = player.getInventory();
        var source = player.inventoryMenu.getSlot(menuSlot);
        var beforeSource = source.getItem();
        var beforeHand = inventory.getItem(handSlot);
        mc.gameMode.handleContainerInput(player.inventoryMenu.containerId, menuSlot, handSlot, ContainerInput.SWAP, player);
        var runtime = RuntimeAccess.currentOrNull();
        boolean swapped = source.container == inventory && source.getContainerSlot() != handSlot
                && ItemStack.matches(beforeHand, source.getItem()) && ItemStack.matches(beforeSource, inventory.getItem(handSlot));
        if (swapped && runtime != null) {
            var guard = runtime.inventorySwitchGuard();
            if (guard != null) {
                var modules = runtime.modules();
                boolean printing = modules != null && modules.print().isExecutingPlacement();
                guard.printInventory().recordSwap(source.getContainerSlot(), beforeHand, handSlot, beforeSource, printing);
            }
            if (runtime.quickShulkerAdapter() != null) {
                runtime.quickShulkerAdapter().onPrinterInventorySwap(source.getContainerSlot(), beforeSource, handSlot, beforeHand);
            }
        }
        return swapped;
    }

    // ========== 新增：副手核心方法（无选中格子逻辑） ==========

    private static void showMessageWithCooldown(Message.MessageType type, String messageKey) {
        long currentTime = System.currentTimeMillis();
        if (!RuntimeAccess.get().inventoryMessageCooldown().shouldSend(messageKey, currentTime)) {
            return;
        }
        InfoUtils.showGuiOrInGameMessage(type, messageKey);
    }

    public static boolean switchToBestTool(LocalPlayer player, BlockState blockState) {
        ClientLevel level = client.level;
        BlockPos pos = player == null ? null : player.blockPosition();
        return ToolInventorySelector.switchToBestTool(client, player, blockState, level, pos);
    }

    public static boolean switchToBestTool(LocalPlayer player, BlockState blockState, BlockPos pos) {
        return ToolInventorySelector.switchToBestTool(client, player, blockState, client.level, pos);
    }

    public static boolean switchToItems(LocalPlayer player, Item[] items) {
        return switchToItems(player, items, -1);
    }

    public static boolean switchToItems(LocalPlayer player, Item[] items, MaterialRequest.Source source) {
        return MaterialSelector.switchToItems(player, items, -1, source);
    }

    public static boolean switchToItemsWithReserve(LocalPlayer player, Item[] items, int reserveCount) {
        return switchToItems(player, items, Math.max(0, reserveCount));
    }

    private static boolean switchToItems(LocalPlayer player, Item[] items, int reserveCount) {
        return MaterialSelector.switchToItems(player, items, reserveCount);
    }

    public static boolean playerHasAccessToMatchingStack(
            LocalPlayer playerEntity,
            ItemStack creativeFallback,
            Predicate<ItemStack> predicate
    ) {
        if (playerEntity == null || predicate == null) {
            return false;
        }
        if (PlayerUtils.getAbilities(playerEntity).instabuild) {
            return creativeFallback != null && predicate.test(creativeFallback);
        }
        if (!playerEntity.containerMenu.equals(playerEntity.inventoryMenu)) {
            return false;
        }
        Inventory inventory = playerEntity.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (!isMaterialSlot(slot)) continue;
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && VoidWarehouseTriggerItem.isUsableAsMaterial(stack) && predicate.test(stack)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isHoldingAnyItem(LocalPlayer player, Item[] items) {
        if (items == null || items.length == 0) {
            return true;
        }
        Item heldItem = player.getMainHandItem().getItem();
        if (VoidWarehouseTriggerItem.isTrigger(player.getMainHandItem())) return false;
        for (Item item : items) {
            if (heldItem.equals(item)) {
                return true;
            }
        }
        return false;
    }

    /** Search local stacks when block-state components can change how a rejected material places. */
    public static boolean switchToBlockStateVariant(LocalPlayer player, Item[] allowed, Predicate<ItemStack> canPlace) {
        ItemStack rejected = player.getMainHandItem();
        return switchToMatchingStack(player, stack -> {
            if ((!stack.has(DataComponents.BLOCK_STATE) && !rejected.has(DataComponents.BLOCK_STATE))
                    || ItemStack.isSameItemSameComponents(stack, rejected)) return false;
            for (Item item : allowed) {
                if (stack.is(item)) return canPlace.test(stack);
            }
            return false;
        }, ItemStack.EMPTY);
    }

    public static boolean switchToMatchingStack(
            LocalPlayer player,
            Predicate<ItemStack> predicate,
            ItemStack creativeFallback
    ) {
        return switchToMatchingStack(player, predicate, creativeFallback, -1);
    }

    public static boolean switchToMatchingStackWithReserve(
            LocalPlayer player,
            Predicate<ItemStack> predicate,
            ItemStack creativeFallback,
            int reserveCount
    ) {
        return switchToMatchingStack(player, predicate, creativeFallback, Math.max(0, reserveCount));
    }

    private static boolean switchToMatchingStack(
            LocalPlayer player,
            Predicate<ItemStack> predicate,
            ItemStack creativeFallback,
            int reserveCount
    ) {
        return MaterialSelector.switchToMatchingStack(player, predicate, creativeFallback, reserveCount);
    }

    /**
     * 返回当前物品最多还能安全尝试消耗的次数。
     * {@link Integer#MAX_VALUE} 表示该物品不受保留数量限制。
     */
    public static int getConsumableSurplus(
            LocalPlayer player,
            ItemStack stack,
            @Nullable Predicate<ItemStack> requiredStackPredicate,
            int reserveCount
    ) {
        return MaterialSelector.getConsumableSurplus(player, stack, requiredStackPredicate, reserveCount);
    }

    public static ItemStack findReserveBlockedStack(
            LocalPlayer player,
            Item[] items,
            @Nullable Predicate<ItemStack> requiredStackPredicate,
            int reserveCount
    ) {
        return MaterialSelector.findReserveBlockedStack(player, items, requiredStackPredicate, reserveCount);
    }

}
