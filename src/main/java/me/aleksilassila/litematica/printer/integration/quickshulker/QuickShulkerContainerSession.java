package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.QuickShulkerModeType;
import me.aleksilassila.litematica.printer.utils.minecraft.InventorySyncPackets;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.ShulkerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An open-screen packet is only a candidate; initial contents must match the source box. */
final class QuickShulkerContainerSession {
    private List<ItemStack> expected;
    private ItemStack sourceBox = ItemStack.EMPTY;
    private final Map<Integer, PendingWrite> writes = new HashMap<>();
    private boolean clickMode;
    private int candidateId = -1;
    private MenuType<?> candidateType;
    private int ownedId = -1;
    private MenuScope ownedMenu;
    private DeferredScreen deferred;

    // Right-click plugins may write the carried item only after the confirmed menu is closed.
    static final class PendingWrite {
        final ItemStack previous, updated;
        final int tick;
        InventorySyncPackets.SyncFence refreshStart;

        PendingWrite(ItemStack previous, ItemStack updated, int tick) {
            this.previous = previous.copy();
            this.updated = updated;
            this.tick = tick;
        }

        boolean waiting(LocalPlayer player) { return player.tickCount - tick < 40; }
    }

    private record MenuScope(Minecraft client, LocalPlayer player, ClientLevel level,
                             ClientPacketListener connection, AbstractContainerMenu menu) {
        MenuScope(Minecraft client) {
            this(client, client.player, client.level, client.getConnection(), client.player.containerMenu);
        }

        boolean current() {
            return client.player == player && client.level == level && client.getConnection() == connection
                    && player.containerMenu == menu;
        }
    }

    private record DeferredScreen(MenuScope scope, AbstractContainerScreen<?> screen) {
        void restore() {
            Minecraft client = scope.client();
            if (scope.current() && currentScreen(client) == null) {
                //#if MC > 260100
                //$$ client.gui.setScreen(screen);
                //#else
                client.setScreen(screen);
                //#endif
            }
        }
    }

    private static Screen currentScreen(Minecraft client) {
        //#if MC > 260100
        //$$ return client.gui.screen();
        //#else
        return client.screen;
        //#endif
    }

    void begin(ItemStack box, boolean clickMode) {
        begin(box, clickMode, fi.dy.masa.malilib.util.InventoryUtils.getStoredItems(box, -1));
    }

    void begin(ItemStack box, boolean clickMode, List<ItemStack> stored) {
        reset();
        sourceBox = box.copy();
        this.clickMode = clickMode;
        // MaLiLib returns independent stack copies and omits trailing empty slots.
        this.expected = stored;
    }

    void opened(int containerId, MenuType<?> type) {
        if (expected == null || ownedId >= 0) return;
        // Vanilla is replacing the menu. Its old screen can never be shown again.
        deferred = null;
        candidateType = type;
        candidateId = QuickShulkerSupport.acceptsMenu(type, clickMode) ? containerId : -1;
    }

    void screenChanging(Screen next) {
        if (deferred != null && deferred.screen() != next && (ownedId < 0 || next != null)) {
            deferred = null;
            candidateId = -1;
        }
    }

    boolean defer(Minecraft client, AbstractContainerScreen<?> screen) {
        var menu = screen.getMenu();
        if (!isCandidate(menu.containerId) || ownedId >= 0 || client.getConnection() == null
                || client.player.containerMenu != menu || currentScreen(client) != null
                || menu.getType() != candidateType) return false;
        deferred = new DeferredScreen(new MenuScope(client), screen);
        return true;
    }

    boolean candidateStillCurrent() { return deferred == null || deferred.scope().current(); }
    void bindOwnedMenu(Minecraft client) {
        ownedMenu = new MenuScope(client);
        if (currentScreen(client) instanceof AbstractContainerScreen<?> visible && visible.getMenu() == ownedMenu.menu()) {
            deferred = new DeferredScreen(ownedMenu, visible);
        }
    }
    boolean ownsCurrentMenu() { return ownedMenu != null && ownedMenu.current(); }
    ItemStack sourceBox() { return sourceBox; }

    void recordConfirmedWrite(int slot) {
        if (!ownsCurrentMenu() || sourceBox.isEmpty()) return;
        var player = ownedMenu.player();
        var menu = ownedMenu.menu();
        if (slot < 0 || slot >= player.inventoryMenu.slots.size() || menu.slots.size() < 63) return;
        var actual = player.inventoryMenu.getSlot(slot).getItem();
        var contents = ItemContainerContents.fromItems(menu.slots.subList(0, 27).stream().map(s -> s.getItem()).toList());
        var updated = sourceBox.copy();
        updated.set(DataComponents.CONTAINER, contents);
        var earlier = writes.get(slot);
        if (ItemStack.matches(updated, actual)) writes.remove(slot);
        else if (ItemStack.matches(sourceBox, actual) || earlier != null && ItemStack.matches(earlier.previous, actual)) {
            writes.put(slot, new PendingWrite(actual, updated, player.tickCount));
        }
        sourceBox = updated;
    }

    PendingWrite pendingWrite(LocalPlayer player, int slot) {
        var write = writes.get(slot);
        if (write == null) return null;
        if (!ItemStack.matches(write.previous, player.inventoryMenu.getSlot(slot).getItem())) {
            writes.remove(slot);
            return null;
        }
        if (write.refreshStart == null && player.tickCount - write.tick >= 20
                && player.containerMenu == player.inventoryMenu && player.inventoryMenu.getCarried().isEmpty()) {
            write.refreshStart = InventorySyncPackets.prepareFence(player.connection.getConnection());
            if (write.refreshStart != null) {
                // Older snapshots already in flight precede this marker. Only a subsequent
                // full menu-0 reply can establish that the server kept the old box contents.
                player.connection.send(write.refreshStart.packet());
                QuickShulkerClicks.requestFullSync(player.inventoryMenu);
            }
        }
        return write;
    }

    void playerInventorySnapshot() {
        // A refresh after the close establishes a fresh server baseline even if the plugin rolled its write back.
        writes.values().removeIf(write -> write.refreshStart != null && write.refreshStart.complete());
    }

    List<OrderedStorageEntry> availableReturns(LocalPlayer player, List<OrderedStorageEntry> tracked) {
        if (writes.isEmpty()) return tracked;
        return tracked.stream().filter(entry -> pendingWrite(player, entry.originalBoxSlot) == null).toList();
    }

    boolean confirm(int containerId, List<ItemStack> items, ItemStack carried) {
        if (owns(containerId)) return true;
        if (expected == null || candidateId != containerId || items.size() < 63 || !carried.isEmpty()) return false;
        for (int slot = 0; slot < 27; slot++) {
            ItemStack stored = slot < expected.size() ? expected.get(slot) : ItemStack.EMPTY;
            if (!ItemStack.matches(stored, items.get(slot))) return false;
        }
        ownedId = containerId;
        return true;
    }

    boolean owns(int containerId) { return ownedId >= 0 && ownedId == containerId; }
    boolean isCandidate(int containerId) { return candidateId >= 0 && candidateId == containerId; }

    void reset() {
        DeferredScreen previous = ownedId < 0 || ownsCurrentMenu() && !ownedMenu.menu().getCarried().isEmpty()
                ? deferred : null;
        clearMenu();
        // Clear candidate ownership before re-entering the setScreen hook.
        if (previous != null) previous.restore();
    }

    void discard() {
        writes.clear();
        clearMenu();
    }

    private void clearMenu() {
        deferred = null;
        expected = null;
        sourceBox = ItemStack.EMPTY;
        candidateId = -1;
        candidateType = null;
        ownedId = -1;
        ownedMenu = null;
    }

    enum ReturnOpening { OPENED, NO_BOX, RETRY }

    ReturnOpening openForReturn(LocalPlayer player, OrderedStorageEntry entry, boolean afterStop) {
        int menuSlot = afterStop ? StoppedWorkReturns.originalBoxSlot(entry, player)
                : OrderedStorageStacks.findBestShulkerMenuSlot(player, entry, this);
        if (menuSlot < 0) {
            if (PrinterDebug.RETURN_FAILED.sample()) PrinterDebug.log("ordered return failed reason=box_missing originalSlot={}", entry.sourceContainerSlot);
            return ReturnOpening.NO_BOX;
        }
        entry.shulkerInventoryMenuSlot = menuSlot;
        ItemStack stack = player.inventoryMenu.slots.get(menuSlot).getItem();
        begin(stack, Configs.Placement.QUICK_SHULKER_MODE.getOptionListValue() == QuickShulkerModeType.CLICK_SLOT);
        if (ShulkerUtils.openShulker(stack, menuSlot)) {
            if (PrinterDebug.RETURN_OPEN.sample()) PrinterDebug.log("ordered return open boxSlot={} originalSlot={} item={} afterStop={}",
                    menuSlot, entry.sourceContainerSlot, entry.itemStack.getItem(), afterStop);
            ModLoadUtils.closeScreen++;
            return ReturnOpening.OPENED;
        }
        reset();
        return ReturnOpening.RETRY;
    }

    void recoverFailedReturn(LocalPlayer player) {
        ShulkerUtils.recoverFailedOpen();
        ModLoadUtils.closeScreen = 0;
        if (player != null && ownsCurrentMenu()) player.closeContainer();
    }

    boolean readyToOpenReturn(Minecraft client, RestoreSession<?> session) {
        var player = client.player;
        return player != null && client.gameMode != null && session.hasPending() && !session.isWaitingForContainer()
                && ModLoadUtils.closeScreen <= 0 && player.containerMenu.equals(player.inventoryMenu);
    }
}
