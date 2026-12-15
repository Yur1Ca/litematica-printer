package me.aleksilassila.litematica.printer.config;

import fi.dy.masa.malilib.config.options.*;
import me.aleksilassila.litematica.printer.enums.HighlightStyleType;

/** Keeps highlight settings together without changing keys or defaults. */
public class HighlightOptions extends ConfigBuilders {
    public static final ConfigBoolean ENABLED = toggle("highlightEnabled", false);
    public static final ConfigBoolean NEXT_ENABLED = toggle("highlightNextEnabled", false);
    public static final ConfigColor PLACE = color("highlightColorPlace").defaultValue("#80FFFFFF").build();
    public static final ConfigColor ADJUST = color("highlightColorAdjust").defaultValue("#8000FF00").build();
    public static final ConfigColor BREAK = color("highlightColorBreak").defaultValue("#80FF0000").build();
    public static final ConfigColor FAILED = color("highlightColorFailed").defaultValue("#80808080").build();
    public static final ConfigColor NEXT = color("highlightColorNext").defaultValue("#FF00FFFF").build();
    public static final ConfigOptionList STYLE =
            optionList("highlightStyle").defaultValue(HighlightStyleType.BOTH).build();
    public static final ConfigInteger FADE_DURATION =
            integer("highlightFadeDuration").defaultValue(5).range(1, 100).useSlider(true).build();
    public static final ConfigBoolean THROUGH_WALLS = toggle("highlightThroughWalls", false);
}
