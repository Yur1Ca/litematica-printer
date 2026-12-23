package me.aleksilassila.litematica.printer.gui;

import fi.dy.masa.malilib.config.IConfigBase;
import me.aleksilassila.litematica.printer.config.BucketPrintOptions;
import me.aleksilassila.litematica.printer.config.ConfigMetadata;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.enums.ExcavateListMode;
import fi.dy.masa.malilib.util.restrictions.UsageRestriction;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceConfigModelTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void miningWorkbenchUsesTheExistingRangeAndSharedBreakSettings() {
        var previousMode = Configs.Core.WORK_MODE.getOptionListValue();
        var previousType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.MINE);
            List<IConfigBase> configs = configs(WorkspacePage.WORKBENCH);
            assertTrue(configs.contains(Configs.Mine.MINE_SELECTION_TYPE));
            assertTrue(configs.contains(Configs.Break.BREAK_BLOCKS_PER_TICK));
            assertFalse(configs.contains(Configs.Print.PRINT_SELECTION_TYPE));
            assertFalse(configs.contains(Configs.Core.PRINT));
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(previousMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousType);
        }
    }

    @Test void multiModeWorkbenchKeepsEveryExistingFeatureSwitchIncludingBedrock() {
        var previousMode = Configs.Core.WORK_MODE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.MULTI);
            List<IConfigBase> configs = configs(WorkspacePage.WORKBENCH);
            assertTrue(configs.containsAll(List.of(Configs.Core.PRINT, Configs.Core.MINE,
                    Configs.Core.FILL, Configs.Core.COVER, Configs.Core.FLUID, Configs.Hotkeys.BEDROCK)));
            assertFalse(configs.contains(Configs.Core.WORK_MODE_TYPE));
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(previousMode);
        }
    }

    @Test void functionPagesEditTheSamePlacementConfigAndNeverMutateModes() {
        var mode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        boolean running = Configs.Core.WORK_SWITCH.getBooleanValue();
        for (WorkspacePage page : List.of(WorkspacePage.PRINT, WorkspacePage.FILL,
                WorkspacePage.COVER, WorkspacePage.FLUID)) {
            IConfigBase count = configs(page).stream()
                    .filter(c -> c == Configs.Placement.PLACE_BLOCKS_PER_TICK).findFirst().orElseThrow();
            assertSame(Configs.Placement.PLACE_BLOCKS_PER_TICK, count);
        }
        for (WorkspacePage page : WorkspacePage.values()) configs(page);
        assertSame(mode, Configs.Core.WORK_MODE_TYPE.getOptionListValue());
        assertEquals(running, Configs.Core.WORK_SWITCH.getBooleanValue());
    }

    @Test void printingDetailsAlwaysExposeEveryVisiblePrintOption() {
        assertTrue(configs(WorkspacePage.PRINT).containsAll(
                Configs.Print.OPTIONS.stream().filter(ConfigMetadata::isVisible).toList()));
        assertTrue(WorkspaceConfigModel.allVisibleConfigs().contains(Configs.Print.BREAK_WRONG_STATE_BLOCK),
                "Global search must still include every detail option");
    }

    @Test void printingWorkbenchIncludesRequestedCommonOptionsAndPerformanceControls() {
        var previousMode = Configs.Core.WORK_MODE.getOptionListValue();
        var previousType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        boolean previousLagCheck = Configs.Core.LAG_CHECK.getBooleanValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            Configs.Core.LAG_CHECK.setBooleanValue(true);
            List<IConfigBase> configs = configs(WorkspacePage.WORKBENCH);
            assertTrue(configs.containsAll(List.of(Configs.Core.WORK_PER_TICK, Configs.Core.LAG_CHECK,
                    Configs.Core.LAG_CHECK_MAX, Configs.Core.CHECK_PLAYER_INTERACTION_RANGE,
                    Configs.Print.PRINT_SKIP, Configs.Print.PRINT_SKIP_LIST, Configs.Print.SAFELY_OBSERVER,
                    Configs.Print.PRINT_ICE_FOR_WATER)));
            assertFalse(configs.contains(Configs.Print.BREAK_WRONG_STATE_BLOCK),
                    "Printing's workbench stays curated; its detail page contains the remainder");
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(previousMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousType);
            Configs.Core.LAG_CHECK.setBooleanValue(previousLagCheck);
        }
    }

    @Test void nonPrintingModesExposeTheirFullFunctionPageOnTheWorkbench() {
        var previousMode = Configs.Core.WORK_MODE.getOptionListValue();
        var previousType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            var modes = List.of(PrintModeType.MINE, PrintModeType.FILL, PrintModeType.COVER,
                    PrintModeType.FLUID, PrintModeType.BEDROCK);
            var pages = List.of(WorkspacePage.MINE, WorkspacePage.FILL, WorkspacePage.COVER,
                    WorkspacePage.FLUID, WorkspacePage.BEDROCK);
            for (int i = 0; i < modes.size(); i++) {
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(modes.get(i));
                assertTrue(configs(WorkspacePage.WORKBENCH).containsAll(configs(pages.get(i))),
                        "Workbench must expose complete settings for " + modes.get(i));
            }
            assertTrue(configs(WorkspacePage.MINE).contains(Configs.Break.BREAK_USE_DELAYED_DESTROY));
            assertTrue(configs(WorkspacePage.MINE).contains(Configs.Break.BREAK_PROGRESS_THRESHOLD));
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(previousMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(previousType);
        }
    }

    @Test void workbenchAndPagesKeepPrintAndMiningFiltersSeparate() {
        var oldMode = Configs.Core.WORK_MODE.getOptionListValue();
        var oldType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        var oldLimiter = Configs.Break.BREAK_LIMITER.getOptionListValue();
        var oldLimit = Configs.Break.BREAK_LIMIT.getOptionListValue();
        var oldMineLimiter = Configs.Mine.EXCAVATE_LIMITER.getOptionListValue();
        var oldMineLimit = Configs.Mine.EXCAVATE_LIMIT.getOptionListValue();
        boolean oldPrint = Configs.Core.PRINT.getBooleanValue();
        boolean oldMine = Configs.Core.MINE.getBooleanValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.MINE);
            Configs.Break.BREAK_LIMITER.setOptionListValue(ExcavateListMode.CUSTOM);
            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.BLACKLIST);
            Configs.Mine.EXCAVATE_LIMITER.setOptionListValue(ExcavateListMode.CUSTOM);
            Configs.Mine.EXCAVATE_LIMIT.setOptionListValue(UsageRestriction.ListType.BLACKLIST);
            var printRules = List.of(Configs.Break.BREAK_LIMITER, Configs.Break.BREAK_LIMIT, Configs.Break.BREAK_BLACKLIST);
            var mineRules = List.of(Configs.Mine.EXCAVATE_LIMITER, Configs.Mine.EXCAVATE_LIMIT, Configs.Mine.EXCAVATE_BLACKLIST);
            for (WorkspacePage page : List.of(WorkspacePage.WORKBENCH, WorkspacePage.MINE)) {
                assertTrue(configs(page).containsAll(mineRules));
                assertTrue(configs(page).stream().noneMatch(printRules::contains));
                assertTrue(configs(page).contains(Configs.Break.BREAK_AUTO_TOOL));
            }
            assertTrue(configs(WorkspacePage.COMMON).stream().noneMatch(printRules::contains));
            assertTrue(configs(WorkspacePage.COMMON).contains(Configs.Break.BREAK_AUTO_TOOL));
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            for (WorkspacePage page : List.of(WorkspacePage.WORKBENCH, WorkspacePage.PRINT)) {
                assertTrue(configs(page).containsAll(printRules));
                assertTrue(configs(page).stream().noneMatch(mineRules::contains));
            }
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.MULTI);
            Configs.Core.PRINT.setBooleanValue(true);
            Configs.Core.MINE.setBooleanValue(true);
            Configs.Break.BREAK_LIMIT.setOptionListValue(UsageRestriction.ListType.WHITELIST);
            var both = configs(WorkspacePage.WORKBENCH);
            assertTrue(both.containsAll(mineRules));
            assertTrue(both.contains(Configs.Break.BREAK_WHITELIST));
            assertFalse(both.contains(Configs.Break.BREAK_BLACKLIST));
            assertEquals(both.size(), new LinkedHashSet<>(both).size());
            assertFalse(configs(WorkspacePage.MINE).contains(Configs.Break.BREAK_WHITELIST));
            assertTrue(WorkspaceConfigModel.allVisibleConfigs().contains(Configs.Break.BREAK_WHITELIST));
            assertTrue(ConfigUi.Tab.BREAK.getConfigs().containsAll(printRules));
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(oldMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldType);
            Configs.Break.BREAK_LIMITER.setOptionListValue(oldLimiter);
            Configs.Break.BREAK_LIMIT.setOptionListValue(oldLimit);
            Configs.Mine.EXCAVATE_LIMITER.setOptionListValue(oldMineLimiter);
            Configs.Mine.EXCAVATE_LIMIT.setOptionListValue(oldMineLimit);
            Configs.Core.PRINT.setBooleanValue(oldPrint);
            Configs.Core.MINE.setBooleanValue(oldMine);
        }
    }

    @Test void bucketOptionsShareTheExistingPrintingSection() {
        var sections = WorkspaceConfigModel.sections(WorkspacePage.PRINT).stream()
                .filter(section -> section.key().equals("printing")).toList();
        assertEquals(1, sections.size());
        assertTrue(sections.getFirst().configs().containsAll(List.of(
                Configs.Print.PRINT_ICE_FOR_WATER, BucketPrintOptions.WATER, BucketPrintOptions.LAVA)));
    }

    @Test void everyModeHasAQuickSectionAndAllOtherSettingsStayReachableOnce() {
        var oldType = Configs.Core.WORK_MODE.getOptionListValue();
        var oldMode = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            for (WorkspaceMode mode : WorkspaceMode.values()) {
                mode.select();
                var sections = WorkspaceConfigModel.sections(WorkspacePage.WORKBENCH, true);
                List<IConfigBase> options = sections.stream().flatMap(s -> s.configs().stream()).toList();
                assertTrue(options.containsAll(configs(mode.page)), mode.name());
                assertEquals(options.size(), new LinkedHashSet<>(options).size(), mode.name());
                assertTrue(sections.get(1).configs().contains(configs(mode.page).getFirst()), mode.name());
                assertEquals("range", sections.get(2).key());
            }
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(oldType);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldMode);
        }
    }

    @Test void onlyWorkbenchPrintingHasOptionalExtraDetails() {
        var oldMode = Configs.Core.WORK_MODE.getOptionListValue();
        var oldType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
        try {
            Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
            assertFalse(configs(WorkspacePage.WORKBENCH).contains(Configs.Print.BREAK_WRONG_STATE_BLOCK));
            var expanded = WorkspaceConfigModel.sections(WorkspacePage.WORKBENCH, true).stream()
                    .flatMap(section -> section.configs().stream()).toList();
            assertTrue(expanded.contains(Configs.Print.BREAK_WRONG_STATE_BLOCK));
            assertEquals(WorkspaceConfigModel.sections(WorkspacePage.PRINT, false),
                    WorkspaceConfigModel.sections(WorkspacePage.PRINT, true));
        } finally {
            Configs.Core.WORK_MODE.setOptionListValue(oldMode);
            Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldType);
        }
    }

    @Test void everyVisibleExistingConfigIsReachableAndSearchHasNoDuplicates() {
        Set<IConfigBase> reachable = new LinkedHashSet<>();
        Arrays.stream(WorkspacePage.values()).forEach(page -> reachable.addAll(configs(page)));
        List<IConfigBase> visible = Configs.OPTIONS.stream().filter(ConfigMetadata::isVisible).toList();
        assertTrue(reachable.containsAll(visible),
                () -> "Missing configs: " + visible.stream().filter(c -> !reachable.contains(c)).map(IConfigBase::getName).toList());
        List<IConfigBase> search = WorkspaceConfigModel.allVisibleConfigs();
        assertEquals(new LinkedHashSet<>(visible), new LinkedHashSet<>(search));
        assertEquals(new LinkedHashSet<>(search).size(), search.size());
    }

    private static List<IConfigBase> configs(WorkspacePage page) {
        return WorkspaceConfigModel.sections(page).stream()
                .flatMap(section -> section.configs().stream()).toList();
    }
}
