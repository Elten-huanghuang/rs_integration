package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.model.DisplayListManager;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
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
    private SidePanelState() {}

    public static List<PanelStack> displayList() {        return display.project(dataModel, searchText, viewType, sortMode, sortAsc, canSort());
    }

    public static boolean canSort() { return !gridDragging; }
    public static String keyOf(ItemStack stack) { return PanelStack.searchKeyOf(stack); }
    public static int panelWidth() { return GRID_W; }    public static int panelHeight() { return HEADER_H + visibleRows * SLOT_SIZE + BOTTOM_H; }    public static boolean needsScrollbar() { return getTotalRows() > visibleRows; }

    /** 保证面板及其左侧悬浮按钮列都留在当前屏幕内。 */
    public static void clampPanelToScreen(int screenW, int screenH) {
        int minX = SidePanelLayout.SIDE_BTN_LEFT_MARGIN;
        int maxX = screenW - panelWidth();
        if (maxX < minX) minX = Math.max(0, maxX);
        panelX = Mth.clamp(panelX, minX, Math.max(minX, maxX));
        int reservedH = Math.max(panelHeight(), SidePanelLayout.SIDE_BTN_COLUMN_H);
        panelY = Mth.clamp(panelY, 0, Math.max(0, screenH - reservedH));
    }

    /** 清理只在当前鼠标手势内有效的状态，避免切屏或关闭面板后排序/拖动卡住。 */
    public static void resetPointerState() {
        movingPanel = false;
        scrolling = false;
        gridDragging = false;
        gridDragButton = -1;
        gridDragKeys.clear();
        gridDragCrossedSlots = false;
        hoveredSideButton = -1;
        hoveredSlotIndex = -1;
    }
    public static boolean anyPanelContains(double mx, double my) {        return SidePanelInputHandler.anyPanelContains(mx, my, panelX, panelY, visibleRows, panelHidden);
    }
    public static boolean sideButtonContains(double mx, double my) {        return SidePanelInputHandler.sideButtonContains(mx, my, panelX, panelY);
    }
    public static boolean searchBarContains(double mx, double my) {        return SidePanelInputHandler.searchBarContains(mx, my, panelX, panelY);
    }
    public static boolean headerContains(double mx, double my) {        return SidePanelInputHandler.headerContains(mx, my, panelX, panelY);
    }

    public static int gridSizeToRows(int screenH) {        return switch (gridSize) {
            case 0 -> {
                int spaceRows = Math.max(2, (screenH - panelY - HEADER_H - BOTTOM_H) / SLOT_SIZE);
                yield Math.min(spaceRows, Math.max(2, getTotalRows()));
            }
            case 1 -> 3;
            case 2 -> 5;
            default -> 8;
        };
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

    public static void updateScrollFromMouse(double my) {        scrollRow = SidePanelInputHandler.updateScrollFromMouse(my, panelY,
                visibleRows, getTotalRows(), scrollRow);
    }

    public static void clampScroll() {        scrollRow = SidePanelInputHandler.clampScroll(scrollRow, getTotalRows(), visibleRows);
    }

    public static int getTotalRows() {        return (int) Math.ceil(displayList().size() / (double) COLUMNS);
    }
}
