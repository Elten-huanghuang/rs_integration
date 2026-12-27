package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.ui.UiRect;


/** 侧栏输入工具：命中测试与滚动条计算。 */
public final class SidePanelInputHandler {

    // 转发命中测试使用的布局常量，供调用方与渲染器统一引用。
    public static final int GRID_W           = SidePanelLayout.GRID_W;
    public static final int HEADER_H         = SidePanelLayout.HEADER_H;
    public static final int SIDE_BTN_SIZE    = SidePanelLayout.SIDE_BTN_SIZE;
    public static final int SIDE_BTN_GAP     = SidePanelLayout.SIDE_BTN_GAP;
    public static final int SIDE_BTN_PITCH   = SIDE_BTN_SIZE + SIDE_BTN_GAP;
    public static final int SIDE_BTN_FLOAT_X = SidePanelLayout.SIDE_BTN_FLOAT_X;
    public static final int SCROLLBAR_X      = SidePanelLayout.SCROLLBAR_X;
    public static final int SLOT_SIZE        = SidePanelLayout.SLOT_SIZE;
    public static final int COLUMNS          = SidePanelLayout.COLUMNS;
    public static final int GRID_ITEM_X      = SidePanelLayout.GRID_ITEM_X;
    public static final int BOTTOM_H         = SidePanelLayout.BOTTOM_H;

    private SidePanelInputHandler() {}

    // ── 命中测试 ──────────────────────────────────────────────

    /** 屏幕坐标是否位于面板交互区域。 */
    public static boolean anyPanelContains(double mx, double my, int x, int y, int rows,
                                           boolean hidden, SidePanelLayout.Grid grid) {
        if (hidden) return UiRect.contains(mx, my, x, y, SidePanelLayout.HANDLE_W, SidePanelLayout.HANDLE_H);
        return UiRect.contains(mx, my, x, y, grid.width(), HEADER_H + Math.max(1, rows) * SLOT_SIZE + BOTTOM_H)
                || sideButtonIndex(mx, my, x, y) >= 0;
    }

    /** 坐标是否位于左侧悬浮按钮列。 */
    public static boolean sideButtonContains(double mx, double my,
                                              int panelX, int panelY) {
        int bx = panelX + SIDE_BTN_FLOAT_X;
        int by = panelY;
        return mx >= bx && mx < bx + SIDE_BTN_SIZE
                && my >= by && my < by + SidePanelLayout.SIDE_BTN_COLUMN_H;
    }

    /** 坐标命中的侧按钮索引（0-4）。按 18×18 实际按钮范围判断，
     *  按钮之间 2 像素间隙不响应点击。 */
    public static int sideButtonIndex(double mx, double my, int panelX, int panelY) {
        int bx = panelX + SIDE_BTN_FLOAT_X;
        int by = panelY;
        if (mx < bx || mx >= bx + SIDE_BTN_SIZE) return -1;
        for (int i = 0; i < 5; i++) {
            int btnY = by + i * SIDE_BTN_PITCH;
            if (my >= btnY && my < btnY + SIDE_BTN_SIZE) return i;
        }
        return -1;
    }

    // ── 滚动条辅助 ────────────────────────────────────────

    /** 将滚动行限制在有效范围。 */
    public static int clampScroll(int scrollRow, int totalRows, int visibleRows) {
        int max = Math.max(0, totalRows - visibleRows);
        if (scrollRow < 0) scrollRow = 0;
        if (scrollRow > max) scrollRow = max;
        return scrollRow;
    }

    /**
     * 将某个侧按钮切换到下一个模式/取值。
     *
     * @return 切换后的新状态 {@link SideButtonResult}
     */
    public static SideButtonResult cycleSideButton(int idx,
                                                    int viewType, boolean sortAsc,
                                                    int sortMode, int searchMode,
                                                    int gridSize, int scrollRow) {
        int newViewType = viewType;
        boolean newSortAsc = sortAsc;
        int newSortMode = sortMode;
        int newSearchMode = searchMode;
        int newGridSize = gridSize;
        int newScrollRow = scrollRow;
        int prevSearchMode = searchMode;
        boolean needsJeiClear = false;
        boolean needsJeiPull = false;

        switch (idx) {
            case 0:
                newViewType = (viewType + 1) % 3;
                newScrollRow = 0;
                break;
            case 1:
                newSortAsc = !sortAsc;
                break;
            case 2:
                newSortMode = (sortMode + 1) % 4;
                break;
            case 3:
                newSearchMode = (searchMode + 1) % 6;
                if (newSearchMode >= 2 && !RecipeBrowserBridge.hasBrowser())
                    newSearchMode = 0;
                if (prevSearchMode < 2 && newSearchMode >= 2)
                    needsJeiPull = true;
                else if (prevSearchMode >= 2 && newSearchMode < 2)
                    needsJeiClear = true;
                break;
            case 4:
                newGridSize = (gridSize + 1) % 4;
                newScrollRow = 0;
                break;
        }

        return new SideButtonResult(newViewType, newSortAsc, newSortMode,
                newSearchMode, newGridSize, newScrollRow, needsJeiPull, needsJeiClear);
    }

    // ── 结果类型 ──────────────────────────────────────────────

    /** {@link #cycleSideButton} 返回的结果。 */
    public static final class SideButtonResult {
        public final int viewType;
        public final boolean sortAsc;
        public final int sortMode;
        public final int searchMode;
        public final int gridSize;
        public final int scrollRow;
        public final boolean needsJeiPull;
        public final boolean needsJeiClear;

        SideButtonResult(int viewType, boolean sortAsc, int sortMode,
                         int searchMode, int gridSize, int scrollRow,
                         boolean needsJeiPull, boolean needsJeiClear) {
            this.viewType = viewType;
            this.sortAsc = sortAsc;
            this.sortMode = sortMode;
            this.searchMode = searchMode;
            this.gridSize = gridSize;
            this.scrollRow = scrollRow;
            this.needsJeiPull = needsJeiPull;
            this.needsJeiClear = needsJeiClear;
        }
    }
}
