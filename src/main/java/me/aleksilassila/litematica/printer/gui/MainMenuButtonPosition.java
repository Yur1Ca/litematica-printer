package me.aleksilassila.litematica.printer.gui;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

public record MainMenuButtonPosition(int x, int y) {
    public static final int HEIGHT = 20;
    private static final int GAP = 2;

    public static MainMenuButtonPosition find(int width, int screenWidth, int screenHeight, List<Rectangle> occupied) {
        int maxX = Math.max(0, screenWidth - width);
        int maxY = Math.max(0, screenHeight - HEIGHT);
        int firstX = Math.min(width + 32, maxX);
        int firstY = Math.min(52, maxY);
        List<Integer> columns = new ArrayList<>();
        for (int x = firstX; x <= maxX; x += width + 20) columns.add(x);
        columns.add(Math.min(12, maxX)); // Try gaps in the left column last on narrow screens.

        for (int x : columns) {
            for (int y = firstY; y <= maxY; y += HEIGHT + GAP) {
                Rectangle area = new Rectangle(x - GAP, y - GAP, width + 2 * GAP, HEIGHT + 2 * GAP);
                if (occupied.stream().noneMatch(area::intersects)) return new MainMenuButtonPosition(x, y);
            }
        }
        return new MainMenuButtonPosition(firstX, firstY);
    }
}
