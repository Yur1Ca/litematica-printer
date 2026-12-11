package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerRequestController.PendingOpen;
import me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerTargets.TargetChoice;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.ShulkerUtils;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Opens a supply box and checks its identity, deadline and contents before any withdrawal. */
final class QuickShulkerOpening {
    private QuickShulkerOpening() {}

    static boolean switchItem(QuickShulkerRequestController state) {
        // A return and an extraction share the menu session, including the wait for the first reply.
        if (state.cancellation.active()) return true;
        if (state.orderedStorage.isWaitingForRestoreContainer() || state.orderedStorage.isDraining()) {
            if (state.awaitingPrintSpace()) state.recheckAfterReturn = true;
            return true;
        }
        if (!state.lastNeedItemList.isEmpty() && !state.isOpenHandler) {
            LocalPlayer player = state.client.player;
            if (player == null) {
                state.clearSwitchRequest();
                return false;
            }
            AbstractContainerMenu sc = player.containerMenu;
            if (!sc.equals(player.inventoryMenu)) return true;
            if (state.waitingForOpenCooldown || state.recheckAfterReturn) {
                if (state.recheckAfterReturn && state.orderedStorage.hasPendingRestore()) return true;
                var runtime = RuntimeAccess.currentOrNull();
                var switchGuard = runtime == null ? null : runtime.inventorySwitchGuard();
                if (!sc.getCarried().isEmpty() || switchGuard != null && switchGuard.isWaiting()) return true;
                // A conflicted prediction cannot satisfy a queued request. Keep the existing withdrawal path.
                boolean canUseStock = !state.recheckAfterReturn || switchGuard == null || !switchGuard.printInventory().isConflicted();
                state.waitingForOpenCooldown = false;
                state.recheckAfterReturn = false;
                if (canUseStock && state.materialRequest != null && state.materialRequest.findAvailableItem(player) != null) {
                    state.clearSwitchRequest();
                    return false;
                }
            }
            if (Configs.Core.WORK_SWITCH.getBooleanValue() && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                    && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                    && !state.isPrintWithdrawal()
                    && state.orderedStorage.tryRestoreForInventoryPressure()) {
                return true;
            }

            if (Configs.Placement.QUICK_SHULKER.getBooleanValue()) {
                if (state.deferredPrintTarget != null && state.materialRequest != null && !state.deferredPrintTarget.getAsBoolean()) {
                    state.expiredPrintToken = state.materialRequest.token();
                } else if (openShulker(state, state.lastNeedItemList)) {
                    return true;
                }
            }
            state.clearSwitchRequest();
        }
        return false;
    }

    static void onContainerOpen(QuickShulkerRequestController state, int containerId, net.minecraft.world.inventory.MenuType<?> type) {
        if (expirePendingOpen(state)) return;
        if (state.isOpenHandler || state.orderedStorage.isWaitingForRestoreContainer()) {
            state.containerSession.opened(containerId, type);
        }
    }

    static boolean confirmContainer(QuickShulkerRequestController state, int containerId, java.util.List<ItemStack> items, ItemStack carried) {
        if (expirePendingOpen(state)) return false;
        if (!state.isOpenHandler && !state.orderedStorage.isWaitingForRestoreContainer()) return false;
        if (state.client == null || state.client.player == null || state.client.player.containerMenu == state.client.player.inventoryMenu
                || state.client.player.containerMenu.containerId != containerId || !state.containerSession.candidateStillCurrent()) return false;
        if (state.containerSession.owns(containerId)) return state.containerSession.ownsCurrentMenu();
        if (!state.containerSession.isCandidate(containerId)) return false;
        if (!state.orderedStorage.canConfirmRestoreOpening() || !state.containerSession.confirm(containerId, items, carried)) {
            if (PrinterDebug.BOX_REJECTED.sample()) PrinterDebug.log("box open rejected menu={} reason=contents_mismatch", containerId);
            // This is not our container: do not hide it, click it, close it or discard cursor ownership.
            if (state.orderedStorage.isWaitingForRestoreContainer()) {
                state.orderedStorage.rejectRestoreContainer();
                state.automatedContainerId = -1;
                ModLoadUtils.closeScreen = 0;
                state.containerSession.reset();
            } else {
                state.clearSwitchRequest();
            }
            ShulkerUtils.recoverFailedOpen();
            return false;
        }
        state.containerSession.bindOwnedMenu(state.client);
        if (state.pendingOpen != null) state.transferSource = state.pendingOpen.source();
        state.pendingOpen = null;
        state.automatedContainerId = containerId;
        state.orderedStorage.onContainerOpen(containerId);
        ShulkerUtils.clearOpenAttempt();
        ModLoadUtils.closeScreen = 0;
        if (PrinterDebug.BOX_READY.sample()) PrinterDebug.log("box open confirmed menu={}", containerId);
        // Only hide the screen after the server contents identify the expected box.
        // Removing this screen does not send a container-close packet (unlike onClose()).
        //#if MC > 260100
        //$$ var screen = state.client.gui.screen();
        //#else
        var screen = state.client.screen;
        //#endif
        if (screen instanceof AbstractContainerScreen<?> container
                && state.client.player != null && container.getMenu() == state.client.player.containerMenu
                && container.getMenu().containerId == containerId) {
            //#if MC > 260100
            //$$ state.client.gui.setScreen(null);
            //#else
            state.client.setScreen(null);
            //#endif
        }
        return true;
    }

    static boolean shouldSuppressContainerScreen(QuickShulkerRequestController state, Screen screen) {
        state.containerSession.screenChanging(screen);
        if (!(screen instanceof AbstractContainerScreen<?> container)) return false;
        if (expirePendingOpen(state)) return false;
        return activeContainerScreen(state) && state.client.player.containerMenu == container.getMenu()
                && (state.containerSession.ownsCurrentMenu() || state.containerSession.defer(state.client, container));
    }

    static boolean shouldSuppressContainerScreen(QuickShulkerRequestController state, int containerId) {
        return activeContainerScreen(state) && state.containerSession.owns(containerId) && state.containerSession.ownsCurrentMenu();
    }

    private static boolean activeContainerScreen(QuickShulkerRequestController state) {
        LocalPlayer player = state.client == null ? null : state.client.player;
        return (Configs.Core.WORK_SWITCH.getBooleanValue() || state.externalRequestAllowed || state.closingPendingOpen()
                || state.orderedStorage.returnsAfterStop() && state.orderedStorage.isWaitingForRestoreContainer())
                && Configs.Placement.QUICK_SHULKER.getBooleanValue()
                && player != null && player.containerMenu != player.inventoryMenu
                && (state.isOpenHandler || state.orderedStorage.isWaitingForRestoreContainer());
    }

    static boolean openShulker(QuickShulkerRequestController state, HashSet<Item> items) {
        boolean waitingForBox = false;
        boolean blockedBySpace = false;
        Set<Item> blockedMaterials = null;
        for (Item item : items) {
            AbstractContainerMenu sc = state.client.player.inventoryMenu;
            for (int i = 9; i < sc.slots.size(); i++) {
                var slot = sc.getSlot(i);
                var stack = slot.getItem();
                if (stack.getCount() != 1) continue;
                var write = state.containerSession.pendingWrite(state.client.player, i);
                var stock = write == null ? stack : write.updated;
                // Named shulker containers remain usable with right-click providers.
                if (!CarriedShulkerStock.isShulkerBox(stack) && (!stock.has(DataComponents.CONTAINER)
                        || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().contains("shulker_box"))) continue;
                var contents = state.carriedStock.decodedContents(slot.getContainerSlot(), stock);
                if (contents == null || !contents.counts().containsKey(item)) continue;
                var storedItems = contents.items();
                int reserved = state.orderedStorage.reservedSourceSlots(i, stock, storedItems);
                int source = findRequestedSlot(state, storedItems, item, reserved);
                OrderedStorageEntry counterpart = null;
                if (source < 0 && reserved != 0 && QuickShulkerTargets.mayRetrieveStoredCounterpart(state)) {
                    int stored = findRequestedSlot(state, storedItems, item, ~reserved);
                    if (stored >= 0) {
                        counterpart = state.orderedStorage.storedCounterpart(i, stock, storedItems, stored);
                        if (counterpart != null) source = stored;
                    }
                }
                if (source >= 0) {
                    if (write != null) {
                        waitingForBox |= write.waiting(state.client.player);
                        continue; // Other boxes can still satisfy this request immediately.
                    }
                    // Recheck live inventory/configuration for every external opening attempt.
                    TargetChoice choice = QuickShulkerTargets.selectTarget(state, sc, i, List.of(), counterpart != null);
                    boolean full = choice == TargetChoice.NO_SPACE;
                    if (choice == null || full && (counterpart != null || !QuickShulkerTargets.canReturnToSupplyBox(state, i, stock, storedItems, item))) {
                        blockedBySpace |= full && counterpart == null;
                        if (state.requestSource() == MaterialRequest.Source.PRINT) {
                            if (blockedMaterials == null) blockedMaterials = new HashSet<>();
                            blockedMaterials.add(item);
                        }
                        continue;
                    }
                    // Cooldown limits opening, not a pure lookup that can release missing materials.
                    if (state.shulkerCooldown > 0) {
                        state.waitingForOpenCooldown = state.materialRequest != null
                                && state.materialRequest.source() == MaterialRequest.Source.PRINT
                                && !state.externalRequestAllowed && !state.orderedStorage.hasPendingRestore()
                                && sc.getCarried().isEmpty();
                        return true;
                    }
                    try {
                        state.shulkerInventoryMenuSlot = i;
                        state.openingForSupplyReturn = full;
                        state.reservedSourceSlots = reserved;
                        state.firstSourceSlot = source;
                        state.storedCounterpart = counterpart;
                        if (PrinterDebug.BOX_OPEN.sample()) PrinterDebug.log("box open sourceSlot={} item={} mode={}",
                                i, item, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue());
                        state.containerSession.begin(stack, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue()
                                == me.aleksilassila.litematica.printer.enums.QuickShulkerModeType.CLICK_SLOT, storedItems);
                        var requestSource = state.requestSource();
                        if (!ShulkerUtils.openShulker(stack, state.shulkerInventoryMenuSlot)) {
                            state.containerSession.reset();
                            state.shulkerInventoryMenuSlot = -1;
                            continue;
                        }
                        ModLoadUtils.closeScreen++;
                        state.isOpenHandler = true;
                        if (!state.printSpaceWaits.isEmpty()) state.printSpaceWaits.remove(item);
                        if (!state.openingForSupplyReturn) state.deferredPrintTarget = null;
                        state.pendingOpen = PendingOpen.sent(state.client, state.nanoTime.getAsLong(), requestSource);
                        state.shulkerCooldown = Configs.Placement.QUICK_SHULKER_COOLDOWN.getIntegerValue();
                        return true;
                    } catch (Exception e) {
                        Reference.LOGGER.warn("Quick Shulker open failed at inventory slot {}", i, e);
                    }
                }
            }
        }
        if (waitingForBox) return true;
        boolean returning = blockedBySpace && Configs.Core.WORK_SWITCH.getBooleanValue()
                && Configs.Placement.STORE_ORDERLY.getBooleanValue()
                && state.isPrintWithdrawal()
                && state.orderedStorage.tryRestoreForBlockedPrintWithdrawal();
        if (returning && state.materialRequest != null && state.materialRequest.source() == MaterialRequest.Source.PRINT) {
            state.recheckAfterReturn = true;
        }
        if (!returning && blockedMaterials != null) state.printSpaceWaits.addAll(blockedMaterials);
        return returning;
    }

    private static int findRequestedSlot(QuickShulkerRequestController state, List<ItemStack> contents, Item item, int reserved) {
        for (int slot = 0; slot < Math.min(27, contents.size()); slot++) {
            ItemStack stack = contents.get(slot);
            if ((reserved & (1 << slot)) == 0 && stack.is(item) && QuickShulkerTargets.acceptsStoredStack(state, stack)) return slot;
        }
        return -1;
    }

    static boolean expirePendingOpen(QuickShulkerRequestController state) {
        var open = state.pendingOpen;
        if (open == null) return false;
        if (state.client.player != open.player() || state.client.level != open.level() || state.client.getConnection() != open.connection()) {
            state.discardForClientScopeChange();
            ShulkerUtils.clearOpenAttempt();
            return true;
        }
        if (state.nanoTime.getAsLong() - open.sentAt() < open.waitNanos()) return false;
        if (PrinterDebug.BOX_TIMEOUT.sample()) PrinterDebug.log("box timeout waiting for contents");
        state.pendingOpen = null;
        state.resetRuntime();
        return true;
    }
}
