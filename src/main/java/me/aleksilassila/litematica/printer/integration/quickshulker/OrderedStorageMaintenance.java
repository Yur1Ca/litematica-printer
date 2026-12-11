package me.aleksilassila.litematica.printer.integration.quickshulker;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.player.LocalPlayer;

/** Admits ordinary, inventory-pressure and post-stop returns without starting a second restore. */
final class OrderedStorageMaintenance {
    private OrderedStorageMaintenance() {}

    static boolean maintainOrderlyStorage(OrderedStorageController storage) {
        if (storage.deferUnopenedRestoreForBedrock()) {
            return false;
        }
        LocalPlayer player = storage.client.player;
        if (player == null || storage.client.level == null || storage.client.gameMode == null
                || StoppedWorkReturns.hasScreen(storage.client)
                || !player.containerMenu.equals(player.inventoryMenu)) {
            return storage.restoreSession.hasPending();
        }
        boolean afterStop = storage.returnsAfterStop();
        if (afterStop && !storage.stopped.canOpen(storage.client)) return storage.restoreSession.hasPending();
        if (storage.resumePendingRestore(player)) return true;
        if (afterStop) {
            if (!storage.canContinueIdleReturn()) return false;
            return storage.scheduleRestore(player, storage.currentGameTick(), true, true, false);
        }
        if (!Configs.Core.WORK_SWITCH.getBooleanValue() || storage.restoreSession.shouldYieldNewRestore(storage.currentGameTick())) return false;

        return scheduleMaintenance(storage, player, false, false);
    }

    static boolean tryRestoreForInventoryPressure(OrderedStorageController storage, boolean blockedPrint) {
        if (!Configs.Core.WORK_SWITCH.getBooleanValue() || storage.deferUnopenedRestoreForBedrock()) {
            return false;
        }
        LocalPlayer player = storage.client.player;
        if (player == null || storage.client.level == null || storage.client.gameMode == null
                || !player.containerMenu.equals(player.inventoryMenu)) {
            return false;
        }
        if (!storage.restoreSession.hasPending() && storage.restoreSession.shouldYieldNewRestore(storage.currentGameTick())
                && (!blockedPrint || OrderedStoragePolicy.movingDemand(storage.policy.neededItems.get()) == null)) return false;
        return scheduleMaintenance(storage, player, true, blockedPrint);
    }

    private static boolean scheduleMaintenance(OrderedStorageController storage, LocalPlayer player, boolean pressureOnly, boolean blockedPrint) {
        OrderedStorageTracking.reconcile(storage.trackedItems, player, !storage.playerSlotsPredicted);
        long currentTick = storage.client.level.getGameTime();
        if (!storage.policy.prepareMaintenance(storage.trackedItems, currentTick, pressureOnly)) return false;
        if (blockedPrint) {
            // A real source was found and every permitted destination is occupied and protected.
            // Empty hotbar slots outside the player's pick list cannot receive that stack.
            return storage.scheduleRestore(player, currentTick, false, false, true);
        }
        boolean urgent = OrderedStoragePolicy.updatePressure(storage.restoreSession, player);
        if (storage.restoreSession.isPressureRecoveryActive() && OrderedStoragePolicy.shouldRelievePressure(pressureOnly)
                && storage.scheduleRestore(player, currentTick, urgent, false, false)) return true;
        // Pressure can outlast the job. Once idle, the last selected stack can also go home.
        return !pressureOnly && storage.canContinueIdleReturn() && !OrderedStoragePolicy.movingPrint(player)
                && storage.scheduleRestore(player, currentTick, false, true, false);
    }

    static boolean canContinueIdleReturn(OrderedStorageController storage) {
        var runtime = RuntimeAccess.currentOrNull();
        return !storage.trackedItems.isEmpty() && storage.returnsEnabled()
                && storage.policy.neededItems.get().isEmpty() && (runtime == null || !runtime.hasPendingMaterialRequest())
                && (storage.returnsAfterStop() ? storage.stopped.canOpen(storage.client)
                                      : storage.currentGameTick() - storage.restoreSession.lastActivityTick() >= OrderedStorageController.IDLE_RESTORE_DELAY_TICKS)
                && !storage.deferUnopenedRestoreForBedrock();
    }
}
