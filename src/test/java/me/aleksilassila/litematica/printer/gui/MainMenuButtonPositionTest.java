package me.aleksilassila.litematica.printer.gui;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MainMenuButtonPositionTest {
    @Test
    void fillsTheSecondColumnAroundExistingAndLateButtons() {
        List<Rectangle> occupied = new ArrayList<>(List.of(
                new Rectangle(132, 30, 100, 20),
                new Rectangle(132, 118, 100, 20),
                new Rectangle(132, 140, 100, 20)));
        for (int y : new int[]{52, 74, 96, 162}) {
            assertEquals(new MainMenuButtonPosition(132, y), MainMenuButtonPosition.find(100, 400, 240, occupied));
            occupied.add(new Rectangle(132, y, 100, 20));
        }
    }

    @Test
    void requiresTwoPixelsOfClearanceEvenForOffsetWidgets() {
        assertEquals(new MainMenuButtonPosition(132, 52), MainMenuButtonPosition.find(100, 400, 240,
                List.of(new Rectangle(234, 52, 40, 20))));
        assertEquals(new MainMenuButtonPosition(132, 74), MainMenuButtonPosition.find(100, 400, 240,
                List.of(new Rectangle(233, 52, 40, 20))));
    }

    @Test
    void movesToTheNextColumnWhenTheNextRowWouldBeOffScreen() {
        assertEquals(new MainMenuButtonPosition(252, 52), MainMenuButtonPosition.find(100, 352, 115,
                List.of(new Rectangle(132, 52, 100, 42))));
    }

    @Test
    void usesAnOpenRowOnTheLeftWhenNoFurtherColumnFits() {
        assertEquals(new MainMenuButtonPosition(12, 96), MainMenuButtonPosition.find(100, 320, 160,
                List.of(new Rectangle(132, 30, 100, 130), new Rectangle(12, 30, 100, 64))));
    }
}
