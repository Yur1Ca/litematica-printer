package me.aleksilassila.litematica.printer.gui;

/** Coordinates are Minecraft GUI pixels, after the user's GUI scale is applied. */
record WorkspaceLayout(int sidebarWidth, int listX, int listY, int listWidth,
                       int listHeight, int footerY, int configWidth) {
    static WorkspaceLayout workspace(int width, int height) {
        return workspace(width, height, true);
    }

    static WorkspaceLayout workspace(int width, int height, boolean workbench) {
        // Height changes the navigation spacing, not the navigation style.
        int sidebar = width >= 400 ? Math.min(112, Math.max(88, width / 5)) : 0;
        int x = sidebar == 0 ? 8 : sidebar + 16;
        int listWidth = Math.max(100, width - x - 8);
        int y = headingY(sidebar) + (workbench ? 22 + 21 * (6 / modeColumns(listWidth)) : 26);
        int footer = height - 28;
        int controlWidth = Math.max(148, Math.min(180, (listWidth - 64) / 2));
        return new WorkspaceLayout(sidebar, x, y, listWidth, Math.max(24, footer - y - 4), footer, controlWidth);
    }

    private static int headingY(int sidebar) {
        return sidebar == 0 ? 64 : 44;
    }

    int headingY() {
        return headingY(this.sidebarWidth);
    }

    private static int modeColumns(int listWidth) {
        return listWidth < 360 ? 3 : 6;
    }

    int modeColumns() {
        return modeColumns(this.listWidth);
    }

    int right() {
        return this.listX + this.listWidth;
    }

    int switchWidth() {
        return Math.min(146, (this.right() + 8) / 4);
    }

    int searchWidth() {
        return Math.min(228, (this.right() + 8) / 3);
    }

    int searchX() {
        return this.right() - this.switchWidth() - 7 - this.searchWidth();
    }

    int typeWidth() {
        return Math.min(82, this.listWidth / 5);
    }

    int typeX() {
        return this.right() - this.typeWidth() * 2 - 2;
    }

    int detailsWidth() {
        return Math.min(116, this.listWidth / 3);
    }

    private int navigationStep() {
        return Math.min(21, (this.footerY - 50) / WorkspacePage.values().length);
    }

    int navigationButtonHeight() {
        return Math.min(19, this.navigationStep());
    }

    int groupGap() {
        return Math.min(19, (this.footerY - 50 - this.navigationStep() * WorkspacePage.values().length) / 2);
    }

    int navigationY(WorkspacePage page) {
        int groups = (page.ordinal() >= WorkspacePage.PRINT.ordinal() ? 1 : 0)
                + (page.ordinal() >= WorkspacePage.COMMON.ordinal() ? 1 : 0);
        return 46 + page.ordinal() * this.navigationStep() + groups * this.groupGap();
    }
}
