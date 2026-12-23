package me.aleksilassila.litematica.printer.gui;

import fi.dy.masa.malilib.config.IConfigBase;
import me.aleksilassila.litematica.printer.config.BucketPrintOptions;
import me.aleksilassila.litematica.printer.config.ConfigMetadata;
import me.aleksilassila.litematica.printer.config.Configs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Presentation only: every entry is the original, live configuration object. */
public final class WorkspaceConfigModel {
    // The legacy Break tab also contains filters used only by print auto-breaking.
    private static final List<IConfigBase> PRINT_BREAK_RULES = List.of(
            Configs.Break.BREAK_LIMITER, Configs.Break.BREAK_LIMIT,
            Configs.Break.BREAK_WHITELIST, Configs.Break.BREAK_BLACKLIST);
    private static final List<IConfigBase> SHARED_BREAK_OPTIONS = Configs.Break.OPTIONS.stream()
            .filter(config -> !PRINT_BREAK_RULES.contains(config)).toList();

    private WorkspaceConfigModel() {
    }

    public record Section(String key, List<IConfigBase> configs) {
    }

    public static List<Section> sections(WorkspacePage page) {
        return sections(page, false);
    }

    public static List<Section> sections(WorkspacePage page, boolean printingDetails) {
        Sections groups = new Sections();
        switch (page) {
            case WORKBENCH -> workbench(groups, printingDetails);
            case PRINT -> {
                groups.add("print_range", Configs.Print.PRINT_SELECTION_TYPE, Configs.Print.EASY_PLACE_PROTOCOL,
                        Configs.Print.PLACE_IN_AIR, Configs.Print.SAFELY_OBSERVER, Configs.Placement.FALLING_CHECK);
                groups.add("printing", Configs.Print.PRINT_ICE_FOR_WATER, BucketPrintOptions.WATER,
                        BucketPrintOptions.LAVA, Configs.Print.SKIP_WATERLOGGED_BLOCK);
                printingOptions(groups, true);
            }
            case MINE, FILL, COVER, FLUID, BEDROCK -> function(groups, page);
            case COMMON -> {
                groups.add("core", Configs.Core.OPTIONS);
                groups.add("placement", Configs.Placement.OPTIONS);
                groups.add("breaking", SHARED_BREAK_OPTIONS);
            }
            case MATERIALS -> groups.add("materials", Configs.Special.OPTIONS);
            case HIGHLIGHT -> groups.add("highlight", Configs.Highlight.OPTIONS);
            case HOTKEYS -> groups.add("hotkeys", Configs.Hotkeys.OPTIONS);
        }
        return List.copyOf(groups.sections);
    }

    public static List<IConfigBase> allVisibleConfigs() {
        return Configs.OPTIONS.stream().filter(ConfigMetadata::isVisible).distinct().toList();
    }

    private static void workbench(Sections groups, boolean printingDetails) {
        groups.add("state", Configs.Core.WORK_MODE, Configs.Core.WORK_MODE_TYPE,
                Configs.Core.PRINT, Configs.Core.MINE, Configs.Core.FILL, Configs.Core.COVER,
                Configs.Core.FLUID, Configs.Hotkeys.BEDROCK);
        // Put the selected function's everyday controls first. Sections.add keeps the rest accessible once.
        for (WorkspaceMode mode : WorkspaceMode.values()) {
            if (!mode.active()) continue;
            switch (mode) {
                case PRINT -> groups.add("printing", Configs.Print.PRINT_SELECTION_TYPE, Configs.Print.SAFELY_OBSERVER,
                        Configs.Print.PRINT_ICE_FOR_WATER, BucketPrintOptions.WATER, BucketPrintOptions.LAVA);
                case MINE -> groups.add("mine_common", Configs.Mine.MINE_SELECTION_TYPE, Configs.Mine.MINE_TRENCH_MODE,
                        Configs.Mine.MINE_TRENCH_FILL_BLOCK_LIST);
                case FILL -> groups.add("filling", Configs.Fill.OPTIONS);
                case COVER -> groups.add("covering", Configs.Cover.OPTIONS);
                case FLUID -> groups.add("fluids", Configs.Fluid.OPTIONS);
                case BEDROCK -> groups.add("bedrock", Configs.Bedrock.OPTIONS);
            }
        }
        groups.add("range", Configs.Core.WORK_RANGE, Configs.Core.ITERATOR_SHAPE,
                Configs.Core.CHECK_PLAYER_INTERACTION_RANGE);
        groups.add("performance", Configs.Core.WORK_PER_TICK, Configs.Core.LAG_CHECK, Configs.Core.LAG_CHECK_MAX);
        if (WorkspaceMode.PRINT.active()) printingOptions(groups, printingDetails);
        if (WorkspaceMode.MINE.active()) function(groups, WorkspacePage.MINE);
        if (WorkspaceMode.FILL.active() || WorkspaceMode.COVER.active() || WorkspaceMode.FLUID.active()) {
            groups.add("placement", Configs.Placement.OPTIONS);
        }
    }

    private static void printingOptions(Sections groups, boolean details) {
        groups.add("repair", Configs.Print.PRINT_SKIP, Configs.Print.PRINT_SKIP_LIST,
                Configs.Print.BREAK_WRONG_BLOCK, Configs.Print.BREAK_EXTRA_BLOCK, Configs.Print.REPAIR_RAIL_SHAPE,
                Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK);
        groups.add("print_breaking", PRINT_BREAK_RULES);
        groups.add("reserve", Configs.Print.PRINT_RESERVE_ITEMS,
                Configs.Print.PRINT_RESERVE_PER_STACK, Configs.Print.PRINT_RESERVE_ITEM_COUNT);
        groups.add("placement", Configs.Placement.OPTIONS);
        if (details) groups.add("printing_details", Configs.Print.OPTIONS);
    }

    private static void function(Sections groups, WorkspacePage page) {
        switch (page) {
            case MINE -> {
                groups.add("mine_range", Configs.Mine.MINE_SELECTION_TYPE);
                groups.add("mining", Configs.Mine.OPTIONS);
                groups.add("breaking", SHARED_BREAK_OPTIONS);
            }
            case FILL -> {
                groups.add("filling", Configs.Fill.OPTIONS);
                groups.add("placement", Configs.Placement.OPTIONS);
            }
            case COVER -> {
                groups.add("covering", Configs.Cover.OPTIONS);
                groups.add("placement", Configs.Placement.OPTIONS);
            }
            case FLUID -> {
                groups.add("fluids", Configs.Fluid.OPTIONS);
                groups.add("placement", Configs.Placement.OPTIONS);
            }
            case BEDROCK -> {
                groups.add("state", Configs.Hotkeys.BEDROCK);
                groups.add("bedrock", Configs.Bedrock.OPTIONS);
            }
            default -> throw new IllegalArgumentException("Not a complete workbench function: " + page);
        }
    }

    private static final class Sections {
        private final List<Section> sections = new ArrayList<>();
        private final Set<IConfigBase> added = new LinkedHashSet<>();

        void add(String key, IConfigBase... configs) {
            this.add(key, List.of(configs));
        }

        void add(String key, Collection<? extends IConfigBase> configs) {
            List<IConfigBase> visible = configs.stream().filter(ConfigMetadata::isVisible)
                    .filter(this.added::add).map(config -> (IConfigBase) config).toList();
            if (!visible.isEmpty()) this.sections.add(new Section(key, visible));
        }
    }
}
