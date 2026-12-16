package me.aleksilassila.litematica.printer.handler;

import me.aleksilassila.litematica.printer.PrinterDebug;
import com.google.common.collect.ImmutableList;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.enums.FillBlockModeType;
import me.aleksilassila.litematica.printer.handler.handlers.FillHandler;
import me.aleksilassila.litematica.printer.handler.handlers.GuiHandler;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.Minecraft;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;


final class TickScheduler implements RuntimeComponent {
    private static final int MINE_FILL_BATCH_TICKS = 4;
    private final ImmutableList<FeatureModuleBase> modules;
    private final PrinterRuntime runtime;
    private int packetTick;
    private String lastPauseReason;
    private int roundRobinOffset;
    private boolean fillFirst;
    private int mineFillBatchTicks;

    TickScheduler(ImmutableList<FeatureModuleBase> modules, PrinterRuntime runtime) {
        this.modules = modules;
        this.runtime = runtime;
    }

    void tick() {
        Minecraft mc = this.runtime.client();
        var inventory = this.runtime.inventoryAvailability();
        inventory.tick(mc.player);
        this.runtime.hudStats().tick();
        this.runtime.missingMaterials().tick(
                mc.player,
                mc.level != null ? mc.level.getGameTime() : 0L,
                inventory::hasInventoryItem
        );
        if (!Configs.Core.WORK_SWITCH.getBooleanValue()) {
            this.runtime.hudStats().resetAll();
            this.lastPauseReason = null;
            return;
        }
        boolean lagPaused = this.pauseForLagCheck();
        boolean inventoryBusy = !lagPaused && this.pauseForInventoryState("shared_precheck");
        if (!lagPaused && !inventoryBusy) {
            this.advancePendingLookQueue(mc);
        }
        TickContext context = TickContext.capture();
        for (FeatureModuleBase handler : this.modules) {
            if (handler instanceof GuiHandler) {
                handler.tick(context);
            }
        }
        if (lagPaused || inventoryBusy) {
            return;
        }
        if (!this.tickActions(context)) return;
        if (this.runtime.actionBroker().isWaitingForLook()) this.pause("send_queue_wait_modify_look");
        else this.resume();
    }

    private boolean tickActions(TickContext context) {
        if (ConfigUtils.isMultiMode() && context.player != null && !context.player.getAbilities().instabuild
                && Configs.Core.MINE.getBooleanValue() && Configs.Core.FILL.getBooleanValue()
                && Configs.Fill.FILL_BLOCK_MODE.getOptionListValue() == FillBlockModeType.BLOCKLIST
                && !Configs.Core.PRINT.getBooleanValue() && !Configs.Core.FLUID.getBooleanValue()
                && !Configs.Core.COVER.getBooleanValue() && !Configs.Hotkeys.BEDROCK.getBooleanValue()
                && !Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()) {
            if (this.tickMineFillBatch(context)) return true;
            if (this.pauseForInventoryState("between_modules")) return false;
            this.changeMineFillTurn();
            this.tickMineFillBatch(context);
            return true;
        }
        this.fillFirst = false;
        this.mineFillBatchTicks = 0;
        int actionableCount = Math.max(0, this.modules.size() - 1);
        if (actionableCount > 0) {
            int startIndex = this.roundRobinOffset % actionableCount;
            this.roundRobinOffset = (this.roundRobinOffset + 1) % actionableCount;
            boolean multiMode = ConfigUtils.isMultiMode();
            boolean ranEnabledModule = false;
            for (int offset = 0; offset < actionableCount; offset++) {
                FeatureModuleBase module = this.modules.get(1 + (startIndex + offset) % actionableCount);
                if (multiMode && module.isConfigAllowExecute()) {
                    // A preceding feature may have started a hand switch or opened a container this tick.
                    if (ranEnabledModule && this.pauseForInventoryState("between_modules")) return false;
                    ranEnabledModule = true;
                }
                module.tick(context);
            }
        }
        return true;
    }

    private boolean tickMineFillBatch(TickContext context) {
        var features = this.runtime.modules();
        if (this.fillFirst) {
            features.fill().tick(context);
            if (!features.fill().sentPlacementThisTick()) return false;
        } else {
            features.mine().tick(context);
            if (!features.mine().madeMiningProgress()) {
                return this.runtime.actionBroker().isResourceHeldByOther(ResourceLease.MAIN_HAND, FillHandler.NAME);
            }
        }
        // Keep using the current hand while doing work. An idle turn yields immediately.
        if (++this.mineFillBatchTicks >= MINE_FILL_BATCH_TICKS) this.changeMineFillTurn();
        return true;
    }

    private void changeMineFillTurn() {
        this.fillFirst = !this.fillFirst;
        this.mineFillBatchTicks = 0;
    }

    int getPacketTick() {
        return this.packetTick;
    }

    void setPacketTick(int packetTick) {
        this.packetTick = packetTick;
    }

    void recordInboundPacket() {
        this.packetTick = 0;
    }

    void resetRuntime() {
        this.packetTick = 0;
        this.lastPauseReason = null;
        this.roundRobinOffset = 0;
        this.fillFirst = false;
        this.mineFillBatchTicks = 0;
    }

    @Override
    public void onEpochChanged(RuntimeEvent.EpochChanged event) {
        this.resetRuntime();
    }

    String getLastPauseReason() {
        return this.lastPauseReason;
    }

    private void pause(String reason) {
        if (!reason.equals(this.lastPauseReason)) {
            if (PrinterDebug.PAUSE.sample()) PrinterDebug.log("scheduler paused reason={} packetTick={}", reason, this.packetTick);
            this.lastPauseReason = reason;
        }
    }

    private void resume() {
        if (this.lastPauseReason != null) {
            if (PrinterDebug.RESUME.sample()) PrinterDebug.log("scheduler resumed after={} packetTick={}", this.lastPauseReason, this.packetTick);
            this.lastPauseReason = null;
        }
    }

    private boolean pauseForInventoryState(String reasonPrefix) {
        boolean inventoryLease = this.runtime.actionBroker().isResourceHeld(ResourceLease.INVENTORY);
        boolean containerLease = this.runtime.actionBroker().isResourceHeld(ResourceLease.CONTAINER);
        boolean inventorySwitchPending = this.runtime.inventorySwitchGuard().isWaiting();
        boolean carrying = Minecraft.getInstance().player != null
                && !Minecraft.getInstance().player.containerMenu.getCarried().isEmpty();
        if (shouldPauseActions(inventoryLease || inventorySwitchPending || carrying, containerLease)) {
            this.pause(reasonPrefix + " inventoryLease=" + inventoryLease
                    + " containerLease=" + containerLease
                    + " inventorySwitchPending=" + inventorySwitchPending
                    + " carrying=" + carrying
                    + " menu=" + (this.runtime.client().player == null ? -1 : this.runtime.client().player.containerMenu.containerId));
            return true;
        }
        return false;
    }

    static boolean shouldPauseActions(boolean inventoryBusy, boolean containerLease) {
        return inventoryBusy || containerLease;
    }

    private void advancePendingLookQueue(Minecraft mc) {
        if (this.runtime.actionBroker().isWaitingForLook()) {
            this.runtime.actionBroker().sendQueue(mc.player);
        }
    }

    private boolean pauseForLagCheck() {
        if (!Configs.Core.LAG_CHECK.getBooleanValue()) {
            return false;
        }
        if (this.packetTick > Configs.Core.LAG_CHECK_MAX.getIntegerValue()) {
            this.pause("lag_check packetTick=" + this.packetTick + " max=" + Configs.Core.LAG_CHECK_MAX.getIntegerValue());
            return true;
        }
        this.packetTick++;
        return false;
    }

}
