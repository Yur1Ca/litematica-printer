package me.aleksilassila.litematica.printer.render;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.handler.FeatureModuleBase;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockController;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockEngine;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.render.Render2DUtils;
import net.minecraft.client.Minecraft;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

import static me.aleksilassila.litematica.printer.render.HudText.*;

/**
 * 统一的 2D 渲染管理器，负责 HUD 的绘制。
 * 由 MixinGui 在每帧调用 render() 方法触发。
 */
public class Render2D {
    public static final Render2D INSTANCE = new Render2D();

    private static final int HUD_PADDING = 6;
    private static final int HUD_LINE_HEIGHT = 12;

    private long cachedHudTick = Long.MIN_VALUE;
    private float cachedHudWidth = Float.NaN;
    private float cachedHudHeight = Float.NaN;
    private int cachedHudX = Integer.MIN_VALUE;
    private int cachedHudY = Integer.MIN_VALUE;
    private int cachedHudScale = Integer.MIN_VALUE;
    private HudLayouts cachedHudLayouts;

    private Render2D() {
    }

    /**
     * 主渲染入口，由 Mixin 每帧调用。
     * 注意：调用前必须已通过 Render2DUtils.initGuiGraphics 设置好渲染上下文。
     */
    public void render(float scaledWidth, float scaledHeight) {
        // 确保底层渲染工具已初始化
        Render2DUtils.ensureInitialized();

        if (Configs.Core.RENDER_HUD.getBooleanValue()) {
            drawHudInfo(scaledWidth, scaledHeight);
        }
        if (Configs.Core.MISSING_MATERIAL_HUD.getBooleanValue()) {
            int materialHudX = Configs.Core.RENDER_HUD_X.getIntegerValue();
            int materialHudY = Configs.Core.RENDER_HUD_Y.getIntegerValue();
            if (Configs.Core.RENDER_HUD.getBooleanValue()) {
                HudBounds bounds = this.getHudBounds(scaledWidth, scaledHeight);
                materialHudX = bounds.x();
                materialHudY = bounds.y() + bounds.height();
                MissingMaterialHudRenderer.INSTANCE.render(
                        scaledWidth,
                        scaledHeight,
                        materialHudX,
                        materialHudY,
                        getHudScale(),
                        bounds.width()
                );
            } else {
                MissingMaterialHudRenderer.INSTANCE.render(
                        scaledWidth,
                        scaledHeight,
                        materialHudX,
                        materialHudY,
                        getHudScale(),
                        0
                );
            }
        }
    }

    // ==================== HUD 信息绘制 ====================

    private void drawHudInfo(float scaledWidth, float scaledHeight) {
        int centerX = (int) (scaledWidth / 2);
        int centerY = (int) (scaledHeight / 2);

        // 延迟过大警告
        if (Configs.Core.LAG_CHECK.getBooleanValue() &&
                RuntimeAccess.get().modules().packetTick() > Configs.Core.LAG_CHECK_MAX.getIntegerValue()) {
            Render2DUtils.drawString(hud("warning.lag_paused"), centerX, centerY - 22, Color.ORANGE, true, true);
        }

        HudLayouts layouts = this.getHudLayouts(scaledWidth, scaledHeight);
        drawHudPanel(layouts.summary());
        drawHudPanel(layouts.modes());
    }

    private void drawHudPanel(PanelLayout layout) {
        if (layout.lines().isEmpty()) {
            return;
        }

        int padding = Math.max(1, Math.round(HUD_PADDING * layout.scale()));
        int lineStep = Math.max(1, Math.round(HUD_LINE_HEIGHT * layout.scale()));
        Render2DUtils.fill(
                layout.drawX(),
                layout.drawY(),
                layout.drawX() + layout.scaledWidth(),
                layout.bottom(),
                new Color(0, 0, 0, 110)
        );

        int textX = layout.drawX() + padding;
        int lineY = layout.drawY() + padding;
        for (HudLine line : layout.lines()) {
            Render2DUtils.drawStringScaled(line.text(), textX, lineY, line.color(), true, layout.scale());
            lineY += lineStep;
        }
    }

    private static int panelHeight(int lineCount, float scale) {
        return lineCount == 0 ? 0 : Math.round((lineCount * HUD_LINE_HEIGHT + HUD_PADDING * 2) * scale);
    }

    private PanelLayout computeHudPanelLayout(int x, int y, List<HudLine> lines, float scaledWidth, int panelHeight, float scale) {
        if (lines.isEmpty()) {
            return new PanelLayout(lines, x, y, 0, 0, scale);
        }

        Minecraft mc = Minecraft.getInstance();
        int maxWidth = 0;
        for (HudLine line : lines) {
            maxWidth = Math.max(maxWidth, mc.font.width(line.text()));
        }

        int baseWidth = maxWidth + HUD_PADDING * 2;
        int scaledWidthPixels = Math.max(1, Math.round(baseWidth * scale));
        int drawX = Math.max(0, Math.min(x, (int) scaledWidth - scaledWidthPixels));
        return new PanelLayout(lines, drawX, y, scaledWidthPixels, panelHeight, scale);
    }

    public HudBounds getHudBounds(float scaledWidth, float scaledHeight) {
        HudLayouts layouts = this.getHudLayouts(scaledWidth, scaledHeight);
        PanelLayout summaryLayout = layouts.summary();
        PanelLayout modeLayout = layouts.modes();

        if (summaryLayout.lines().isEmpty()) {
            return new HudBounds(modeLayout.drawX(), modeLayout.drawY(), modeLayout.scaledWidth(), modeLayout.scaledHeight());
        }
        if (modeLayout.lines().isEmpty()) {
            return new HudBounds(summaryLayout.drawX(), summaryLayout.drawY(), summaryLayout.scaledWidth(), summaryLayout.scaledHeight());
        }

        int minX = Math.min(summaryLayout.drawX(), modeLayout.drawX());
        int minY = Math.min(summaryLayout.drawY(), modeLayout.drawY());
        int maxX = Math.max(summaryLayout.right(), modeLayout.right());
        int maxY = Math.max(summaryLayout.bottom(), modeLayout.bottom());
        return new HudBounds(minX, minY, Math.max(0, maxX - minX), Math.max(0, maxY - minY));
    }

    private HudLayouts getHudLayouts(float scaledWidth, float scaledHeight) {
        int baseX = Configs.Core.RENDER_HUD_X.getIntegerValue();
        int baseY = Configs.Core.RENDER_HUD_Y.getIntegerValue();
        int scaleConfig = Configs.Core.RENDER_HUD_SCALE.getIntegerValue();
        long tick = RuntimeAccess.get().currentTick();
        if (this.cachedHudLayouts != null
                && this.cachedHudTick == tick
                && Float.compare(this.cachedHudWidth, scaledWidth) == 0
                && Float.compare(this.cachedHudHeight, scaledHeight) == 0
                && this.cachedHudX == baseX
                && this.cachedHudY == baseY
                && this.cachedHudScale == scaleConfig) {
            return this.cachedHudLayouts;
        }

        float hudScale = getHudScale();
        List<HudLine> summaryLines = buildHudSummaryLines();
        List<HudLine> modeLines = buildHudModeLines();
        int summaryHeight = panelHeight(summaryLines.size(), hudScale);
        int modeHeight = panelHeight(modeLines.size(), hudScale);
        int gap = summaryLines.isEmpty() || modeLines.isEmpty() ? 0 : Math.max(4, Math.round(6 * hudScale));
        int stackHeight = summaryHeight + gap + modeHeight;
        int drawY = Math.max(0, Math.min(baseY, (int) scaledHeight - stackHeight));
        PanelLayout summary = computeHudPanelLayout(baseX, drawY, summaryLines, scaledWidth, summaryHeight, hudScale);
        PanelLayout modes = computeHudPanelLayout(baseX, summary.bottom() + gap, modeLines, scaledWidth, modeHeight, hudScale);
        this.cachedHudTick = tick;
        this.cachedHudWidth = scaledWidth;
        this.cachedHudHeight = scaledHeight;
        this.cachedHudX = baseX;
        this.cachedHudY = baseY;
        this.cachedHudScale = scaleConfig;
        this.cachedHudLayouts = new HudLayouts(summary, modes);
        return this.cachedHudLayouts;
    }

    private List<HudLine> buildHudSummaryLines() {
        List<HudLine> lines = new ArrayList<>();
        boolean enabled = ConfigUtils.isEnable();
        String workMode = ((WorkingModeType) Configs.Core.WORK_MODE.getOptionListValue()).equals(WorkingModeType.SINGLE)
                ? hud("mode.single") : hud("mode.multi");
        lines.add(new HudLine(hud("summary.work", enabled ? hud("state.running") : hud("state.closed"), workMode, getActiveModeSummary()), new Color(255, 255, 255, 255)));

        String pauseReason = RuntimeAccess.get().modules().lastPauseReason();
        if (!enabled) {
            lines.add(new HudLine(hud("scheduler.closed"), new Color(255, 204, 102, 255)));
        } else if (pauseReason != null) {
            lines.add(new HudLine(hud("scheduler.paused", humanizeSchedulerReason(pauseReason)), new Color(255, 180, 90, 255)));
        } else {
            lines.add(new HudLine(hud("scheduler.running", RuntimeAccess.get().currentTick()), new Color(180, 255, 180, 255)));
        }
        return lines;
    }

    private List<HudLine> buildHudModeLines() {
        List<HudLine> lines = new ArrayList<>();
        appendCommonModeLines(lines, HudStatsManager.Mode.PRINT, getModeDisplayName(HudStatsManager.Mode.PRINT), ConfigUtils.isPrintMode());
        appendCommonModeLines(lines, HudStatsManager.Mode.MINE, getModeDisplayName(HudStatsManager.Mode.MINE), ConfigUtils.isMineMode());
        appendCommonModeLines(lines, HudStatsManager.Mode.FILL, getModeDisplayName(HudStatsManager.Mode.FILL), ConfigUtils.isFillMode());
        appendCommonModeLines(lines, HudStatsManager.Mode.FLUID, getModeDisplayName(HudStatsManager.Mode.FLUID), ConfigUtils.isFluidMode());
        appendCommonModeLines(lines, HudStatsManager.Mode.COVER, getModeDisplayName(HudStatsManager.Mode.COVER), ConfigUtils.isCoverMode());
        appendBedrockLines(lines, ConfigUtils.isBedrockMode());
        return lines;
    }

    private void appendCommonModeLines(List<HudLine> lines, HudStatsManager.Mode mode, String label, boolean active) {
        if (!active) {
            return;
        }
        HudStatsManager.Snapshot snapshot = HudStatsManager.getRuntime().snapshot(mode);
        double actualRate = getDisplayedModeRate(mode, snapshot);
        String status = humanizeCommonModeReason(mode, snapshot, actualRate);
        StringBuilder text = new StringBuilder(hud("mode.prefix", label)).append(' ');
        if (shouldDisplayModeRate(mode)) {
            text.append(hud("metric.rate", getModeRateLabel(mode), formatRate(actualRate))).append(" | ");
        }
        FeatureModuleBase module = getModule(mode);
        text.append(hud("metric.settings", formatModeSettings(mode)));
        if (module != null) {
            text.append(" | ").append(hud("metric.scan", formatScanState(module)));
        }
        text.append(" | ").append(hud("metric.status", status));
        lines.add(new HudLine(text.toString(), new Color(120, 220, 255, 255)));
    }

    private void appendBedrockLines(List<HudLine> lines, boolean active) {
        if (!active) {
            return;
        }
        HudStatsManager.Snapshot snapshot = HudStatsManager.getRuntime().snapshot(HudStatsManager.Mode.BEDROCK);
        BedrockEngine.HudSnapshot bedrock = BedrockController.getHudSnapshot();
        String progressText = formatProgress(
                bedrock.confirmedSuccesses(),
                bedrock.submittedTargets(),
                bedrock.submittedTargets() > 0
                        ? (double) bedrock.confirmedSuccesses() / (double) bedrock.submittedTargets()
                        : 0.0D
        );
        int totalFailures = bedrock.failedTargets() + bedrock.stuckTargets();
        String status = humanizeBedrockReason(bedrock.lastReason());
        if (bedrock.totalTargets() <= 0 && bedrock.submittedTargets() <= 0 && HudStatus.RUNNING.equals(bedrock.lastReason())) {
            status = hud("state.no_target");
        }

        lines.add(new HudLine(hud("bedrock.progress", progressText, formatPercent(bedrock.successRate()), formatRate(snapshot.ratePerSecond())), new Color(120, 255, 170, 255)));
        lines.add(new HudLine(hud("bedrock.counts", bedrock.confirmedSuccesses(), totalFailures,
                bedrock.verticalActiveTargets(), bedrock.verticalActiveCap(), bedrock.sideTargets(), bedrock.sideCap(),
                bedrock.cleanupQueueSize(), bedrock.cleanupPressure()), new Color(255, 255, 255, 255)));
        lines.add(new HudLine(hud("bedrock.throughput", bedrock.configuredThroughput(), formatBedrockInterval(),
                bedrock.acceptedThisTick(), bedrock.submitCap(), bedrock.rejectedThisTick(),
                formatScanState(RuntimeAccess.get().modules().bedrock()), status), new Color(255, 255, 255, 255)));
        lines.add(new HudLine(hud("bedrock.network", bedrock.pendingServerUpdates(),
                bedrock.serverUpdateTimeouts(), humanizeBedrockNetworkResult(bedrock.lastNetworkResult())),
                new Color(255, 230, 150, 255)));
    }

    private String getActiveModeSummary() {
        if (!ConfigUtils.isEnable()) {
            return hud("state.none");
        }
        List<String> names = new ArrayList<>();
        if (ConfigUtils.isPrintMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.PRINT));
        }
        if (ConfigUtils.isMineMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.MINE));
        }
        if (ConfigUtils.isFillMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.FILL));
        }
        if (ConfigUtils.isFluidMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.FLUID));
        }
        if (ConfigUtils.isCoverMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.COVER));
        }
        if (ConfigUtils.isBedrockMode()) {
            names.add(getModeDisplayName(HudStatsManager.Mode.BEDROCK));
        }
        return names.isEmpty() ? hud("state.none") : String.join(", ", names);
    }

    private float getHudScale() {
        return (float) clamp(Configs.Core.RENDER_HUD_SCALE.getIntegerValue() / 100.0D, 0.5D, 2.0D);
    }

    private record HudLine(String text, Color color) {
    }

    private record PanelLayout(
            List<HudLine> lines,
            int drawX,
            int drawY,
            int scaledWidth,
            int scaledHeight,
            float scale
    ) {
        private int right() {
            return this.drawX + this.scaledWidth;
        }

        private int bottom() {
            return this.drawY + this.scaledHeight;
        }
    }

    private record HudLayouts(PanelLayout summary, PanelLayout modes) {
    }

    public record HudBounds(int x, int y, int width, int height) {
    }
}
