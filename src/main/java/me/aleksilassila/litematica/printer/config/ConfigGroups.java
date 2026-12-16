package me.aleksilassila.litematica.printer.config;

import com.google.common.collect.ImmutableList;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.hotkeys.IHotkey;

import java.util.LinkedHashSet;

/** Registration order for each group. Each list is built only after its own options initialize. */
final class ConfigGroups {
    private ConfigGroups() {}

    static ImmutableList<IConfigBase> all() {
        var options = new LinkedHashSet<IConfigBase>();
        options.addAll(Configs.Core.OPTIONS);
        options.addAll(Configs.Special.OPTIONS);
        options.addAll(Configs.Placement.OPTIONS);
        options.addAll(Configs.Break.OPTIONS);
        options.addAll(Configs.Hotkeys.OPTIONS);
        options.addAll(Configs.Print.OPTIONS);
        options.addAll(Configs.Mine.OPTIONS);
        options.addAll(Configs.Fill.OPTIONS);
        options.addAll(Configs.Cover.OPTIONS);
        options.addAll(Configs.Fluid.OPTIONS);
        options.addAll(Configs.Bedrock.OPTIONS);
        options.addAll(Configs.Highlight.OPTIONS);
        return ImmutableList.copyOf(options);
    }

    static ImmutableList<IHotkey> hotkeys(Iterable<IConfigBase> options) {
        var hotkeys = ImmutableList.<IHotkey>builder();
        for (var option : options) {
            if (option instanceof IHotkey hotkey) hotkeys.add(hotkey);
        }
        return hotkeys.build();
    }

    static ImmutableList<IConfigBase> highlightOptions() {
        return ImmutableList.of(
            Configs.Highlight.ENABLED,
            Configs.Highlight.NEXT_ENABLED,
            Configs.Highlight.PLACE,
            Configs.Highlight.ADJUST,
            Configs.Highlight.BREAK,
            Configs.Highlight.FAILED,
            Configs.Highlight.NEXT,
            Configs.Highlight.STYLE,
            Configs.Highlight.FADE_DURATION,
            Configs.Highlight.THROUGH_WALLS);
    }

    static ImmutableList<IConfigBase> coreOptions() {
        return ImmutableList.of(
            Configs.Core.WORK_SWITCH,
            Configs.Core.WORK_MODE,
            Configs.Core.WORK_MODE_TYPE,
            Configs.Core.PRINT,
            Configs.Core.MINE,
            Configs.Core.FILL,
            Configs.Core.FLUID,
            Configs.Core.COVER,
            Configs.Core.WORK_RANGE,
            Configs.Core.WORK_PER_TICK,
            Configs.Core.RENDER_HUD,
            Configs.Core.MISSING_MATERIAL_HUD,
            Configs.Core.RENDER_HUD_X,
            Configs.Core.RENDER_HUD_Y,
            Configs.Core.RENDER_HUD_SCALE,
            ProgressHudConfig.ENABLED,
            ProgressHudConfig.OFFSET_RIGHT,
            ProgressHudConfig.OFFSET_TOP,
            ProgressHudConfig.SHOW_BAR,
            ProgressHudConfig.UPDATE_INTERVAL,
            ProgressHudConfig.HIDE_WHEN_EMPTY,
            Configs.Core.LAG_CHECK,
            Configs.Core.LAG_CHECK_MAX,
            Configs.Core.CHECK_PLAYER_INTERACTION_RANGE,
            Configs.Core.ITERATOR_SHAPE,
            Configs.Core.AUTO_DISABLE_PRINTER,
            Configs.Core.RENDER_ONLY_HOLDING_ITEMS
        );
    }

    static ImmutableList<IConfigBase> specialOptions() {
        return ImmutableList.of(
            //#if MC < 260200
            Configs.Special.UNLOCK_BEACON_EFFECTS,
            //#endif
            Configs.Special.TWEAKEROO_ANGEL_BLOCK_MAY_BUILD,
            Configs.Placement.QUICK_SHULKER,
            Configs.Placement.QUICK_SHULKER_MODE,
            Configs.Placement.QUICK_SHULKER_COOLDOWN,
            Configs.Placement.STORE_ORDERLY,
            Configs.Special.VOID_WAREHOUSE_RESTOCK,
            Configs.Special.VOID_WAREHOUSE_DIRECT_PLACE,
            Configs.Special.VOID_WAREHOUSE_RETURN,
            Configs.Special.VOID_WAREHOUSE_MATERIAL_LIST
        );
    }

    static ImmutableList<IConfigBase> placementOptions() {
        return ImmutableList.of(
            Configs.Placement.PLACE_INTERVAL,
            Configs.Placement.PLACE_BLOCKS_PER_TICK,
            Configs.Placement.PLACE_COOLDOWN,
            Configs.Placement.FALLING_CHECK
        );
    }

    static ImmutableList<IConfigBase> breakOptions() {
        return ImmutableList.of(
            Configs.Break.BREAK_INTERVAL,
            Configs.Break.BREAK_BLOCKS_PER_TICK,
            Configs.Break.BREAK_USE_DELAYED_DESTROY,
            Configs.Break.BREAK_PROGRESS_THRESHOLD,
            Configs.Break.BREAK_COOLDOWN,
            Configs.Break.BREAK_CHECK_HARDNESS,
            Configs.Break.BREAK_AUTO_TOOL,
            Configs.Break.BREAK_TOOL_RESERVE,

            Configs.Break.BREAK_LIMITER,
            Configs.Break.BREAK_LIMIT,
            Configs.Break.BREAK_WHITELIST,
            Configs.Break.BREAK_BLACKLIST
        );
    }

    static ImmutableList<IConfigBase> bedrockOptions() {
        return ImmutableList.of(
            Configs.Bedrock.BEDROCK_INTERVAL,
            Configs.Bedrock.BEDROCK_BLOCKS_PER_TICK,
            Configs.Bedrock.BEDROCK_ALLOW_SIDE,
            Configs.Bedrock.BEDROCK_WHITELIST
        );
    }

    static ImmutableList<IConfigBase> printOptions() {
        return ImmutableList.of(
            Configs.Print.PRINT_SELECTION_TYPE,
            Configs.Print.EASY_PLACE_PROTOCOL,
            Configs.Print.PLACE_IN_AIR,
            Configs.Print.PRINT_SORT_TARGETS,
            Configs.Print.PRINT_SORT_SIDES,
            Configs.Print.REPAIR_RAIL_SHAPE,
            Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK,
            Configs.Print.PRINT_FORCED_SNEAK,
            Configs.Print.PRINT_RESERVE_ITEMS,
            Configs.Print.PRINT_RESERVE_PER_STACK,
            Configs.Print.PRINT_RESERVE_ITEM_COUNT,
            Configs.Print.BREAK_WRONG_BLOCK,
            Configs.Print.BREAK_EXTRA_BLOCK,
            Configs.Print.BREAK_WRONG_STATE_BLOCK,
            Configs.Print.PRINT_SKIP,
            Configs.Print.PRINT_SKIP_LIST,
            Configs.Print.PRINT_REPLACE,
            Configs.Print.REPLACEABLE_LIST,
            Configs.Print.SKIP_WATERLOGGED_BLOCK,
            Configs.Print.PRINT_ICE_FOR_WATER,
            BucketPrintOptions.WATER,
            BucketPrintOptions.LAVA,
            Configs.Print.SAFELY_OBSERVER,
            Configs.Print.STRIP_LOGS,
            Configs.Print.NOTE_BLOCK_TUNING,
            Configs.Print.REPLACE_CORAL,
            Configs.Print.FILL_COMPOSTER,
            Configs.Print.FILL_COMPOSTER_WHITELIST,
            Configs.Print.BONEMEAL_CROPS
            , Configs.Print.BONEMEAL_CROPS_CLICKS
        );
    }

    static ImmutableList<IConfigBase> mineOptions() {
        return ImmutableList.of(
            Configs.Mine.MINE_SELECTION_TYPE,
            Configs.Mine.MINE_TRENCH_MODE,
            Configs.Mine.MINE_TRENCH_FILL_BLOCK_LIST,
            Configs.Mine.EXCAVATE_LIMITER,
            Configs.Mine.EXCAVATE_LIMIT,
            Configs.Mine.EXCAVATE_WHITELIST,
            Configs.Mine.EXCAVATE_BLACKLIST
        );
    }

    static ImmutableList<IConfigBase> fillOptions() {
        return ImmutableList.of(
            Configs.Fill.FILL_SELECTION_TYPE,
            Configs.Fill.FILL_BLOCK_MODE,
            Configs.Fill.FILL_BLOCK_LIST,
            Configs.Fill.FILL_BLOCK_FACING
        );
    }

    static ImmutableList<IConfigBase> coverOptions() {
        return ImmutableList.of(
            Configs.Cover.COVER_SELECTION_TYPE,
            Configs.Cover.COVER_MOB_TYPE,
            Configs.Cover.COVER_BLOCK_MODE,
            Configs.Cover.COVER_BLOCK_LIST
        );
    }

    static ImmutableList<IConfigBase> fluidOptions() {
        return ImmutableList.of(
            Configs.Fluid.FLUID_SELECTION_TYPE,
            Configs.Fluid.FILL_FLOWING_FLUID,
            Configs.Fluid.FLUID_REPLACE_BLOCK_LIST,
            Configs.Fluid.FLUID_LIST
        );
    }

    static ImmutableList<IConfigBase> hotkeysOptions() {
        return ImmutableList.of(
            Configs.Hotkeys.OPEN_SCREEN,
            Configs.Hotkeys.SYNC_INVENTORY,
            Configs.Core.WORK_SWITCH,
            Configs.Hotkeys.CLOSE_ALL_MODE,
            Configs.Hotkeys.SWITCH_PRINTER_MODE,

            Configs.Core.PRINT,
            Configs.Core.MINE,
            Configs.Core.FILL,
            Configs.Core.FLUID,
            Configs.Core.COVER,
            Configs.Hotkeys.BEDROCK
        );
    }
}
