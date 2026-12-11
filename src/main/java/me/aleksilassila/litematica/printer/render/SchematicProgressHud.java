package me.aleksilassila.litematica.printer.render;

import me.aleksilassila.litematica.printer.config.ProgressHudConfig;
import me.aleksilassila.litematica.printer.handler.SchematicProgress;
import me.aleksilassila.litematica.printer.handler.SchematicProgressTracker;
import me.aleksilassila.litematica.printer.utils.render.Render2DUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

public final class SchematicProgressHud {
    public static final SchematicProgressHud INSTANCE = new SchematicProgressHud();
    private static final String PREFIX = "litematica-printer.hud.progress.";
    private static final int PADDING = 5;
    private static final int LINE_HEIGHT = 11;
    private static final int BAR_HEIGHT = 4;
    private static final Color BACKGROUND = new Color(0, 0, 0, 160);
    private static final Color BAR_TRACK = new Color(255, 255, 255, 55);
    private static final Color ACCENT = new Color(112, 220, 163);

    private Language language;
    private SchematicProgress lastProgress;
    private boolean lastHasPlacement;
    private List<String> lines = List.of();
    private int textWidth;

    private SchematicProgressHud() {
    }

    public void render(Minecraft client, int screenWidth, int screenHeight) {
        SchematicProgressTracker tracker = SchematicProgressTracker.INSTANCE;
        boolean hasPlacement = tracker.hasPlacement(client.level);
        if (!hasPlacement && ProgressHudConfig.HIDE_WHEN_EMPTY.getBooleanValue()) {
            return;
        }

        SchematicProgress progress = hasPlacement ? tracker.snapshot() : null;
        Language currentLanguage = Language.getInstance();
        if (language != currentLanguage || lastProgress != progress || lastHasPlacement != hasPlacement) {
            language = currentLanguage;
            lastProgress = progress;
            lastHasPlacement = hasPlacement;
            lines = buildLines(hasPlacement, progress);
            textWidth = lines.stream().mapToInt(client.font::width).max().orElse(0);
        }

        boolean bar = progress != null && ProgressHudConfig.SHOW_BAR.getBooleanValue();
        int width = Math.min(screenWidth, Math.max(108, textWidth + 2 * PADDING));
        int height = lines.size() * LINE_HEIGHT + 2 * PADDING + (bar ? BAR_HEIGHT + 2 : 0);
        int x = Math.max(0, screenWidth - width - ProgressHudConfig.OFFSET_RIGHT.getIntegerValue());
        int y = Math.clamp(ProgressHudConfig.OFFSET_TOP.getIntegerValue(), 0, Math.max(0, screenHeight - height));
        Render2DUtils.fill(x, y, x + width, y + height, BACKGROUND);
        int row = y + PADDING;
        for (int i = 0; i < lines.size(); i++) {
            String text = client.font.plainSubstrByWidth(lines.get(i), Math.max(0, width - 2 * PADDING));
            Render2DUtils.drawString(text, x + PADDING, row, i == 0 ? ACCENT : Color.WHITE, true);
            row += LINE_HEIGHT;
        }
        if (bar && width > 2 * PADDING) {
            int left = x + PADDING;
            int barWidth = width - 2 * PADDING;
            int filled = (int) Math.floor(barWidth * progress.fractionBuilt());
            Render2DUtils.fill(left, row + 2, left + barWidth, row + 2 + BAR_HEIGHT, BAR_TRACK);
            if (filled > 0) {
                Render2DUtils.fill(left, row + 2, left + filled, row + 2 + BAR_HEIGHT, ACCENT);
            }
        }
    }

    private static List<String> buildLines(boolean hasPlacement, SchematicProgress progress) {
        List<String> result = new ArrayList<>();
        result.add(text("title"));
        if (!hasPlacement) {
            result.add(text("no_placement"));
        } else if (progress == null) {
            result.add(text("scanning"));
        } else {
            boolean incomplete = progress.unknown() > 0;
            result.add(text(incomplete ? "built_min" : "built", percent(progress.builtTenths())));
            result.add(text(incomplete ? "remaining_max" : "remaining",
                    percent(progress.remainingTenths()), progress.remaining()));
            result.add(text("blocks", progress.correct(), progress.total()));
            if (incomplete) {
                result.add(text("unknown", progress.unknown()));
            }
            if (progress.cached() > 0) {
                result.add(text("cached", progress.cached()));
            }
        }
        return result;
    }

    private static String percent(int tenths) {
        return text("percent", tenths / 10, tenths % 10);
    }

    private static String text(String key, Object... args) {
        return Component.translatable(PREFIX + key, args).getString();
    }
}
