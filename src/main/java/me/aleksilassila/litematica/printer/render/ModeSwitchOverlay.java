package me.aleksilassila.litematica.printer.render;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.concurrent.TimeUnit;

/** Transient feedback for the single-mode cycling hotkey. */
public final class ModeSwitchOverlay {
    private static final PrintModeType[] MODES = PrintModeType.values();
    private static final int ROWS = 5;
    private static final long SLIDE = TimeUnit.MILLISECONDS.toNanos(150);
    private static final long LIFETIME = TimeUnit.MILLISECONDS.toNanos(1600);
    private static final long FADE = TimeUnit.MILLISECONDS.toNanos(300);
    public static final ModeSwitchOverlay INSTANCE = new ModeSwitchOverlay();

    private final String[] labels = new String[MODES.length];
    private PrintModeType selected;
    private long switchedAt;
    private float initialOffset;

    public void show(PrintModeType mode) {
        select(mode, System.nanoTime());
        for (int i = 0; i < MODES.length; i++) labels[i] = MODES[i].getDisplayName();
    }

    void select(PrintModeType mode, long now) {
        // A second tap retargets the moving list from its current on-screen position.
        float remaining = selected != null && modeAt(selected.ordinal() + 1) == mode ? offsetAt(now) : 0;
        initialOffset = 1 + remaining;
        selected = mode;
        switchedAt = now;
    }

    private float offsetAt(long now) {
        float remaining = Math.clamp(1 - (now - switchedAt) / (float) SLIDE, 0F, 1F);
        return initialOffset * remaining * remaining;
    }

    float bottomIndex(long now) {
        return selected.ordinal() - offsetAt(now);
    }

    static PrintModeType modeAt(int index) {
        return MODES[Math.floorMod(index, MODES.length)];
    }

    float opacity(long now) {
        return Math.clamp((LIFETIME - (now - switchedAt)) / (float) FADE, 0F, 1F);
    }

    public void render(GuiGraphicsExtractor graphics, Minecraft client) {
        if (selected == null) return;
        long now = System.nanoTime();
        float opacity = opacity(now);
        if (opacity == 0 || Configs.Core.WORK_MODE_TYPE.getOptionListValue() != selected) {
            selected = null;
            return;
        }
        //#if MC >= 260200
        //$$ if (client.gui.hud.isHidden()) return;
        //#else
        if (client.options.hideGui) return;
        //#endif

        int rowHeight = client.font.lineHeight + 2;
        int centerX = graphics.guiWidth() / 2;
        int bottomY = graphics.guiHeight() - 68;
        float bottom = bottomIndex(now);
        int first = (int) Math.floor(bottom);
        for (int i = first; i <= first + ROWS; i++) {
            float row = i - bottom;
            float edge = Math.min(1 + row, ROWS - row);
            float strength = (1 - 0.17F * Math.max(0, row)) * Math.min(1, edge);
            int alpha = Math.round(255 * opacity * strength);
            if (alpha < 4) continue;
            PrintModeType mode = modeAt(i);
            String label = labels[mode.ordinal()];
            int color = (alpha << 24) | (mode == selected ? 0xFFFF55 : 0xFFFFFF);
            graphics.text(client.font, label, centerX - client.font.width(label) / 2,
                    bottomY - Math.round(row * rowHeight), color, true);
        }
    }
}
