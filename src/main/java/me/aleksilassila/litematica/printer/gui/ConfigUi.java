package me.aleksilassila.litematica.printer.gui;

import com.google.common.collect.ImmutableList;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.widgets.WidgetDropDownList;
import fi.dy.masa.malilib.gui.widgets.WidgetListConfigOptions;
import fi.dy.masa.malilib.render.GuiContext;
//#if MC < 260400
import fi.dy.masa.malilib.render.RenderUtils;
//#endif
import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.Reference;
import me.aleksilassila.litematica.printer.config.ConfigMetadata;
import me.aleksilassila.litematica.printer.config.Configs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;

public class ConfigUi extends GuiConfigsBase {
    private static Tab tab = Tab.CORE;
    private WorkspacePage page = WorkspacePage.WORKBENCH;
    private boolean fullConfigList;
    private boolean printingDetails;
    private boolean initialized;
    private boolean rebuilding;
    private int visibilitySignature;
    private WorkspaceLayout layout;
    private WidgetDropDownList<WorkspacePage> pagePicker;

    public ConfigUi(@Nullable Screen parent) {
        super(10, 50, Reference.MOD_ID, parent, Reference.GUI_TITLE + "   " + I18n.FREE_NOTICE.getName().getString());
        this.setParent(parent);
    }

    public ConfigUi() {
        //#if MC > 260100
        //$$ this(Minecraft.getInstance().gui.screen());
        //#else
        this(Minecraft.getInstance().screen);
        //#endif
    }

    public static void refresh() {
        //#if MC > 260100
        //$$ if (Reference.MINECRAFT.gui.screen() instanceof ConfigUi gui) {
        //#else
        if (Reference.MINECRAFT.screen instanceof ConfigUi gui) {
        //#endif
            gui.initGui();
        }
    }

    @Override
    public void initGui() {
        if (this.rebuilding) return;
        this.rebuilding = true;
        try {
            this.flushPendingSettings();
            WorkspaceLayout nextLayout = this.fullConfigList ? this.fullListLayout() :
                    WorkspaceLayout.workspace(this.width, this.height, this.page == WorkspacePage.WORKBENCH);
            if (!nextLayout.equals(this.layout)) {
                this.layout = nextLayout;
                this.setListPosition(nextLayout.listX(), nextLayout.listY());
                this.configWidth = nextLayout.configWidth();
                this.reCreateListWidget();
            }
            // Flush before clearing: both text edits and keybind listeners belong to the old controls.
            this.clearOptions();
            super.initGui();
            this.pagePicker = null;
            if (this.fullConfigList) this.buildFullListTabs();
            else {
                if (this.layout.sidebarWidth() == 0) this.buildPagePicker();
                WorkspaceControls.build(this, this.layout, this.page, this.printingDetails);
            }
            this.buildFooter();
            this.initialized = true;
            this.visibilitySignature = this.currentVisibilitySignature();
        } finally {
            this.rebuilding = false;
        }
    }

    public void reset() {
        this.flushPendingSettings();
        reCreateListWidget();
        Objects.requireNonNull(getListWidget()).resetScrollbarPosition();
        initGui();
    }

    void selectPage(WorkspacePage page) {
        this.flushPendingSettings();
        this.page = page;
        this.fullConfigList = false;
        this.reset();
    }

    void selectTab(Tab selected) {
        this.flushPendingSettings();
        ConfigUi.tab = selected;
        this.fullConfigList = true;
        this.reset();
    }

    void togglePrintingDetails() {
        if (this.fullConfigList || this.page != WorkspacePage.WORKBENCH || !WorkspaceMode.PRINT.active()) return;
        this.flushPendingSettings();
        this.printingDetails = !this.printingDetails;
        this.reset();
    }

    void changeWorkspaceSetting(Runnable change, boolean resetScroll) {
        if (this.rebuilding) return;
        this.rebuilding = true;
        try {
            this.flushPendingSettings();
            // The mode callback can request a refresh synchronously. Rebuild once, after saving.
            change.run();
            WidgetListConfigOptions list = this.getListWidget();
            list.markConfigsModified();
            if (resetScroll) list.resetScrollbarPosition();
        } finally {
            this.rebuilding = false;
        }
        this.initGui();
    }

    private void flushPendingSettings() {
        if (!this.initialized) return;
        this.savePendingSettings(this.getListWidget());
    }

    void prepareListRebuild(WidgetListConfigOptions list) {
        this.savePendingSettings(list);
        this.clearOptions();
    }

    private void savePendingSettings(WidgetListConfigOptions list) {
        if (list != null) {
            list.applyPendingModifications();
            if (list.wereConfigsModified()) {
                this.onSettingsChanged();
                list.clearConfigsModifiedFlag();
            }
        }
    }

    @Override
    protected void buildConfigSwitcher() {
        this.modSwitchWidget = null;
        super.buildConfigSwitcher();
        if (this.modSwitchWidget != null) this.modSwitchWidget.setPosition(this.width - 155, 24);
    }

    @Override
    protected int getBrowserWidth() {
        return this.layout == null ? super.getBrowserWidth() : this.layout.listWidth();
    }

    @Override
    protected int getBrowserHeight() {
        return this.layout == null ? super.getBrowserHeight() : this.layout.listHeight();
    }

    @Override
    protected WidgetListConfigOptions createListWidget(int x, int y) {
        return new WorkspaceConfigList(x, y, this.getBrowserWidth(), this.getBrowserHeight(),
                this.getConfigWidth(), this, !this.fullConfigList);
    }

    WorkspaceLayout workspaceLayout() {
        return this.layout;
    }

    private void buildPagePicker() {
        this.pagePicker = new WidgetDropDownList<>(8, 42, this.layout.listWidth(), 18,
                Math.min(200, this.height - 80), 8, List.of(WorkspacePage.values()), WorkspacePage::title) {
            @Override protected void setSelectedEntry(int index) {
                super.setSelectedEntry(index);
                if (this.selectedEntry != null) ConfigUi.this.selectPage(this.selectedEntry);
            }
        };
        this.pagePicker.setSelectedEntry(this.page);
        this.addWidget(this.pagePicker);
    }

    @Override
    public boolean onMouseClicked(MouseButtonEvent event, boolean doubleClick) {
        // GuiBase dispatches to buttons first. An expanded popup must own clicks above the mode bar.
        if (this.modSwitchWidget != null && this.modSwitchWidget.onMouseClicked(event, doubleClick)) return true;
        if (this.pagePicker != null && this.pagePicker.onMouseClicked(event, doubleClick)) return true;
        return super.onMouseClicked(event, doubleClick);
    }

    private void buildFooter() {
        int y = this.layout.footerY();
        int buttonWidth = Math.min(124, (this.width - 88) / 2);
        String entry = text(this.fullConfigList ? "workspace" : "full_list");
        this.addButton(new WorkspaceButton(8, y, buttonWidth, 20, entry, WorkspaceButton.Style.NORMAL), (WorkspaceButton.Action) (button, mouseButton) -> {
            this.flushPendingSettings();
            this.fullConfigList = !this.fullConfigList;
            if (!this.fullConfigList) this.page = WorkspacePage.WORKBENCH;
            this.reset();
        });
        this.addButton(new WorkspaceButton(this.width - 76, y, 68, 20, text("done"), WorkspaceButton.Style.SELECTED),
                (WorkspaceButton.Action) (button, mouseButton) -> this.closeGui(true));
    }

    private WorkspaceLayout fullListLayout() {
        int x = 8;
        int y = 44;
        for (Tab entry : Tab.values()) {
            int w = this.tabWidth(entry);
            if (x + w > this.width - 8 && x > 8) { x = 8; y += 22; }
            x += w + 2;
        }
        int listY = y + 24;
        int listWidth = this.width - 16;
        return new WorkspaceLayout(0, 8, listY, listWidth, Math.max(24, this.height - 32 - listY),
                this.height - 28, Math.max(148, Math.min(204, (listWidth - 64) / 2)));
    }

    private int tabWidth(Tab entry) {
        return Math.min(this.width - 16, this.getStringWidth(entry.getName()) + 12);
    }

    private void buildFullListTabs() {
        int x = 8;
        int y = 44;
        for (Tab entry : Tab.values()) {
            int w = this.tabWidth(entry);
            if (x + w > this.width - 8 && x > 8) { x = 8; y += 22; }
            this.createButton(x, y, w, entry);
            x += w + 2;
        }
    }

    @Override
    //#if MC >= 260400
    //$$ protected void drawScreenBackground(GuiContext ctx) {
    //#else
    protected void drawScreenBackground(GuiContext ctx, int mouseX, int mouseY) {
    //#endif
        // A shortcut may contain several keystrokes. Never tear down its editor between them.
        if (this.initialized && this.activeKeybindButton == null
                && this.visibilitySignature != this.currentVisibilitySignature()) this.initGui();
        fillRect(ctx, 0, 0, this.width, this.height, 0xFA1E1E21);
        fillRect(ctx, 0, 0, this.width, 42, 0xFF161618);
        if (this.layout == null) return;
        fillRect(ctx, 0, this.layout.footerY() - 4, this.width, 32, 0xFF161618);
        // MaLiLib draws buttons before drawContents. Keep opaque fills behind them.
        if (!this.fullConfigList) WorkspaceControls.drawSidebar(this, ctx, this.layout, this.page);
    }

    @Override
    //#if MC >= 260400
    //$$ protected void drawTitle(GuiContext ctx) {
    //#else
    protected void drawTitle(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
    //#endif
        int titleWidth = this.fullConfigList || this.layout == null ? this.width - 16 : this.layout.searchX() - 14;
        drawText(ctx, this, fitText(Reference.GUI_TITLE, titleWidth, this::getStringWidth), 8, 9, 0xFFF0EFF2);
        int noticeWidth = this.modSwitchWidget == null ? this.width - 16 : this.width - 176;
        drawText(ctx, this, fitText(I18n.FREE_NOTICE.getName().getString(), noticeWidth, this::getStringWidth),
                8, 27, 0xFFB3B3BA);
    }

    @Override
    //#if MC >= 260400
    //$$ public void drawContents(GuiContext ctx) {
    //#else
    public void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
    //#endif
        if (this.layout != null && !this.fullConfigList) {
            WidgetListConfigOptions list = this.getListWidget();
            boolean searching = list != null && list.getSearchBarWidget() != null && list.getSearchBarWidget().hasFilter();
            boolean bench = this.page == WorkspacePage.WORKBENCH;
            int x = this.layout.listX() + 3;
            int y = this.layout.headingY();
            int end = bench ? this.layout.typeX() : this.layout.right();
            if (bench && WorkspaceMode.PRINT.active()) end -= this.layout.detailsWidth() + 6;
            String heading = bench ? Configs.Core.WORK_MODE_TYPE.getConfigGuiDisplayName() : this.page.title();
            if (!bench && !searching) {
                String mode = WorkspaceMode.multi() ? Configs.Core.WORK_MODE.getOptionListValue().getDisplayName()
                        : Configs.Core.WORK_MODE_TYPE.getOptionListValue().getDisplayName();
                String current = text("current_mode") + "  " + mode;
                int left = end - this.getStringWidth(current);
                if (left > x + this.getStringWidth(heading) + 8) drawText(ctx, this, current, left, y + 1, 0xFFB3B3BA);
            }
            drawText(ctx, this, fitText(searching ? text("search_results") : heading, end - x - 4,
                    this::getStringWidth), x, y + (bench ? 5 : 1), 0xFFF0EFF2);
            if (!bench) {
                drawText(ctx, this, fitText(searching ? text("search_scope") : this.page.description(),
                        end - x - 4, this::getStringWidth), x, y + 13, 0xFFB3B3BA);
            }
        }
        //#if MC >= 260400
        //$$ super.drawContents(ctx);
        //#else
        super.drawContents(ctx, mouseX, mouseY, partialTicks);
        //#endif
    }

    private int currentVisibilitySignature() {
        int signature = Objects.hash(Configs.Core.WORK_SWITCH.getBooleanValue(), Configs.Core.WORK_MODE.getOptionListValue(),
                Configs.Core.WORK_MODE_TYPE.getOptionListValue(),
                Configs.Core.PRINT.getBooleanValue(), Configs.Core.MINE.getBooleanValue(), Configs.Core.FILL.getBooleanValue(),
                Configs.Core.COVER.getBooleanValue(), Configs.Core.FLUID.getBooleanValue(), Configs.Hotkeys.BEDROCK.getBooleanValue());
        if (!this.fullConfigList) signature = signature * 31 + Configs.Core.WORK_SWITCH.getKeybind().getKeys().hashCode();
        for (IConfigBase config : Configs.OPTIONS) signature = signature * 31 + (ConfigMetadata.isVisible(config) ? 1 : 0);
        return signature;
    }

    static void fillRect(GuiContext ctx, int x, int y, int width, int height, int color) {
        //#if MC >= 260400
        //$$ ctx.drawRect(x, y, width, height, color);
        //#else
        RenderUtils.drawRect(ctx, x, y, width, height, color);
        //#endif
    }

    static void drawText(GuiContext ctx, GuiBase screen, String text, int x, int y, int color) {
        //#if MC >= 260400
        //$$ ctx.drawString(text, x, y, color, false);
        //#else
        screen.drawString(ctx, text, x, y, color);
        //#endif
    }

    static String text(String key) {
        return I18n.of("ui." + key).getName().getString();
    }

    static String fitText(String value, int width, ToIntFunction<String> measure) {
        if (measure.applyAsInt(value) <= width) return value;
        String suffix = "…";
        int end = value.length();
        while (end > 0 && measure.applyAsInt(value.substring(0, end) + suffix) > width) {
            end = value.offsetByCodePoints(end, -1);
        }
        return measure.applyAsInt(suffix) <= width ? value.substring(0, end) + suffix : "";
    }

    private int createButton(int x, int y, int width, Tab tab) {
        ButtonGeneric button = new ButtonGeneric(x, y, width, 20, tab.getName(), tab.getComment());
        button.setEnabled(ConfigUi.tab != tab);
        this.addButton(button, new ButtonListener(tab, this));
        return button.getWidth() + 2;
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        ImmutableList.Builder<ConfigOptionWrapper> builder = ImmutableList.builder();
        if (!this.fullConfigList) {
            for (WorkspaceConfigModel.Section section : WorkspaceConfigModel.sections(this.page, this.printingDetails)) {
                // The workbench renders this group's live options as direct buttons above the list.
                if (this.page == WorkspacePage.WORKBENCH && section.key().equals("state")) continue;
                builder.add(new ConfigOptionWrapper(I18n.of("ui.group." + section.key()).getName().getString()));
                section.configs().forEach(config -> builder.add(new ConfigOptionWrapper(config)));
            }
            return builder.build();
        }
        for (IConfigBase config : ConfigUi.tab.getConfigs()) {
            if (ConfigMetadata.isVisible(config)) {
                builder.add(new ConfigOptionWrapper(config));
            }
        }
        return builder.build();
    }

    public enum Tab {
        CORE(I18n.of("category.core")),
        SPECIAL(I18n.of("category.special")),
        PLACEMENT(I18n.of("category.placement")),
        BREAK(I18n.of("category.break")),
        HOTKEYS(I18n.of("category.hotkeys")),
        PRINT(I18n.of("category.print")),
        EXCAVATE(I18n.of("category.mine")),
        FILL(I18n.of("category.fill")),
        COVER(I18n.of("category.cover")),
        FLUID(I18n.of("category.fluid")),
        BEDROCK(I18n.of("category.bedrock")),
        HIGHLIGHT(I18n.of("category.highlight"));

        private final I18n i18n;

        Tab(I18n i18n) {
            this.i18n = i18n;
        }

        public String getName() {
            return i18n.getConfigName().getString();
        }

        public String getComment() {
            return i18n.getConfigDesc().getString();
        }

        public ImmutableList<IConfigBase> getConfigs() {
            return switch (this) {
                case CORE -> Configs.Core.OPTIONS;
                case SPECIAL -> Configs.Special.OPTIONS;
                case PLACEMENT -> Configs.Placement.OPTIONS;
                case BREAK -> Configs.Break.OPTIONS;
                case BEDROCK -> Configs.Bedrock.OPTIONS;
                case HIGHLIGHT -> Configs.Highlight.OPTIONS;
                case PRINT -> Configs.Print.OPTIONS;
                case EXCAVATE -> Configs.Mine.OPTIONS;
                case FILL -> Configs.Fill.OPTIONS;
                case COVER -> Configs.Cover.OPTIONS;
                case FLUID -> Configs.Fluid.OPTIONS;
                case HOTKEYS -> Configs.Hotkeys.OPTIONS;
            };
        }
    }

    public record ButtonListener(Tab tab, ConfigUi parent) implements WorkspaceButton.Action {
        @Override
        public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
            this.parent.selectTab(this.tab);
        }
    }
}
