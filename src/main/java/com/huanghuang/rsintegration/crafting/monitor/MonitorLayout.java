package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;

/**
 * 统一单窗体三栏监控器布局（与计划列表、绑定机器完全同宽同高，切换顶部页签零跳动）：
 * 顶部居中三段导航栏 + 中部（左任务栏 | 中概览与 3×5 材料网格 | 右步骤详情与诊断）+ 统一底栏。
 * 小视口自动折叠右栏并在中栏顶部提供原地切换。
 */
public record MonitorLayout(int width, int height, int railWidth, int materialWidth,
                            int cellWidth, int cellHeight, int detailsWidth,
                            int overviewHeight, int colHeaderHeight) {
    public static final int COLUMNS = 3;
    public static final int ROWS = 5;
    public static final int HEADER_HEIGHT = ControlCenterChrome.HEADER_HEIGHT;
    public static final int FOOTER_HEIGHT = ControlCenterChrome.FOOTER_HEIGHT;
    public static final int PAD_X = 10;
    public static final int PAD_TOP = 6;
    public static final int PAD_BOTTOM = 6;
    public static final int COL_GAP = 6;
    public static final int OVERVIEW_GAP = 4;
    public static final int WELL_PAD = 4;
    public static final int CELL_GAP = 3;
    public static final int BAR_GAP = 3;
    public static final int GRID_BAR_WIDTH = 8;

    public static MonitorLayout forViewport(int viewportWidth, int viewportHeight) {
        // 与计划列表、绑定机器共享完全一致的主窗体尺寸，保证顶部三段页签切换时不缩放、不跳位
        int panelW = ControlCenterChrome.panelWidth(viewportWidth);
        int panelH = ControlCenterChrome.panelHeight(viewportHeight);
        int innerW = Math.max(180, panelW - PAD_X * 2);
        int gridChromeW = WELL_PAD * 2 + (COLUMNS - 1) * CELL_GAP + BAR_GAP + GRID_BAR_WIDTH;

        int railWidth;
        int materialWidth;
        int cellWidth;
        int detailsWidth;

        if (viewportWidth >= 576) {
            int colsW = innerW - COL_GAP * 2;
            railWidth = Math.max(84, Math.min(114, colsW * 20 / 100));
            int targetDetails = Math.max(142, Math.min(174, colsW * 31 / 100));
            int materialBudget = colsW - railWidth - targetDetails;
            cellWidth = Math.max(48, (materialBudget - gridChromeW) / COLUMNS);
            materialWidth = gridChromeW + COLUMNS * cellWidth;
            detailsWidth = colsW - railWidth - materialWidth;
        } else {
            detailsWidth = 0;
            int colsW = innerW - COL_GAP;
            int targetRail = Math.max(64, Math.min(124, colsW * 24 / 100));
            int materialBudget = colsW - targetRail;
            cellWidth = Math.max(44, (materialBudget - gridChromeW) / COLUMNS);
            materialWidth = gridChromeW + COLUMNS * cellWidth;
            railWidth = colsW - materialWidth;
        }

        int bodyH = Math.max(100, panelH - HEADER_HEIGHT - FOOTER_HEIGHT - PAD_TOP - PAD_BOTTOM);
        int overviewHeight = bodyH >= 280 ? 36 : bodyH >= 220 ? 32 : bodyH >= 165 ? 28 : 22;
        int colHeaderHeight = bodyH >= 190 ? 13 : 11;
        int gridWellH = Math.max(80, bodyH - overviewHeight - OVERVIEW_GAP - colHeaderHeight);
        int gridInnerH = Math.max(70, gridWellH - WELL_PAD * 2);
        int cellHeight = Math.max(14, (gridInnerH - (ROWS - 1) * CELL_GAP) / ROWS);

        return new MonitorLayout(panelW, panelH, railWidth, materialWidth, cellWidth, cellHeight,
                detailsWidth, overviewHeight, colHeaderHeight);
    }

    public int mainLeft(int viewportWidth) {
        return (viewportWidth - width) / 2;
    }

    public int mainTop(int viewportHeight) {
        return (viewportHeight - height) / 2;
    }

    public int bodyTop() { return HEADER_HEIGHT + PAD_TOP; }
    public int bodyHeight() { return height - HEADER_HEIGHT - FOOTER_HEIGHT - PAD_TOP - PAD_BOTTOM; }
    public int footerTop() { return height - FOOTER_HEIGHT; }
    public int footerY() { return footerTop() + (FOOTER_HEIGHT - 20) / 2; }

    // ── 左栏：运行任务列表（窗体内部坐标） ──────────────────────────────────
    public int railX() { return PAD_X; }
    public int railY() { return bodyTop(); }
    public int railHeight() { return bodyHeight(); }

    // ── 中栏：选中任务概览条 + 3×5 材料网格 ─────────────────────────────────
    public int centerX() { return PAD_X + railWidth + COL_GAP; }
    public int overviewX() { return centerX(); }
    public int overviewY() { return bodyTop(); }
    public int overviewWidth() { return materialWidth; }

    public int gridHeaderY() { return bodyTop() + overviewHeight + OVERVIEW_GAP; }
    public int gridWellX() { return centerX(); }
    public int gridWellY() { return gridHeaderY() + colHeaderHeight; }
    public int gridWellWidth() { return materialWidth; }
    public int gridWellHeight() { return bodyHeight() - overviewHeight - OVERVIEW_GAP - colHeaderHeight; }

    public int gridX() { return gridWellX() + WELL_PAD; }
    public int gridY() { return gridWellY() + Math.max(WELL_PAD, (gridWellHeight() - gridHeight()) / 2); }
    public int gridWidth() { return COLUMNS * cellWidth + (COLUMNS - 1) * CELL_GAP; }
    public int gridRight() { return gridX() + gridWidth(); }
    public int gridHeight() { return ROWS * cellHeight + (ROWS - 1) * CELL_GAP; }
    public int gridScrollbarX() { return gridRight() + BAR_GAP; }

    public int cellX(int index) { return gridX() + (index % COLUMNS) * (cellWidth + CELL_GAP); }
    public int cellY(int index) { return gridY() + (index / COLUMNS) * (cellHeight + CELL_GAP); }
    public int maxGridOffset(int count) { return Math.max(0, (count + COLUMNS - 1) / COLUMNS - ROWS); }

    // ── 右栏：步骤详情与诊断（宽视口独立右栏，窄视口复用中栏） ──────────────
    public int detailsX() { return detailsWidth > 0 ? centerX() + materialWidth + COL_GAP : centerX(); }
    public int detailsY() { return bodyTop(); }
    public int detailsPanelWidth() { return detailsWidth > 0 ? detailsWidth : materialWidth; }
    public int detailsHeight() { return bodyHeight(); }
}
