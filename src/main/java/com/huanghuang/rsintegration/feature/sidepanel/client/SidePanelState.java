package com.huanghuang.rsintegration.feature.sidepanel.client;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.Screen;
import com.huanghuang.rsintegration.feature.sidepanel.model.DisplayListManager;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 侧边栏客户端共享可变状态与布局计算，供 Search/Mouse/Tick/Sync/Client 单向依赖。 */
@OnlyIn(Dist.CLIENT)
public final class SidePanelState {
    public static final int SLOT_SIZE        = SidePanelLayout.SLOT_SIZE;    public static final int COLUMNS          = SidePanelLayout.COLUMNS;    public static final int GRID_W           = SidePanelLayout.GRID_W;    public static final int HEADER_H         = SidePanelLayout.HEADER_H;    public static final int BOTTOM_H         = SidePanelLayout.BOTTOM_H;    public static final int GRID_ITEM_X      = SidePanelLayout.GRID_ITEM_X;    public static final int SCROLLBAR_X      = SidePanelLayout.SCROLLBAR_X;
    public static final Set<String> RS_SCREEN_CLASSES = Set.of(            "com.refinedmods.refinedstorage.screen.grid.GridScreen",
            "com.refinedmods.refinedstorage.screen.CraftingMonitorScreen",
            "com.refinedmods.refinedstorage.screen.ControllerScreen"
    );

    public static boolean panelVisible;    public static boolean panelHidden = true;    public static boolean panelScreenBound;    public static int panelX = 100, panelY = 100;    public static int viewType;    public static int sortMode;    public static boolean sortAsc = true;    public static int gridSize = 3;    public static int visibleRows = 5;    public static int scrollRow;    public static int tickCounter;    public static int hoveredSideButton = -1;    public static int hoveredSlotIndex = -1;    public static int lastMouseX, lastMouseY;    public static KeyMapping KEY_TOGGLE_PANEL;    public static boolean prefsLoaded;
    public static String searchText = "";    public static int searchMode;    public static String lastJeiFilterText = "";
    public static final PanelDataModel dataModel = new PanelDataModel();    public static final DisplayListManager display = new DisplayListManager();
    public static boolean movingPanel;    public static int moveStartMouseX, moveStartMouseY;    public static int moveStartPanelX, moveStartPanelY;    public static boolean scrolling;    public static boolean gridDragging;    public static int gridDragButton = -1;    public static boolean isShifting;    public static final Set<UUID> gridDragKeys = new LinkedHashSet<>();    public static boolean gridDragCrossedSlots;
    static boolean panelMoved;
    static long gridDragGeneration;
    private static int capturedButtons;
    static final SidePanelDock dock = new SidePanelDock();
    private static final UiScroll dragScroll = new UiScroll();
    static void captureButton(int button) {
        if (button >= 0 && button < Integer.SIZE) capturedButtons |= 1 << button;
    }
    static boolean ownsButton(int button) {
        return button >= 0 && button < Integer.SIZE && (capturedButtons & (1 << button)) != 0;
    }
    static boolean releaseButton(int button) {
        if (!ownsButton(button)) return false;
        capturedButtons &= ~(1 << button);
        return true;
    }

    static boolean isHost(Screen screen) {
        return screen instanceof AbstractContainerScreen<?>
                && !SidePanelState.RS_SCREEN_CLASSES.contains(screen.getClass().getName());
    }

    private SidePanelState() {}

    public static List<PanelStack> displayList() {        return display.project(dataModel, searchText, viewType, sortMode, sortAsc, canSort());
    }

    public static boolean canSort() { return !gridDragging; }
    public static String keyOf(ItemStack stack) { return PanelStack.searchKeyOf(stack); }
    private static int layoutWidth = -1, layoutHeight, layoutSize, layoutRows, preferredX, preferredY;
    private static UiRect layoutHost = UiRect.EMPTY;
    private static boolean hasPreference, layoutHidden, autoFolded, noSpace;
    private static int columnLimit = COLUMNS;

    static SidePanelLayout.Grid grid() {
        return SidePanelLayout.columns(Math.min(columnLimit, SidePanelLayout.grid(gridSize).columns()));
    }
    public static boolean isFolded() { return panelHidden || autoFolded; }
    static boolean hasRoom() { return !noSpace; }

    static void resetLayout() {
        layoutWidth = -1;
        hasPreference = false;
        columnLimit = COLUMNS;
        autoFolded = noSpace = false;
    }

    static void layoutFor(AbstractContainerScreen<?> host, int sw, int sh) {
        if (movingPanel) return;
        int x = host.getGuiLeft(), y = host.getGuiTop(), w = host.getXSize(), h = host.getYSize();
        if (sw == layoutWidth && sh == layoutHeight && gridSize == layoutSize && visibleRows == layoutRows
                && panelHidden == layoutHidden && layoutHost.x() == x && layoutHost.y() == y
                && layoutHost.w() == w && layoutHost.h() == h) return;
        if (!hasPreference) { preferredX = panelX; preferredY = panelY; hasPreference = true; }
        layoutWidth = sw; layoutHeight = sh; layoutSize = gridSize; layoutRows = visibleRows; layoutHidden = panelHidden;
        layoutHost = new UiRect(x, y, w, h);
        autoFolded = noSpace = false;
        UiRect pos = UiRect.EMPTY;
        if (!panelHidden) {
            for (columnLimit = SidePanelLayout.grid(gridSize).columns(); columnLimit >= 1; columnLimit--) {
                int margin = leftMargin(sw);
                pos = SidePanelDock.beside(preferredX - margin, preferredY, panelWidth() + margin,
                        occupiedHeight(), sw, sh, layoutHost, columnLimit < SidePanelLayout.grid(gridSize).columns());
                if (!pos.isEmpty()) break;
            }
            if (pos.isEmpty()) { columnLimit = COLUMNS; autoFolded = true; }
        }
        if (isFolded()) pos = SidePanelDock.beside(preferredX, preferredY, panelWidth(), panelHeight(), sw, sh, layoutHost, autoFolded);
        // 若宿主覆盖整个屏幕，连折叠条都无处可放，则本界面让出输入；换界面即恢复。
        noSpace = pos.isEmpty();
        if (!noSpace) { panelX = pos.x() + leftMargin(sw); panelY = pos.y(); }
    }

    public static List<Rect2i> exclusionAreas(Screen screen) {
        if (!panelVisible || noSpace || !isHost(screen)) return List.of();
        Rect2i body = new Rect2i(panelX, panelY, panelWidth(), panelHeight());
        return isFolded() ? List.of(body) : List.of(body, new Rect2i(panelX + SidePanelLayout.SIDE_BTN_FLOAT_X,
                panelY, SidePanelLayout.SIDE_BTN_SIZE, SidePanelLayout.SIDE_BTN_COLUMN_H));
    }
    static boolean showsUnfilteredPreview() {
        return panelVisible && !isFolded() && !dataModel.networkAvailable() && viewType == 0 && searchText.isBlank();
    }

    public static int panelWidth() { return isFolded() ? SidePanelLayout.HANDLE_W : grid().width(); }
    public static int panelHeight() {
        return isFolded() ? SidePanelLayout.HANDLE_H : HEADER_H + visibleRows * SLOT_SIZE + BOTTOM_H;
    }
    public static boolean needsScrollbar() { return getTotalRows() > visibleRows; }

    private static int leftMargin(int sw) {
        return isFolded() ? 0 : Math.min(SidePanelLayout.SIDE_BTN_LEFT_MARGIN, Math.max(0, sw - panelWidth()));
    }

    private static int occupiedHeight() {
        return isFolded() ? panelHeight() : Math.max(panelHeight(), SidePanelLayout.SIDE_BTN_COLUMN_H);
    }

    public static void clampPanelToScreen(int sw, int sh) {
        int margin = leftMargin(sw);
        panelX = Mth.clamp(panelX, margin, Math.max(margin, sw - panelWidth()));
        panelY = Mth.clamp(panelY, 0, Math.max(0, sh - occupiedHeight()));
    }

    static void dragPanelTo(int x, int y, int sw, int sh, UiRect host) {
        int margin = leftMargin(sw);
        UiRect placed = dock.place(x - margin, y, panelWidth() + margin, occupiedHeight(), sw, sh, host);
        panelX = placed.x() + margin;
        panelY = placed.y();
    }

    /** 清理只在当前鼠标手势内有效的状态，避免切屏或关闭面板后排序/拖动卡住。 */
    public static void resetPointerState() {
        dock.reset();
        capturedButtons = 0;
        dragScroll.endDrag();
        movingPanel = panelMoved = scrolling = false;
        cancelGridDrag();
        hoveredSlotIndex = hoveredSideButton = -1;
    }

    static void cancelGridDrag() {
        gridDragging = false;
        gridDragGeneration = 0;
        gridDragButton = -1;
        gridDragKeys.clear();
        gridDragCrossedSlots = false;
    }
    public static boolean anyPanelContains(double mx, double my) {        return !noSpace && SidePanelInputHandler.anyPanelContains(mx, my, panelX, panelY, visibleRows, isFolded(), grid());
    }
    public static boolean sideButtonContains(double mx, double my) {        return SidePanelInputHandler.sideButtonContains(mx, my, panelX, panelY);
    }
    public static boolean searchBarContains(double mx, double my) {        return grid().search(panelX, panelY).contains(mx, my);
    }
    public static boolean headerContains(double mx, double my) {        return UiRect.contains(mx, my, panelX, panelY, panelWidth(), SidePanelLayout.TITLE_H);
    }

    public static int gridSizeToRows(int screenH) {
        int requested = switch (gridSize) {
            case 0 -> {
                int spaceRows = Math.max(2, (screenH - panelY - HEADER_H - BOTTOM_H) / SLOT_SIZE);
                yield Math.min(spaceRows, Math.max(2, getTotalRows()));
            }
            case 1 -> 2;
            case 2 -> 5;
            default -> 8;
        };
        return Math.min(requested, Math.max(1, (screenH - HEADER_H - BOTTOM_H) / SLOT_SIZE));
    }

    static void settleDrop(AbstractContainerScreen<?> host, int sw, int sh) {
        preferredX = panelX; preferredY = panelY; hasPreference = true;
        layoutWidth = -1;
        layoutFor(host, sw, sh);
    }

    public static void savePosition() {
        preferredX = panelX; preferredY = panelY; hasPreference = true;
        RSIntegrationConfig.RS_SIDE_PANEL_X.set(panelX);
        RSIntegrationConfig.RS_SIDE_PANEL_Y.set(panelY);
    }

    static void saveFold() {
        RSIntegrationConfig.RS_SIDE_PANEL_HIDDEN.set(panelHidden);
    }

    public static void showJeiForHoveredItem(boolean usage) {        var displayList = displayList();
        if (hoveredSlotIndex < 0 || hoveredSlotIndex >= displayList.size()) return;
        SidePanelJeiBridge.showJeiForItem(usage, displayList.get(hoveredSlotIndex).getStack());
    }

    private static Path panelPrefsPath() {
        return FMLPaths.CONFIGDIR.get().resolve("rs_integration").resolve("side_panel.json");
    }

    public static void loadPanelPreferences() {        if (prefsLoaded) return;
        prefsLoaded = true;
        // 第一次真正启用时再读位置和偏好；禁用启动不访问磁盘或未加载的配置。
        panelX = RSIntegrationConfig.RS_SIDE_PANEL_X.get();
        panelY = RSIntegrationConfig.RS_SIDE_PANEL_Y.get();
        panelHidden = RSIntegrationConfig.RS_SIDE_PANEL_HIDDEN.get();
        hasPreference = false;
        resetLayout();
        var data = SidePanelPreferences.load(panelPrefsPath());
        sortMode   = data.sortMode;
        sortAsc    = data.sortAsc;
        searchMode = data.searchMode;
        gridSize   = data.gridSize;
        viewType   = data.viewType;
    }

    public static void savePanelPreferences() {        if (!prefsLoaded) return;
        SidePanelPreferences.save(panelPrefsPath(),
                new SidePanelPreferences.Data(sortMode, sortAsc, searchMode, gridSize, viewType));
    }

    static void beginScroll(UiRect track, double mx, double my) {
        dragScroll.setExtent(getTotalRows(), visibleRows);
        dragScroll.setOffset(scrollRow);
        scrolling = dragScroll.beginDrag(track, SidePanelLayout.SCROLL_THUMB_H, mx, my);
        if (scrolling) scrollRow = dragScroll.offset();
    }

    static void updateScrollFromMouse(double my) {
        dragScroll.setExtent(getTotalRows(), visibleRows);
        scrolling = dragScroll.drag(my);
        if (scrolling) scrollRow = dragScroll.offset();
    }

    static void endScroll() {
        dragScroll.endDrag();
        scrolling = false;
    }

    public static void clampScroll() {        scrollRow = SidePanelInputHandler.clampScroll(scrollRow, getTotalRows(), visibleRows);
    }

    public static int getTotalRows() {        return (int) Math.ceil(displayList().size() / (double) grid().columns());
    }
}
