package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;

/**
 * 统一单窗体三栏监控器布局（与计划列表、绑定机器完全同宽同高，切换顶部页签零跳动）：
 * 顶部居中三段导航栏 + 中部（左任务栏 | 中概览与三列材料网格 | 右步骤详情与诊断）+ 统一底栏。
 * 小视口自动折叠右栏并在中栏顶部提供原地切换。
 */
public record MonitorLayout(int width, int height, int railWidth, int materialWidth,
                            int cellWidth, int rows, int detailsWidth,
                            int overviewHeight, int colHeaderHeight, boolean moon) {
    public MonitorLayout(int width, int height, int railWidth, int materialWidth,
                         int cellWidth, int rows, int detailsWidth, int overviewHeight, int colHeaderHeight) {
        this(width, height, railWidth, materialWidth, cellWidth, rows, detailsWidth, overviewHeight, colHeaderHeight, false);
    }

    public static final int COLUMNS = 3;
    public static final int FOOTER_HEIGHT = ControlCenterChrome.FOOTER_HEIGHT;
    public static final int PAD_X = 10;
    public static final int PAD_TOP = 6;
    public static final int PAD_BOTTOM = 6;
    public static final int COL_GAP = 6;
    public static final int OVERVIEW_GAP = 4;
    public static final int WELL_PAD = 4;
    public static final int CELL_GAP = 1;
    public static final int BAR_GAP = ScrollBarStyle.CONTENT_GAP;
    public static final int GRID_BAR_WIDTH = ScrollBarStyle.WIDTH;
    private static final int MIN_CELL_HEIGHT = 21;
    private static final int MAX_CELL_HEIGHT = 35;
    private static final int PREFERRED_CELL_HEIGHT = 29;
    private static final int THREE_COLUMN_PANEL_WIDTH = 460;

    private static final int MOON_COLUMN_GAP = 16;
    private static final int MOON_CELL_GAP = 5;
    private static final int MOON_SCROLL_WIDTH = 5;

    /** 监控中心使用逻辑像素，外部 RS 容器沿用原版槽位坐标。 */
    public static MonitorLayout forCenter(int width, int height) {
        int inner = width - PAD_X * 2;
        int rail = Math.max(96, Math.min(182, inner / 5 - 4));
        int details = width < 595 ? 0 : Math.max(165, Math.min(245, inner / 4 - 6));
        int space = inner - rail - details - MOON_COLUMN_GAP * (details > 0 ? 2 : 1);
        int chrome = WELL_PAD * 2 + (COLUMNS - 1) * MOON_CELL_GAP + BAR_GAP + MOON_SCROLL_WIDTH;
        int cell = (space - chrome) / COLUMNS;
        int material = chrome + cell * COLUMNS;
        if (details > 0) details += space - material;
        int body = height - ControlCenterChrome.headerHeight(width) - FOOTER_HEIGHT - PAD_TOP - PAD_BOTTOM;
        int heading = details == 0 ? 25 : 22;
        int overview = Math.max(56, Math.min(96, body / 4));
        if (details == 0) overview = Math.min(overview, Math.max(56, body - 148 - heading - OVERVIEW_GAP));
        int grid = body - overview - OVERVIEW_GAP - heading - WELL_PAD * 2;
        int rows = Math.max(1, (grid + MOON_CELL_GAP) / (body < 260 ? 38 : 45));
        return new MonitorLayout(width, height, rail, material, cell, rows, details, overview, heading, true);
    }

    /** Keep room for RS side buttons even when the JEI margins are collapsed. */
    public static MonitorLayout forNativeMonitor(int width, int height, boolean expanded) {
        int available = width - 2 * ControlCenterChrome.NATIVE_SIDE_SPACE;
        if (available >= 510 && height >= 340) {
            int inset = Math.min(96, Math.max(48, width / 10));
            int panelWidth = expanded ? available : Math.min(1180, Math.max(510, width - 2 * inset));
            return forCenter(panelWidth, expanded ? height - 8 : Math.min(680, height - 24));
        }
        MonitorLayout compact = forViewport(width, height);
        if (compact.width() < 480 && width >= 400) {
            return forViewport(Math.max(compact.width() + 42, width - 70), height, false);
        }
        return compact;
    }

    public static MonitorLayout forViewport(int viewportWidth, int viewportHeight) {
        // 与计划列表、绑定机器共享完全一致的主窗体尺寸，保证顶部三段页签切换时不缩放、不跳位
        return forPanelWidth(ControlCenterChrome.panelWidth(viewportWidth), viewportHeight);
    }

    public static MonitorLayout forViewport(int viewportWidth, int viewportHeight, boolean jeiLoaded) {
        return forPanelWidth(ControlCenterChrome.panelWidth(viewportWidth, jeiLoaded), viewportHeight);
    }

    private static MonitorLayout forPanelWidth(int panelW, int viewportHeight) {
        int panelH = ControlCenterChrome.panelHeight(viewportHeight);
        int innerW = Math.max(180, panelW - PAD_X * 2);
        int gridChromeW = WELL_PAD * 2 + (COLUMNS - 1) * CELL_GAP + BAR_GAP + GRID_BAR_WIDTH;

        int railWidth;
        int materialWidth;
        int cellWidth;
        int detailsWidth;

        if (panelW >= THREE_COLUMN_PANEL_WIDTH) {
            int colsW = innerW - COL_GAP * 2;
            railWidth = Math.max(80, Math.min(102, colsW * 18 / 100));
            int targetDetails = Math.max(142, Math.min(166, colsW * 29 / 100));
            int materialBudget = colsW - railWidth - targetDetails;
            cellWidth = (materialBudget - gridChromeW) / COLUMNS;
            materialWidth = gridChromeW + COLUMNS * cellWidth;
            detailsWidth = colsW - railWidth - materialWidth;
        } else {
            detailsWidth = 0;
            int colsW = innerW - COL_GAP;
            int targetRail = Math.max(64, Math.min(124, colsW * 24 / 100));
            railWidth = Math.min(targetRail, colsW - gridChromeW - COLUMNS * 44);
            materialWidth = colsW - railWidth;
            cellWidth = (materialWidth - gridChromeW) / COLUMNS;
        }

        int bodyH = panelH - ControlCenterChrome.headerHeight(panelW) - FOOTER_HEIGHT - PAD_TOP - PAD_BOTTOM;
        int overviewHeight = 32;
        int colHeaderHeight = 13;
        int gridHeight = bodyH - overviewHeight - OVERVIEW_GAP - colHeaderHeight - WELL_PAD * 2;
        int heightWithGap = gridHeight + CELL_GAP;
        int maxRowPitch = Math.min(MAX_CELL_HEIGHT, cellWidth * 2 / 3) + CELL_GAP;
        int compactRows = Math.min(3, heightWithGap / (MIN_CELL_HEIGHT + CELL_GAP));
        int preferredRows = heightWithGap / (PREFERRED_CELL_HEIGHT + CELL_GAP);
        int rowsToFit = (heightWithGap + maxRowPitch - 1) / maxRowPitch;
        int rows = Math.max(rowsToFit, Math.max(compactRows, preferredRows));

        return new MonitorLayout(panelW, panelH, railWidth, materialWidth, cellWidth, rows,
                detailsWidth, overviewHeight, colHeaderHeight);
    }

    public int mainLeft(int viewportWidth) {
        return (viewportWidth - width) / 2;
    }

    public int mainTop(int viewportHeight) {
        return (viewportHeight - height) / 2;
    }

    public int nativeSideButtonX(int viewportWidth) {
        return mainLeft(viewportWidth) + width + ControlCenterChrome.NATIVE_SIDE_BUTTON_GAP;
    }

    public int headerHeight() { return ControlCenterChrome.headerHeight(width); }
    public int bodyTop() { return headerHeight() + PAD_TOP; }
    public int bodyHeight() { return height - headerHeight() - FOOTER_HEIGHT - PAD_TOP - PAD_BOTTOM; }
    public int footerTop() { return height - FOOTER_HEIGHT; }
    public int footerY() { return footerTop() + (FOOTER_HEIGHT - 20) / 2; }

    // ── 左栏：运行任务列表（窗体内部坐标） ──────────────────────────────────
    public int railX() { return PAD_X; }
    public int railY() { return bodyTop(); }
    public int railHeight() { return bodyHeight(); }

    // ── 中栏：选中任务概览条 + 三列材料网格 ─────────────────────────────────
    private int columnGap() { return moon ? MOON_COLUMN_GAP : COL_GAP; }
    private int cellGap() { return moon ? MOON_CELL_GAP : CELL_GAP; }
    public int scrollbarWidth() { return moon ? MOON_SCROLL_WIDTH : GRID_BAR_WIDTH; }
    public int centerX() { return PAD_X + railWidth + columnGap(); }
    public int overviewX() { return centerX(); }
    public int overviewY() { return bodyTop(); }
    public int overviewWidth() { return materialWidth; }

    public int gridHeaderY() { return bodyTop() + overviewHeight + OVERVIEW_GAP; }
    public int gridWellX() { return centerX(); }
    public int gridWellY() { return gridHeaderY() + colHeaderHeight; }
    public int gridWellWidth() { return materialWidth; }
    public int gridWellHeight() { return bodyHeight() - overviewHeight - OVERVIEW_GAP - colHeaderHeight; }

    public int gridX() { return gridWellX() + WELL_PAD; }
    public int gridY() { return gridWellY() + WELL_PAD; }
    public int gridWidth() { return COLUMNS * cellWidth + (COLUMNS - 1) * cellGap(); }
    public int gridRight() { return gridX() + gridWidth(); }
    public int gridHeight() { return gridWellHeight() - WELL_PAD * 2; }
    public int gridScrollbarX() { return gridWellX() + gridWellWidth() - WELL_PAD - scrollbarWidth(); }
    public int gridScrollbarHeight() { return gridHeight(); }

    public boolean overGrid(double localX, double localY) {
        return localX >= gridWellX() && localX < gridWellX() + gridWellWidth()
                && localY >= gridWellY() && localY < gridWellY() + gridWellHeight();
    }

    public int cellX(int index) { return gridX() + (index % COLUMNS) * (cellWidth + cellGap()); }
    public int cellY(int index) { return gridY() + rowOffset(index / COLUMNS); }
    public int cellHeight(int index) {
        int row = index / COLUMNS;
        return rowOffset(row + 1) - rowOffset(row) - cellGap();
    }

    private int rowOffset(int row) {
        return row * (gridHeight() + cellGap()) / rows;
    }

    public static int materialRows(int count) { return (count + COLUMNS - 1) / COLUMNS; }
    public int maxGridOffset(int count) { return Math.max(0, materialRows(count) - rows); }

    // ── 右栏：步骤详情与诊断（宽视口独立右栏，窄视口复用中栏） ──────────────
    public int detailsX() { return detailsWidth > 0 ? centerX() + materialWidth + columnGap() : centerX(); }
    public int detailsY() { return moon && detailsWidth == 0 ? gridWellY() : bodyTop(); }
    public int detailsPanelWidth() { return detailsWidth > 0 ? detailsWidth : materialWidth; }
    public int detailsHeight() { return bodyTop() + bodyHeight() - detailsY(); }
}
