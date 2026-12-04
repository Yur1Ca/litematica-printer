package me.aleksilassila.litematica.printer.utils.mods;

import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.inventory.PickBlockRequestPolicy;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerInvocationPolicy;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerDiagnostics;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Compatibility boundary for pick-block and the historical quick-shulker implementation.
 *
 * <p>User pick requests enter the shared material coordinator here. The class name is retained
 * because existing printer code also uses it for Quick Shulker lifecycle callbacks.</p>
 */
public final class QuickShulkerBridge {
    private QuickShulkerBridge() {
    }

    public static void requestItem(Item item) {
        if (item != null) {
            requestItem(item, MaterialRequest.Source.OTHER);
        }
    }

    public static MaterialReservation requestItem(Item item, MaterialRequest.Source source) {
        if (item == null) {
            return new MaterialReservation(0L, MaterialReservation.State.UNAVAILABLE);
        }
        return RuntimeAccess.get().materialRequests().request(item, source);
    }

    public static MaterialReservation requestItems(Item[] items, MaterialRequest.Source source) {
        if (items == null || items.length == 0) {
            return new MaterialReservation(0L, MaterialReservation.State.UNAVAILABLE);
        }
        return RuntimeAccess.get().materialRequests().request(items, source);
    }

    /** Submits one ordered provider request for vanilla or Litematica pick-block. */
    public static boolean handlePickBlock(LocalPlayer player, Item item) {
        return handleMissingPickBlock(player, item, null);
    }

    private static boolean handleMissingPickBlock(LocalPlayer player, Item item, ItemStack exactStack) {
        Minecraft client = Minecraft.getInstance();
        if (player == null || item == null || item == Items.AIR
                || client.gameMode == null
                || !QuickShulkerInvocationPolicy.allowsPickBlock(
                        player.getAbilities().instabuild,
                        player.isSpectator()
                )) {
            return false;
        }
        if (TakeItOutUtils.isAwaitingStack()) return true;
        if (player.containerMenu != player.inventoryMenu) return inventoryOperationPending();
        if (exactStack != null ? player.getInventory().findSlotMatchingItem(exactStack) >= 0
                : InventoryUtils.playerHasItemInInventory(player, item)) {
            return inventoryOperationPending();
        }

        return requestMissingPick(item, exactStack);
    }

    public static boolean handleRealPickBlock(Minecraft client, ItemStack picked) {
        if (picked.isEmpty()) return false;
        if (inventoryOperationPending()) return true;
        var player = client.player;
        if (player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()) return true;
        if (InventoryUtils.pickBlockToHand(client, picked)) return true;
        return requestMissingPick(picked.getItem(), picked);
    }

    private static boolean requestMissingPick(Item item, ItemStack stack) {
        var runtime = RuntimeAccess.get();
        var requests = runtime.materialRequests();
        boolean alreadyPending = requests.isBusy();
        if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            runtime.quickShulkerAdapter().allowExternalRequest();
        }

        MaterialReservation reservation = stack != null
                ? requests.requestMissingPick(stack) : requests.requestMissingPick(item);
        return alreadyPending
                || PickBlockRequestPolicy.shouldConsume(reservation.state())
                || inventoryOperationPending();
    }

    public static boolean blockForeignSchematicPick(LocalPlayer player, ItemStack stack) {
        if (inventoryOperationPending() || RuntimeAccess.get().hasPendingMaterialRequest()
                || player.containerMenu != player.inventoryMenu) return true;
        if (!stack.getComponentsPatch().isEmpty() && player.getInventory().findSlotMatchingItem(stack) < 0) return true;
        return protectsStoredCounterpart(stack);
    }

    public static boolean protectsStoredCounterpart(ItemStack stack) {
        return TakeItOutUtils.isLoaded() && RuntimeAccess.get().quickShulkerAdapter().protectsStoredCounterpart(stack.getItem());
    }

    /** Guards native selection without turning a foreign input into a material request. */
    public static boolean inventoryOperationPending() {
        var broker = RuntimeAccess.get().actionBroker();
        return TakeItOutUtils.isAwaitingStack() || broker.isResourceHeld(ResourceLease.INVENTORY)
                || broker.isResourceHeld(ResourceLease.CONTAINER)
                || broker.isResourceHeld(ResourceLease.MAIN_HAND);
    }

    public static boolean handlePickBlock(LocalPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) {
            return false;
        }
        return handleMissingPickBlock(player, stack.getItem(),
                stack.getComponentsPatch().isEmpty() ? null : stack);
    }

    public static boolean handleEasyPlacePickBlock(LocalPlayer player, ItemStack stack) {
        if (player != null && stack != null && !stack.isEmpty() && !stack.getComponentsPatch().isEmpty()
                && ItemStack.isSameItemSameComponents(player.getOffhandItem(), stack)) {
            return inventoryOperationPending();
        }
        return handlePickBlock(player, stack);
    }

    public static boolean switchItem() {
        return Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && RuntimeAccess.get().quickShulkerAdapter().switchItem();
    }

    public static boolean hasPendingRequest() {
        return RuntimeAccess.get().quickShulkerAdapter().hasPendingRequest();
    }

    public static boolean isOpenHandler() {
        return RuntimeAccess.get().quickShulkerAdapter().isOpenHandler();
    }

    public static boolean shouldPause() {
        return RuntimeAccess.get().quickShulkerAdapter().shouldPause();
    }

    public static boolean shouldSuppressContainerScreen(net.minecraft.client.gui.screens.Screen screen) {
        var runtime = RuntimeAccess.currentOrNull();
        return runtime != null && runtime.quickShulkerAdapter() != null
                && runtime.quickShulkerAdapter().shouldSuppressContainerScreen(screen);
    }

    public static boolean shouldSuppressContainerScreen(int containerId) {
        var runtime = RuntimeAccess.currentOrNull();
        return runtime != null && runtime.quickShulkerAdapter() != null
                && runtime.quickShulkerAdapter().shouldSuppressContainerScreen(containerId);
    }

    public static void onContainerOpen(int containerId, net.minecraft.world.inventory.MenuType<?> type) {
        if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            RuntimeAccess.get().quickShulkerAdapter().onContainerOpen(containerId, type);
        }
    }

    public static void onTick() {
        // An already-sent click can be acknowledged after either feature switch is turned off.
        ShulkerUtils.tickRecovery();
        RuntimeAccess.get().quickShulkerAdapter().tick();
    }

    public static void onSlotUpdate(int containerId, int slot, ItemStack stack) {
        if (QuickShulkerDiagnostics.enabled()) logServerSlot(containerId, slot, stack);
        RuntimeAccess.get().quickShulkerAdapter().onSlotUpdate(containerId, slot, stack);
    }

    private static void logServerSlot(int containerId, int slot, ItemStack stack) {
        QuickShulkerDiagnostics.log("server-slot menu=" + containerId + " slot=" + slot
                + " stack=" + QuickShulkerDiagnostics.stack(stack));
    }

    public static void onInventoryContent(int containerId, java.util.List<ItemStack> items, ItemStack carried) {
        var player = Minecraft.getInstance().player;
        if (player != null && containerId == player.containerMenu.containerId) {
            if (QuickShulkerDiagnostics.enabled()) {
                for (int i = 0; i < items.size(); i++) logServerSlot(containerId, i, items.get(i));
                logServerSlot(-1, -1, carried);
            }
            RuntimeAccess.get().quickShulkerAdapter().onInventoryContent(containerId, items, carried);
        }
    }

    public static void onMainHandUse(LocalPlayer player, boolean usedStack) {
        if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
            RuntimeAccess.get().quickShulkerAdapter().onMainHandUse(player, usedStack);
        }
    }

    public static void resetRuntime() {
        RuntimeAccess.get().quickShulkerAdapter().reset();
    }
}
