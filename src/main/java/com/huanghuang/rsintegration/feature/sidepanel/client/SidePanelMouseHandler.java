package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 侧栏鼠标事件处理，所有方法直接操作共享的 {@link SidePanelState} 字段。 */
public final class SidePanelMouseHandler {
    private SidePanelMouseHandler() {}

    @SuppressWarnings("resource")
    public static void onScreenMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        var mc = Minecraft.getInstance();
        if (!SidePanelState.panelVisible || mc.player == null) return;
        if (mc.screen != null && SidePanelState.RS_SCREEN_CLASSES.contains(mc.screen.getClass().getName())) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        int btn = event.getButton();

        if (SidePanelState.panelHidden) {
            UiRect collapsed = new UiRect(SidePanelState.panelX, SidePanelState.panelY,
                    SidePanelState.GRID_W, SidePanelLayout.TITLE_H);
            if (collapsed.contains(mx, my)) {
                if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) beginPanelMove(mx, my);
                else if (btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT) expandPanel();
                event.setCanceled(true);
            }
            return;
        }

        if (!SidePanelState.anyPanelContains(mx, my)) return;
        event.setCanceled(true);

        // 搜索框
        if (SidePanelState.searchBarContains(mx, my)) {
            if (!SearchController.searchFocused) SearchController.searchChangedSinceBlur = false;
            SearchController.searchFocused = true;
            if (btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                SearchController.searchWidget.setValue("");
                SidePanelState.searchText = "";
            } else {
                SearchController.searchWidget.mouseClicked(mx, my, btn);
            }
            return;
        }

        for (int i = 0; i < 3; i++) {
            if (SidePanelLayout.filter(SidePanelState.panelX, SidePanelState.panelY, i).contains(mx, my)) {
                if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.viewType != i) {
                    SidePanelState.viewType = i;
                    SidePanelState.scrollRow = 0;
                    SidePanelState.savePanelPreferences();
                }
                SearchController.onSearchBlur();
                return;
            }
        }

        // 折叠按钮
        UiRect fold = new UiRect(SidePanelState.panelX + SidePanelState.panelWidth() - 16,
                SidePanelState.panelY + 2, 14, 14);
        if (fold.contains(mx, my)) {
            SidePanelState.panelHidden = true;
            SidePanelState.savePosition();
            SearchController.onSearchBlur();
            RSSidePanelRequestPacket.sendCloseRequest();
            return;
        }

        // 标题栏拖动
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.headerContains(mx, my)) {
            beginPanelMove(mx, my);
            SearchController.onSearchBlur();
            return;
        }

        // 侧按钮
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int i = SidePanelInputHandler.sideButtonIndex(mx, my, SidePanelState.panelX, SidePanelState.panelY);
            if (i >= 0) {
                handleSideButtonClick(i);
                SearchController.onSearchBlur();
                return;
            }
        }

        SearchController.onSearchBlur();
        if (!SidePanelState.dataModel.networkAvailable()) return;

        // 滚动条
        UiRect scrollbar = new UiRect(SidePanelState.panelX + SidePanelState.SCROLLBAR_X,
                SidePanelState.panelY + SidePanelState.HEADER_H, 12,
                SidePanelState.visibleRows * SidePanelState.SLOT_SIZE);
        if (SidePanelState.needsScrollbar() && scrollbar.contains(mx, my)) {
            SidePanelState.scrolling = true;
            SidePanelState.updateScrollFromMouse(my);
            return;
        }

        // 网格槽位
        UiRect grid = gridRect();
        if (!grid.contains(mx, my)) return;
        int col = ((int) mx - grid.x()) / SidePanelState.SLOT_SIZE;
        int row = ((int) my - grid.y()) / SidePanelState.SLOT_SIZE;

        // Ctrl+拖拽多选
        if (Screen.hasControlDown() && (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT || btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT)) {
            PanelStack ps = slotAt(col, row);
            if (ps != null && !ps.zeroed && !ps.getStack().isEmpty()) {
                SidePanelState.gridDragging = true;
                SidePanelState.gridDragButton = btn;
                SidePanelState.gridDragKeys.clear();
                SidePanelState.gridDragCrossedSlots = false;
                SidePanelState.gridDragKeys.add(ps.getId());
                return;
            }
        }

        // 点击 GUI 小图标打开绑定机器
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            UiRect guiIcon = SidePanelLayout.machineIcon(grid.x() + col * SidePanelState.SLOT_SIZE,
                    grid.y() + row * SidePanelState.SLOT_SIZE);
            if (guiIcon.contains(mx, my)) {
                PanelStack ps = slotAt(col, row);
                if (ps != null) {
                    String itemKey = ps.searchKey();
                    var info = BindingCache.getInstance().getBinding(itemKey);
                    if (info != null) {
                        GuiNavStack.pushCurrent();
                        NetworkHandler.CHANNEL.sendToServer(
                                new OpenBoundMachineGuiPacket(info.dim(), info.pos(), itemKey));
                        return;
                    }
                }
            }
        }

        // 手持物品时存入，否则从槽位取出
        ItemStack carried = mc.player.containerMenu.getCarried();
        if (!carried.isEmpty()) handleInsert(carried, btn, mc);
        else handleExtract(col, row, btn);
    }

    private static void handleInsert(ItemStack carried, int btn, Minecraft mc) {
        if (btn != GLFW.GLFW_MOUSE_BUTTON_LEFT && btn != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        boolean single = btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT;
        ItemStack inserted = carried.copy();
        RSSidePanelClickPacket.sendInsert(carried, single);
        if (single) {
            carried.shrink(1);
            if (carried.isEmpty()) mc.player.containerMenu.setCarried(ItemStack.EMPTY);
        } else {
            mc.player.containerMenu.setCarried(ItemStack.EMPTY);
        }
        SidePanelState.dataModel.predictInsert(inserted, single ? 1 : inserted.getCount(), System.currentTimeMillis());
    }

    private static void handleExtract(int col, int row, int btn) {
        PanelStack ps = slotAt(col, row);
        if (ps == null || ps.zeroed || ps.getStack().isEmpty()) return;

        ItemStack item = ps.getStack();
        boolean shift = Screen.hasShiftDown();
        byte action;
        int extractCount;
        if (shift) {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_MAX;
            extractCount = Math.min(item.getMaxStackSize(), ps.getCount());
        } else if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_ONE;
            extractCount = 1;
        } else {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_STACK;
            extractCount = Math.max(1, ps.getCount() / 2);
        }
        long operationId = RSSidePanelClickPacket.sendClick(item, action, shift, ps.getId());
        predictExtraction(operationId, ps, extractCount);
    }

    public static void predictExtraction(long operationId, PanelStack clickedPs, int extractCount) {
        SidePanelState.dataModel.predictExtraction(operationId, clickedPs.getId(), extractCount, System.currentTimeMillis());
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        if (SidePanelState.movingPanel) {
            SidePanelState.movingPanel = false;
            if (SidePanelState.panelHidden
                    && Math.abs((int) event.getMouseX() - SidePanelState.moveStartMouseX) < 3
                    && Math.abs((int) event.getMouseY() - SidePanelState.moveStartMouseY) < 3) {
                expandPanel();
            }
            SidePanelState.savePosition();
            event.setCanceled(true);
            return;
        }
        if (SidePanelState.scrolling) {
            SidePanelState.scrolling = false;
            event.setCanceled(true);
            return;
        }
        if (SidePanelState.gridDragging) {
            finishGridDrag();
            event.setCanceled(true);
            return;
        }
        if (SidePanelState.panelVisible && !SidePanelState.panelHidden
                && SidePanelState.anyPanelContains(event.getMouseX(), event.getMouseY())) {
            event.setCanceled(true);
        }
    }

    static void finishGridDrag() {
        if (!SidePanelState.gridDragging) return;
        handleDragRelease();
        SidePanelState.gridDragging = false;
        SidePanelState.gridDragButton = -1;
        SidePanelState.gridDragKeys.clear();
        SidePanelState.gridDragCrossedSlots = false;
    }

    private static void handleDragRelease() {
        if (SidePanelState.gridDragKeys.size() > 1 || SidePanelState.gridDragCrossedSlots) {
            List<ItemStack> dragItems = new ArrayList<>();
            for (UUID key : SidePanelState.gridDragKeys) {
                PanelStack ps = SidePanelState.dataModel.getById(key);
                if (ps != null && ps.getCount() > 0) dragItems.add(ps.getStack());
            }
            if (!dragItems.isEmpty()) {
                long opId = RSSidePanelClickPacket.sendDragDistribute(dragItems);
                SidePanelState.dataModel.predictDistribution(opId, SidePanelState.gridDragKeys, System.currentTimeMillis());
            }
        } else if (!SidePanelState.gridDragKeys.isEmpty()) {
            PanelStack ps = SidePanelState.dataModel.getById(SidePanelState.gridDragKeys.iterator().next());
            if (ps != null) {
                int extractCount = Math.min(ps.getStack().getMaxStackSize(), ps.getCount());
                long opId = RSSidePanelClickPacket.sendClick(ps.getStack(),
                        RSSidePanelClickPacket.ACTION_EXTRACT_MAX, false, ps.getId());
                predictExtraction(opId, ps, extractCount);
            }
        }
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (!SidePanelState.panelVisible || (SidePanelState.panelHidden && !SidePanelState.movingPanel)) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        if (!(SidePanelState.movingPanel || SidePanelState.scrolling
                || SidePanelState.gridDragging || SidePanelState.anyPanelContains(mx, my))) return;
        event.setCanceled(true);

        if (SidePanelState.movingPanel) {
            int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
            SidePanelState.panelX = SidePanelState.moveStartPanelX + ((int) mx - SidePanelState.moveStartMouseX);
            SidePanelState.panelY = SidePanelState.moveStartPanelY + ((int) my - SidePanelState.moveStartMouseY);
            SidePanelState.clampPanelToScreen(sw, sh);
            return;
        }
        if (SidePanelState.scrolling) {
            SidePanelState.updateScrollFromMouse(my);
            return;
        }
        if (SidePanelState.gridDragging) {
            UiRect grid = gridRect();
            if (!grid.contains(mx, my)) return;
            PanelStack ps = slotAt(((int) mx - grid.x()) / SidePanelState.SLOT_SIZE,
                    ((int) my - grid.y()) / SidePanelState.SLOT_SIZE);
            if (ps != null && !ps.getStack().isEmpty()) {
                if (SidePanelState.gridDragKeys.add(ps.getId())) SidePanelState.gridDragCrossedSlots = true;
            }
        }
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen == null) return;
        if (!SidePanelState.anyPanelContains(event.getMouseX(), event.getMouseY())) return;
        event.setCanceled(true);
        applyScrollDelta(event.getScrollDelta());
    }

    @SuppressWarnings("resource")
    public static void onInputMouseScrolled(InputEvent.MouseScrollingEvent event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null || !SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        if (!SidePanelState.anyPanelContains(SidePanelState.lastMouseX, SidePanelState.lastMouseY)) return;
        event.setCanceled(true);
        applyScrollDelta(event.getScrollDelta());
    }

    private static void applyScrollDelta(double delta) {
        if (delta < 0) SidePanelState.scrollRow++;
        else if (delta > 0) SidePanelState.scrollRow--;
        SidePanelState.clampScroll();
    }

    public static void handleSideButtonClick(int idx) {
        var result = SidePanelInputHandler.cycleSideButton(idx,
                SidePanelState.viewType, SidePanelState.sortAsc, SidePanelState.sortMode,
                SidePanelState.searchMode, SidePanelState.gridSize, SidePanelState.scrollRow);
        SidePanelState.viewType = result.viewType;
        SidePanelState.sortAsc = result.sortAsc;
        SidePanelState.sortMode = result.sortMode;
        SidePanelState.searchMode = result.searchMode;
        SidePanelState.gridSize = result.gridSize;
        SidePanelState.scrollRow = result.scrollRow;
        if (result.needsJeiPull) {
            SidePanelState.lastJeiFilterText = "";
            SearchController.pullJeiFilter();
        } else if (result.needsJeiClear) {
            SidePanelJeiBridge.clearFilter();
        }
        SidePanelState.savePanelPreferences();
    }

    private static void beginPanelMove(double mx, double my) {
        SidePanelState.movingPanel = true;
        SidePanelState.moveStartMouseX = (int) mx;
        SidePanelState.moveStartMouseY = (int) my;
        SidePanelState.moveStartPanelX = SidePanelState.panelX;
        SidePanelState.moveStartPanelY = SidePanelState.panelY;
    }

    private static void expandPanel() {
        SidePanelState.panelHidden = false;
        SidePanelState.savePosition();
        SidePanelState.searchText = "";
        if (SearchController.searchWidget != null) SearchController.searchWidget.setValue("");
        SearchController.searchFocused = false;
        SidePanelState.scrollRow = 0;
        RSSidePanelRequestPacket.sendRequestSync();
    }

    private static UiRect gridRect() {
        return new UiRect(SidePanelState.panelX + SidePanelState.GRID_ITEM_X,
                SidePanelState.panelY + SidePanelState.HEADER_H,
                SidePanelState.COLUMNS * SidePanelState.SLOT_SIZE,
                SidePanelState.visibleRows * SidePanelState.SLOT_SIZE);
    }

    @Nullable
    private static PanelStack slotAt(int col, int row) {
        int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.COLUMNS + col;
        var list = SidePanelState.displayList();
        return dIdx >= 0 && dIdx < list.size() ? list.get(dIdx) : null;
    }
}
