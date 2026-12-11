package me.aleksilassila.litematica.printer.render;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ScanState;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.minecraft.StringUtils;

import java.awt.*;

final class HudText {
    private HudText() {}

    static String getModeDisplayName(HudStatsManager.Mode mode) {
        return switch (mode) {
            case PRINT -> hud("mode.print");
            case MINE -> hud("mode.mine");
            case FILL -> hud("mode.fill");
            case FLUID -> hud("mode.fluid");
            case COVER -> hud("mode.cover");
            case BEDROCK -> hud("mode.bedrock");
            case TOTAL -> hud("mode.total");
        };
    }

    static String formatProgress(long finished, long total, double progress) {
        if (total <= 0) {
            return "--";
        }
        return formatPercent(progress) + " (" + finished + "/" + total + ")";
    }

    static String formatRate(double rate) {
        long tenths = Math.max(0L, Math.round(rate * 10.0D));
        return tenths / 10L + "." + tenths % 10L;
    }

    static String formatPercent(double value) {
        return (int) Math.round(clamp(value, 0.0D, 1.0D) * 100.0D) + "%";
    }

    static String humanizeSchedulerReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return hud("state.running");
        }
        if (reason.startsWith("shared_precheck")) {
            return hud("scheduler.shared_precheck");
        }
        if (reason.startsWith("handler_precheck")) {
            return hud("scheduler.handler_precheck");
        }
        if (reason.equals("send_queue_wait_modify_look")) {
            return hud("status.waiting_look");
        }
        if (reason.startsWith("lag_check")) {
            return hud("status.lag_too_high");
        }
        return hud("status.unknown", reason);
    }

    static boolean shouldDisplayModeRate(HudStatsManager.Mode mode) {
        return mode == HudStatsManager.Mode.PRINT
                || mode == HudStatsManager.Mode.MINE
                || mode == HudStatsManager.Mode.FILL
                || mode == HudStatsManager.Mode.FLUID
                || mode == HudStatsManager.Mode.COVER;
    }

    static double getDisplayedModeRate(HudStatsManager.Mode mode, HudStatsManager.Snapshot snapshot) {
        return switch (mode) {
            case PRINT -> snapshot.completedRatePerSecond();
            case MINE, FILL, FLUID, COVER -> snapshot.completedRatePerSecond();
            default -> 0.0D;
        };
    }

    static String getModeRateLabel(HudStatsManager.Mode mode) {
        return switch (mode) {
            case PRINT, FILL, FLUID, COVER -> hud("metric.place");
            case MINE -> hud("metric.break");
            case BEDROCK -> hud("metric.success");
            case TOTAL -> hud("metric.rate_short");
        };
    }

    static FeatureModuleBase getModule(HudStatsManager.Mode mode) {
        return switch (mode) {
            case PRINT -> RuntimeAccess.get().modules().print();
            case MINE -> RuntimeAccess.get().modules().mine();
            case FILL -> RuntimeAccess.get().modules().fill();
            case FLUID -> RuntimeAccess.get().modules().fluid();
            case COVER -> RuntimeAccess.get().modules().cover();
            case BEDROCK -> RuntimeAccess.get().modules().bedrock();
            case TOTAL -> null;
        };
    }

    static String formatScanState(FeatureModuleBase module) {
        ScanState state = module.getScanState();
        String text = switch (state) {
            case FULL -> hud("scan.full");
            case LAZY -> module.getPendingIterationWorkCount() > 0 ? hud("scan.frontier") : hud("scan.lazy");
        };
        var metrics = RuntimeAccess.get().scanEngine().metricsFor(module.getId());
        if (metrics.hasActivity()) {
            text += " " + hud("scan.activity", formatScanMillis(metrics.scanNanos()), metrics.scannedBlocks(),
                    metrics.scannedSections(), metrics.acceptedTargets());
            if (metrics.budgetPauses() > 0) {
                text += " " + hud("scan.slices", metrics.budgetPauses());
            }
        }
        return text;
    }

    static String formatScanMillis(long scanNanos) {
        long hundredths = Math.max(0L, (scanNanos + 5_000L) / 10_000L);
        long whole = hundredths / 100L;
        long fraction = hundredths % 100L;
        return whole + "." + (fraction < 10L ? "0" : "") + fraction;
    }

    static String humanizeCommonModeReason(HudStatsManager.Mode mode, HudStatsManager.Snapshot snapshot, double actualRate) {
        String reason = snapshot.lastReason();
        if (reason == null || reason.isBlank() || HudStatus.IDLE.equals(reason)) {
            return actualRate > 0.0D ? hud("state.working") : hud("state.no_target");
        }
        if (snapshot.total() <= 0
                && actualRate <= 0.0D
                && !isMissingStatus(reason)
                && !isUnconfiguredStatus(reason)
                && !HudStatus.BREAKING_FAILED.equals(reason)) {
            return hud("state.no_target");
        }
        if (HudStatus.BREAKING_FAILED.equals(reason)) {
            return hud("state.failed");
        }
        if (isUnconfiguredStatus(reason)) {
            return hud("state.unconfigured");
        }
        if (isMissingStatus(reason)) {
            return hud("state.missing_block");
        }
        if (HudStatus.RUNNING.equals(reason) && snapshot.total() <= 0 && actualRate <= 0.0D) {
            return hud("state.no_target");
        }
        return hud("state.working");
    }

    static boolean isMissingStatus(String reason) {
        return HudStatus.MISSING_MATERIAL.equals(reason)
                || HudStatus.MISSING_FILL_MATERIAL.equals(reason)
                || HudStatus.MISSING_FLUID_FILL_BLOCK.equals(reason)
                || HudStatus.MAIN_HAND_NO_BLOCK.equals(reason);
    }

    static boolean isUnconfiguredStatus(String reason) {
        return HudStatus.FILL_LIST_EMPTY.equals(reason)
                || HudStatus.LIST_NO_MATCH.equals(reason)
                || HudStatus.NO_FLUID_CONFIG.equals(reason);
    }

    static String formatModeSettings(HudStatsManager.Mode mode) {
        return switch (mode) {
            case PRINT, FILL, FLUID, COVER -> hud("settings.place",
                    Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue(),
                    hud("settings.interval", Configs.Placement.PLACE_INTERVAL.getIntegerValue()));
            case MINE -> hud("settings.mine",
                    Configs.Break.BREAK_BLOCKS_PER_TICK.getIntegerValue() == 0
                            ? hud("settings.unlimited")
                            : Configs.Break.BREAK_BLOCKS_PER_TICK.getIntegerValue() + "/t",
                    Configs.Break.BREAK_INTERVAL.getIntegerValue());
            case BEDROCK -> hud("settings.bedrock",
                    Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK.getIntegerValue(),
                    formatBedrockInterval());
            case TOTAL -> hud("state.unknown_value");
        };
    }

    static String formatBedrockInterval() {
        int interval = Configs.Bedrock.BEDROCK_INTERVAL.getIntegerValue();
        return interval == 0 ? hud("bedrock.interval.auto") : hud("bedrock.interval.ticks", interval);
    }

    static String humanizeBedrockReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return hud("status.running");
        }
        return switch (reason) {
            case "idle" -> hud("status.idle");
            case "running", "accepted" -> hud("status.running");
            case "startup_serial" -> hud("status.bedrock.startup_serial");
            case "accept_backpressure" -> hud("status.bedrock.accept_backpressure");
            case "submit_cap" -> hud("status.bedrock.submit_cap");
            case "active_cap" -> hud("status.bedrock.active_cap");
            case "side_disabled" -> hud("status.bedrock.side_disabled");
            case "side_lane_busy" -> hud("status.bedrock.side_lane_busy");
            case "retry_cooldown" -> hud("status.bedrock.retry_cooldown");
            case "reserved_by_active_target" -> hud("status.bedrock.reserved_by_active_target");
            case "out_of_range_bedrock", "out_of_range_machine", "out_of_range" -> hud("status.out_of_range");
            case "await_target_exposure" -> hud("status.bedrock.await_target_exposure");
            case "duplicate_active_target" -> hud("status.bedrock.duplicate_active_target");
            case "occupied_by_active_piston" -> hud("status.bedrock.occupied_by_active_piston");
            case "pending_cleanup" -> hud("status.bedrock.pending_cleanup");
            case "machine_overlap" -> hud("status.bedrock.machine_overlap");
            case "target_failed_on_create", "failed" -> hud("status.failed");
            case "stuck" -> hud("status.bedrock.stuck");
            default -> hud("status.unknown", reason);
        };
    }

    static String humanizeBedrockNetworkResult(String result) {
        if (result == null || result.isBlank()) {
            return hud("status.idle");
        }
        return switch (result) {
            case "dispatched" -> hud("network.dispatched");
            case "confirmed" -> hud("network.confirmed");
            case "late_update" -> hud("network.late_update");
            case "retry" -> hud("network.retry");
            case "stuck" -> hud("network.stuck");
            default -> hud("status.unknown", result);
        };
    }

    static String hud(String key, Object... args) {
        return StringUtils.translatable("litematica-printer.hud." + key, args).getString();
    }

    static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
