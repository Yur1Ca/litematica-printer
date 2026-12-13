package me.aleksilassila.litematica.printer.config;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonObject;
import fi.dy.masa.malilib.config.*;
import fi.dy.masa.malilib.config.options.*;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.KeybindSettings;
import fi.dy.masa.malilib.util.restrictions.UsageRestriction;
import fi.dy.masa.malilib.config.ConfigManager;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.enums.*;
import me.aleksilassila.litematica.printer.gui.ConfigUi;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import net.minecraft.world.level.block.Blocks;

public class Configs extends ConfigBuilders implements IConfigHandler {
    private static final Configs INSTANCE = new Configs();

    public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.all();
    public static final ImmutableList<IHotkey> HOTKEYS = ConfigGroups.hotkeys(OPTIONS);

    /** Operation colors/styles adapted from BiliXWhite/litematica-printer@6cef6d31. */
    public static class Highlight {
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
        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.highlightOptions();
    }

    public static class Core {
        private static boolean isSingleMode() {
            return WORK_MODE.getOptionListValue().equals(WorkingModeType.SINGLE);
        }

        private static boolean isMultiMode() {
            return WORK_MODE.getOptionListValue().equals(WorkingModeType.MULTI);
        }

        private static ConfigBooleanHotkeyed modeToggle(String key) {
            return booleanHotkey(key).defaultValue(false).setVisible(Core::isMultiMode).build();
        }

        public static final ConfigBooleanHotkeyed WORK_SWITCH =
                booleanHotkey("workingSwitch").defaultValue(false).defaultHotkey("CAPS_LOCK")
                .keybindSettings(KeybindSettings.PRESS_ALLOWEXTRA_EMPTY).build();
        public static final ConfigOptionList WORK_MODE =
                optionList("modeSwitch").defaultValue(WorkingModeType.SINGLE).build();
        public static final ConfigBooleanHotkeyed PRINT = modeToggle("print");
        public static final ConfigBooleanHotkeyed MINE = modeToggle("mine");
        public static final ConfigBooleanHotkeyed FILL = modeToggle("fill");
        public static final ConfigBooleanHotkeyed FLUID = modeToggle("fluid");
        public static final ConfigBooleanHotkeyed COVER = modeToggle("cover");
        public static final ConfigOptionList WORK_MODE_TYPE = optionList("printerMode").defaultValue(PrintModeType.PRINTER)
                .setVisible(Core::isSingleMode).build();
        public static final ConfigInteger WORK_RANGE = boundedInt("workRange", 6, 1, 256);
        public static final ConfigBoolean CHECK_PLAYER_INTERACTION_RANGE = toggle("checkPlayerInteractionRange", true);
        public static final ConfigBoolean LAG_CHECK = toggle("printerLagCheck", false);
        public static final ConfigInteger LAG_CHECK_MAX = integer("printerLagCheckMax").defaultValue(20)
                .setVisible(LAG_CHECK::getBooleanValue).range(20, 1200).build();
        public static final ConfigOptionList ITERATOR_SHAPE =
                optionList("printerIteratorShape").defaultValue(RadiusShapeType.SPHERE).build();
        public static final ConfigInteger WORK_PER_TICK = boundedInt("workPerTick", 8192, 256, 131072);
        public static final ConfigBoolean RENDER_HUD = toggle("renderHud", false);
        public static final ConfigBoolean MISSING_MATERIAL_HUD = toggle("missingMaterialHud", false);
        public static final ConfigInteger RENDER_HUD_X = integer("renderHudX").defaultValue(10).range(0, 4096)
                .setVisible(() -> RENDER_HUD.getBooleanValue() || MISSING_MATERIAL_HUD.getBooleanValue()).build();
        public static final ConfigInteger RENDER_HUD_Y = integer("renderHudY").defaultValue(10).range(0, 4096)
                .setVisible(() -> RENDER_HUD.getBooleanValue() || MISSING_MATERIAL_HUD.getBooleanValue()).build();
        public static final ConfigInteger RENDER_HUD_SCALE = integer("renderHudScale").defaultValue(100).range(50, 200)
                .setVisible(() -> RENDER_HUD.getBooleanValue() || MISSING_MATERIAL_HUD.getBooleanValue()).build();
        public static final ConfigBoolean AUTO_DISABLE_PRINTER = toggle("printerAutoDisable", true);
        public static final ConfigBoolean RENDER_ONLY_HOLDING_ITEMS = toggle("printerRenderOnlyHoldingItems", false);

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.coreOptions();
    }

    public static class Special {
        public static final ConfigBoolean UNLOCK_BEACON_EFFECTS = toggle("unlockBeaconEffects", false);
        public static final ConfigBoolean TWEAKEROO_ANGEL_BLOCK_MAY_BUILD =
                bool("tweakerooAngelBlockMayBuild").defaultValue(false)
                .setVisible(ModLoadUtils::isTweakerooLoaded).build();
        public static final ConfigBoolean VOID_WAREHOUSE_RESTOCK = toggle("voidWarehouseRestock", false);
        public static final ConfigBoolean VOID_WAREHOUSE_DIRECT_PLACE = toggle("voidWarehouseDirectPlace", false);
        public static final ConfigBoolean VOID_WAREHOUSE_MATERIAL_LIST = toggle("voidWarehouseMaterialList", false);
        public static final ConfigBoolean VOID_WAREHOUSE_RETURN = toggle("voidWarehouseReturn", false);

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.specialOptions();
    }

    public static class Placement {
        public static final ConfigInteger PLACE_INTERVAL = boundedInt("placeInterval", 0, 0, 20);
        public static final ConfigInteger PLACE_BLOCKS_PER_TICK = boundedInt("placeBlocksPerTick", 1, 0, 256);
        public static final ConfigInteger PLACE_COOLDOWN = boundedInt("placeCooldown", 8, 0, 64);
        public static final ConfigBoolean FALLING_CHECK = toggle("printFallingBlockCheck", true);
        public static final ConfigBoolean QUICK_SHULKER = toggle("quickShulker", false);
        public static final ConfigOptionList QUICK_SHULKER_MODE =
                optionList("quickShulkerMode").defaultValue(QuickShulkerModeType.INVOKE).build();
        public static final ConfigInteger QUICK_SHULKER_COOLDOWN = boundedInt("quickShulkerCooldown", 1, 0, 20);
        public static final ConfigBoolean STORE_ORDERLY = toggle("storeOrderly", false);

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.placementOptions();
    }

    public static class Break {
        private static boolean isCustom() {
            return BREAK_LIMITER.getOptionListValue().equals(ExcavateListMode.CUSTOM);
        }

        private static boolean isWhitelist() {
            return isCustom() && BREAK_LIMIT.getOptionListValue().equals(UsageRestriction.ListType.WHITELIST);
        }

        private static boolean isBlacklist() {
            return isCustom() && BREAK_LIMIT.getOptionListValue().equals(UsageRestriction.ListType.BLACKLIST);
        }

        public static final ConfigBoolean BREAK_USE_DELAYED_DESTROY = toggle("breakUseDelayedDestroy", false);

        public static final ConfigInteger BREAK_BLOCKS_PER_TICK = boundedInt("breakBlocksPerTick", 0, 0, 1000);

        public static final ConfigInteger BREAK_PROGRESS_THRESHOLD = boundedInt("breakProgressThreshold", 100, 70, 100);
        public static final ConfigInteger BREAK_INTERVAL = boundedInt("breakInterval", 0, 0, 20);
        public static final ConfigInteger BREAK_COOLDOWN = boundedInt("breakCooldown", 8, 0, 64);
        public static final ConfigBoolean BREAK_CHECK_HARDNESS = toggle("breakCheckHardness", true);
        public static final ConfigBoolean BREAK_AUTO_TOOL = toggle("breakAutoTool", false);
        public static final ConfigInteger BREAK_TOOL_RESERVE = boundedInt("breakToolReserve", 20, 0, 1000);
        public static final ConfigOptionList BREAK_LIMITER =
                optionList("breakLimiter").defaultValue(ExcavateListMode.CUSTOM).build();
        public static final ConfigOptionList BREAK_LIMIT =
                optionList("breakLimit").defaultValue(UsageRestriction.ListType.NONE)
                .setVisible(Break::isCustom).build();
        public static final ConfigStringList BREAK_WHITELIST = stringList("breakWhitelist")
                .setVisible(Break::isWhitelist).build();
        public static final ConfigStringList BREAK_BLACKLIST = stringList("breakBlacklist")
                .setVisible(Break::isBlacklist).build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.breakOptions();
    }

    public static class Bedrock {
        public static final ConfigInteger BEDROCK_INTERVAL = boundedInt("bedrockStartInterval", 0, 0, 20);
        public static final ConfigInteger BEDROCK_BLOCKS_PER_TICK = boundedInt("bedrockBlocksPerTick", 6, 1, 8);
        public static final ConfigBoolean BEDROCK_ALLOW_SIDE = toggle("bedrockAllowSide", false);
        public static final ConfigStringList BEDROCK_WHITELIST = stringList("bedrockWhitelist").build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.bedrockOptions();
    }

    public static class Print {
        public static final ConfigOptionList PRINT_SELECTION_TYPE =
                optionList("printSelectionType").defaultValue(SelectionType.LITEMATICA_RENDER_LAYER).build();
        public static final ConfigBoolean EASY_PLACE_PROTOCOL = toggle("easyPlaceProtocol", true);
        public static final ConfigBoolean PLACE_IN_AIR = toggle("placeInAir", true);
        public static final ConfigBoolean PRINT_SORT_TARGETS = toggle("printSortTargets", true);
        public static final ConfigBoolean PRINT_SORT_SIDES = toggle("printSortSides", true);
        public static final ConfigBoolean REPAIR_RAIL_SHAPE = toggle("printRepairRailShape", false);
        public static final ConfigBoolean PRINT_SKIP = toggle("printSkip", false);
        public static final ConfigStringList PRINT_SKIP_LIST = stringList("printSkipList").build();
        public static final ConfigBoolean PRINT_FORCED_SNEAK = toggle("printForcedSneak", false);
        public static final ConfigBoolean PRINT_RESERVE_ITEMS = toggle("printReserveItems", false);
        public static final ConfigBoolean PRINT_RESERVE_PER_STACK = toggleWhen("printReservePerStack", PRINT_RESERVE_ITEMS);
        public static final ConfigInteger PRINT_RESERVE_ITEM_COUNT =
                integer("printReserveItemCount").defaultValue(1).range(1, 64)
                .setVisible(PRINT_RESERVE_ITEMS::getBooleanValue).build();
        public static final ConfigBoolean PRINT_REPLACE = toggle("printReplace", true);
        public static final ConfigStringList REPLACEABLE_LIST =
                stringList("printReplaceableList").defaultValue(Blocks.SNOW, Blocks.LAVA, Blocks.WATER, Blocks.BUBBLE_COLUMN, Blocks.SHORT_GRASS).build();
        public static final ConfigBoolean SKIP_WATERLOGGED_BLOCK = toggle("printSkipWaterlogged", false);
        public static final ConfigBoolean REPLACE_CORAL = toggle("printReplaceCoral", false);
        public static final ConfigBooleanHotkeyed PRINT_ICE_FOR_WATER =
                booleanHotkey("printIceForWater").defaultValue(false).build();
        public static final ConfigBoolean STRIP_LOGS = toggle("printAutoStripLogs", false);
        public static final ConfigBoolean NOTE_BLOCK_TUNING = toggle("printAutoTuning", true);
        public static final ConfigBoolean SAFELY_OBSERVER = toggle("printSafelyObserver", true);
        public static final ConfigBoolean PRINT_IRON_TRAPDOOR_DEBUG_STICK = toggle("printIronTrapdoorDebugStick", false);
        public static final ConfigBoolean FILL_COMPOSTER = toggle("printAutoFillComposter", false);
        public static final ConfigStringList FILL_COMPOSTER_WHITELIST = stringList("printAutoFillComposterWhitelist")
                .setVisible(FILL_COMPOSTER::getBooleanValue).build();
        public static final ConfigBoolean BONEMEAL_CROPS = toggle("printBonemealCrops", false);
        public static final ConfigInteger BONEMEAL_CROPS_CLICKS =
                integer("printBonemealCropsClicks").defaultValue(10).range(1, 32)
                .setVisible(BONEMEAL_CROPS::getBooleanValue).build();
        public static final ConfigBoolean BREAK_WRONG_BLOCK = toggle("printBreakWrongBlock", false);
        public static final ConfigBoolean BREAK_EXTRA_BLOCK = toggle("printBreakExtraBlock", false);
        public static final ConfigBoolean BREAK_WRONG_STATE_BLOCK = toggle("printBreakWrongStateBlock", false);

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.printOptions();
    }

    public static class Mine {
        private static boolean isCustom() {
            return EXCAVATE_LIMITER.getOptionListValue().equals(ExcavateListMode.CUSTOM);
        }

        private static boolean isWhitelist() {
            return isCustom() && EXCAVATE_LIMIT.getOptionListValue().equals(UsageRestriction.ListType.WHITELIST);
        }

        private static boolean isBlacklist() {
            return isCustom() && EXCAVATE_LIMIT.getOptionListValue().equals(UsageRestriction.ListType.BLACKLIST);
        }

        public static final ConfigOptionList MINE_SELECTION_TYPE =
                optionList("mineSelectionType").defaultValue(SelectionType.LITEMATICA_SELECTION).build();
        public static final ConfigBoolean MINE_TRENCH_MODE = toggle("mineTrenchMode", false);
        public static final ConfigStringList MINE_TRENCH_FILL_BLOCK_LIST =
                stringList("mineTrenchFillBlockList").defaultValue(Blocks.SAND)
                .setVisible(MINE_TRENCH_MODE::getBooleanValue).build();
        public static final ConfigOptionList EXCAVATE_LIMITER =
                optionList("excavateLimiter").defaultValue(ExcavateListMode.CUSTOM).build();
        public static final ConfigOptionList EXCAVATE_LIMIT =
                optionList("excavateLimit").defaultValue(UsageRestriction.ListType.NONE)
                .setVisible(Mine::isCustom).build();
        public static final ConfigStringList EXCAVATE_WHITELIST = stringList("excavateWhitelist")
                .setVisible(Mine::isWhitelist).build();
        public static final ConfigStringList EXCAVATE_BLACKLIST = stringList("excavateBlacklist")
                .setVisible(Mine::isBlacklist).build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.mineOptions();
    }

    public static class Fill {
        private static boolean isBlocklist() {
            return FILL_BLOCK_MODE.getOptionListValue().equals(FillBlockModeType.BLOCKLIST);
        }

        public static final ConfigOptionList FILL_SELECTION_TYPE =
                optionList("fillSelectionType").defaultValue(SelectionType.LITEMATICA_SELECTION).build();
        public static final ConfigOptionList FILL_BLOCK_MODE =
                optionList("fillBlockMode").defaultValue(FillBlockModeType.BLOCKLIST).build();
        public static final ConfigStringList FILL_BLOCK_LIST = stringList("fillBlockList").defaultValue(Blocks.COBBLESTONE)
                .setVisible(Fill::isBlocklist).build();
        public static final ConfigOptionList FILL_BLOCK_FACING =
                optionList("fillModeFacing").defaultValue(FillModeFacingType.NONE).build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.fillOptions();
    }

    public static class Cover {
        private static boolean isBlocklist() {
            return COVER_BLOCK_MODE.getOptionListValue().equals(FillBlockModeType.BLOCKLIST);
        }

        public static final ConfigOptionList COVER_SELECTION_TYPE =
                optionList("coverSelectionType").defaultValue(SelectionType.LITEMATICA_SELECTION).build();
        public static final ConfigOptionList COVER_BLOCK_MODE =
                optionList("coverBlockMode").defaultValue(FillBlockModeType.BLOCKLIST).build();
        public static final ConfigOptionList COVER_MOB_TYPE =
                optionList("coverMobType").defaultValue(CoverMobType.WITHER_SKELETON).build();
        public static final ConfigStringList COVER_BLOCK_LIST = stringList("coverBlockList")
                .defaultValue("#minecraft:carpets", "#minecraft:slabs", "#minecraft:rails")
                .setVisible(Cover::isBlocklist).build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.coverOptions();
    }

    public static class Fluid {
        public static final ConfigOptionList FLUID_SELECTION_TYPE =
                optionList("fluidSelectionType").defaultValue(SelectionType.LITEMATICA_SELECTION).build();
        public static final ConfigBoolean FILL_FLOWING_FLUID = toggle("fluidModeFillFlowing", true);
        public static final ConfigStringList FLUID_REPLACE_BLOCK_LIST =
                stringList("fluidReplaceBlockList").defaultValue(Blocks.SAND).build();
        public static final ConfigStringList FLUID_LIST =
                stringList("fluidList").defaultValue(Blocks.WATER, Blocks.LAVA).build();

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.fluidOptions();
    }

    public static class Hotkeys {
        public static final ConfigHotkey SYNC_INVENTORY = hotkey("syncInventory")
                .defaultStorageString("").build();
        public static final ConfigHotkey OPEN_SCREEN = hotkey("openScreen")
                .defaultStorageString("Z,Y").build();
        public static final ConfigHotkey CLOSE_ALL_MODE = hotkey("closeAllMode")
                .defaultStorageString("LEFT_CONTROL,G").build();
        public static final ConfigHotkey SWITCH_PRINTER_MODE = hotkey("switchPrinterMode")
                .bindConfig(Core.WORK_MODE_TYPE)
                .setVisible(Core::isSingleMode).build();
        public static final ConfigBooleanHotkeyed BEDROCK = Core.modeToggle("bedrock");

        public static final ImmutableList<IConfigBase> OPTIONS = ConfigGroups.hotkeysOptions();
    }

    @Override
    public void load() {
        PrinterConfigFile.load();
    }

    public static boolean readOptions(JsonObject root) {
        return PrinterConfigFile.readOptions(root);
    }

    @Override
    public void save() {
        PrinterConfigFile.save();
    }

    public static void init() {
        Configs.INSTANCE.load();
        ConfigManager.getInstance().registerConfigHandler(Reference.MOD_ID, Configs.INSTANCE);
        InputEventHandler.getKeybindManager().registerKeybindProvider(InputHandler.getInstance());
        InputEventHandler.getInputManager().registerKeyboardInputHandler(InputHandler.getInstance());
        fi.dy.masa.malilib.registry.Registry.CONFIG_SCREEN.registerConfigScreenFactory(
                new fi.dy.masa.malilib.util.data.ModInfo(Reference.MOD_ID, Reference.MOD_NAME, ConfigUi::new)
        );
    }

    public static void saveToFile() {
        Configs.INSTANCE.save();
    }
}
