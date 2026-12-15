package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

/** 侧栏输入工具：命中测试、键盘字符转换与滚动条计算。 */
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
    public static boolean anyPanelContains(double mx, double my,
                                            int panelX, int panelY,
                                            int visibleRows, boolean panelHidden) {
        int pw = GRID_W;
        int rows = visibleRows > 0 ? visibleRows : 5;
        int ph = HEADER_H + rows * SLOT_SIZE + BOTTOM_H;
        if (mx >= panelX && mx < panelX + pw
                && my >= panelY && my < panelY + ph)
            return true;
        if (mx >= panelX + SIDE_BTN_FLOAT_X && mx < panelX
                && my >= panelY + HEADER_H + 1
                && my < panelY + HEADER_H + 1 + 5 * SIDE_BTN_PITCH)
            return true;
        if (panelHidden && mx >= panelX && mx < panelX + GRID_W
                && my >= panelY && my < panelY + HEADER_H)
            return true;
        return false;
    }

    /** 坐标是否位于左侧悬浮按钮列。 */
    public static boolean sideButtonContains(double mx, double my,
                                              int panelX, int panelY) {
        int bx = panelX + SIDE_BTN_FLOAT_X;
        int by = panelY + HEADER_H + 1;
        return mx >= bx && mx < bx + SIDE_BTN_SIZE
                && my >= by && my < by + 5 * SIDE_BTN_PITCH;
    }

    /** 坐标命中的侧按钮索引（0-4）。按 18×18 实际按钮范围判断，
     *  按钮之间 2 像素间隙不响应点击。 */
    public static int sideButtonIndex(double mx, double my, int panelX, int panelY) {
        int bx = panelX + SIDE_BTN_FLOAT_X;
        int by = panelY + HEADER_H + 1;
        if (mx < bx || mx >= bx + SIDE_BTN_SIZE) return -1;
        for (int i = 0; i < 5; i++) {
            int btnY = by + i * SIDE_BTN_PITCH;
            if (my >= btnY && my < btnY + SIDE_BTN_SIZE) return i;
        }
        return -1;
    }

    /** 坐标是否位于搜索框。 */
    public static boolean searchBarContains(double mx, double my,
                                             int panelX, int panelY) {
        int sx = panelX + 81, sy = panelY + 7;
        return mx >= sx && mx < sx + 82 && my >= sy && my < sy + 9;
    }

    /** 坐标是否位于标题栏（搜索框之外的区域）。 */
    public static boolean headerContains(double mx, double my,
                                          int panelX, int panelY) {
        return mx >= panelX && mx < panelX + GRID_W
                && my >= panelY && my < panelY + HEADER_H;
    }

    // ── 滚动条辅助 ────────────────────────────────────────

    /**
     * 根据鼠标在滚动条轨道内的 Y 坐标计算新的滚动行。
     *
     * @param my            鼠标 Y 坐标（GUI 缩放后）
     * @param panelY        面板顶部 Y
     * @param visibleRows   可见行数
     * @param totalRows     内容总行数
     * @param currentScroll 当前滚动行
     * @return 限幅后的新滚动行
     */
    public static int updateScrollFromMouse(double my, int panelY,
                                             int visibleRows, int totalRows,
                                             int currentScroll) {
        int maxScroll = Math.max(0, totalRows - visibleRows);
        if (maxScroll <= 0) return 0;
        int trackY = panelY + HEADER_H;
        int trackH = visibleRows * SLOT_SIZE;
        double t = (my - trackY) / Math.max(1, trackH);
        t = Mth.clamp(t, 0, 1);
        int scrollRow = (int) Math.round(t * maxScroll);
        return clampScroll(scrollRow, totalRows, visibleRows);
    }

    /** 将滚动行限制在有效范围。 */
    public static int clampScroll(int scrollRow, int totalRows, int visibleRows) {
        int max = Math.max(0, totalRows - visibleRows);
        if (scrollRow < 0) scrollRow = 0;
        if (scrollRow > max) scrollRow = max;
        return scrollRow;
    }

    // ── 键盘辅助 ─────────────────────────────────────────

    /** 将 GLFW 按键与扫描码转换为文本输入字符；不产生字符时返回 null。 */
    public static String glfwKeyToChar(int key, int scanCode) {
        String cn = GLFW.glfwGetKeyName(key, scanCode);
        if (cn != null && cn.length() == 1)
            return Screen.hasShiftDown() ? cn.toUpperCase() : cn;
        if (key >= GLFW.GLFW_KEY_A && key <= GLFW.GLFW_KEY_Z) {
            char c = (char) ('a' + (key - GLFW.GLFW_KEY_A));
            return String.valueOf(Screen.hasShiftDown() ? Character.toUpperCase(c) : c);
        }
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9 && !Screen.hasShiftDown())
            return String.valueOf((char) ('0' + (key - GLFW.GLFW_KEY_0)));
        if (key == GLFW.GLFW_KEY_SPACE) return " ";
        if (key == GLFW.GLFW_KEY_MINUS) return Screen.hasShiftDown() ? "_" : "-";
        if (key == GLFW.GLFW_KEY_PERIOD) return ".";
        if (key == GLFW.GLFW_KEY_SLASH) return Screen.hasShiftDown() ? "?" : "/";
        if (key == GLFW.GLFW_KEY_EQUAL) return Screen.hasShiftDown() ? "+" : "=";
        if (key == GLFW.GLFW_KEY_APOSTROPHE) return Screen.hasShiftDown() ? "\"" : "'";
        if (key == GLFW.GLFW_KEY_COMMA) return Screen.hasShiftDown() ? "<" : ",";
        if (key == GLFW.GLFW_KEY_SEMICOLON) return Screen.hasShiftDown() ? ":" : ";";
        if (key == GLFW.GLFW_KEY_LEFT_BRACKET) return Screen.hasShiftDown() ? "{" : "[";
        if (key == GLFW.GLFW_KEY_RIGHT_BRACKET) return Screen.hasShiftDown() ? "}" : "]";
        if (key == GLFW.GLFW_KEY_BACKSLASH) return Screen.hasShiftDown() ? "|" : "\\";
        if (key == GLFW.GLFW_KEY_GRAVE_ACCENT) return Screen.hasShiftDown() ? "~" : "`";
        return null;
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
