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
    static SidePanelLayout.Grid grid() { return SidePanelLayout.grid(gridSize); }
    public static int panelWidth() { return panelHidden ? SidePanelLayout.HANDLE_W : grid().width(); }
    public static int panelHeight() {
        return panelHidden ? SidePanelLayout.HANDLE_H : HEADER_H + visibleRows * SLOT_SIZE + BOTTOM_H;
    }
    public static boolean needsScrollbar() { return getTotalRows() > visibleRows; }

    private static int leftMargin(int sw) {
        return panelHidden ? 0 : Math.min(SidePanelLayout.SIDE_BTN_LEFT_MARGIN, Math.max(0, sw - panelWidth()));
    }

    private static int occupiedHeight() {
        return panelHidden ? panelHeight() : Math.max(panelHeight(), SidePanelLayout.SIDE_BTN_COLUMN_H);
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
    public static boolean anyPanelContains(double mx, double my) {        return SidePanelInputHandler.anyPanelContains(mx, my, panelX, panelY, visibleRows, panelHidden, grid());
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

    public static void savePosition() {        RSIntegrationConfig.RS_SIDE_PANEL_X.set(panelX);
        RSIntegrationConfig.RS_SIDE_PANEL_Y.set(panelY);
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
