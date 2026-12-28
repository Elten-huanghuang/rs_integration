package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.item.ItemStack;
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
        double mx = event.getMouseX(), my = event.getMouseY();
        int btn = event.getButton();
        if (!SidePanelState.anyPanelContains(mx, my)) {
            SearchController.onSearchBlur();
            return;
        }
        SidePanelState.captureButton(btn);
        event.setCanceled(true);
        if (btn != GLFW.GLFW_MOUSE_BUTTON_LEFT && btn != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        if (SidePanelState.isFolded()) {
            if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) beginPanelMove(mx, my);
            else expandPanel();
            return;
        }
        if (SidePanelState.searchBarContains(mx, my)) {
            if (!SearchController.searchFocused) SearchController.searchChangedSinceBlur = false;
            SearchController.searchFocused = true;
            var widget = SearchController.ensureWidget(mc);
            widget.setFocused(true);
            if (btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                widget.setValue("");
                SearchController.pushJeiFilter();
            } else widget.mouseClicked(mx, my, btn);
            return;
        }
        SearchController.onSearchBlur();
        for (int i = 0; i < 3; i++) {
            if (SidePanelState.grid().filter(SidePanelState.panelX, SidePanelState.panelY, i).contains(mx, my)) {
                if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.viewType != i) {
                    SidePanelState.viewType = i;
                    SidePanelState.scrollRow = 0;
                    SidePanelState.savePanelPreferences();
                }
                return;
            }
        }
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            UiRect fold = SidePanelState.grid().fold(SidePanelState.panelX, SidePanelState.panelY);
            if (fold.contains(mx, my)) {
                SidePanelState.panelHidden = true;
                SidePanelState.saveFold();
                SyncHandler.setViewActive(false);
                return;
            }
            if (SidePanelState.headerContains(mx, my)) { beginPanelMove(mx, my); return; }
            int i = SidePanelInputHandler.sideButtonIndex(mx, my, SidePanelState.panelX, SidePanelState.panelY);
            if (i >= 0) { handleSideButtonClick(i); return; }
        }
        if (!SidePanelState.dataModel.networkAvailable()) {
            long generation = SyncHandler.shelfGeneration();
            var grid = gridRect();
            if (generation > 0 && SidePanelState.showsUnfilteredPreview() && grid.contains(mx, my) && mc.player.containerMenu.getCarried().isEmpty()
                    && !Screen.hasShiftDown() && !Screen.hasControlDown()) {
                int col = ((int) mx - grid.x()) / SidePanelState.SLOT_SIZE;
                int row = ((int) my - grid.y()) / SidePanelState.SLOT_SIZE;
                int index = row * SidePanelState.grid().columns() + col;
                var visible = SyncHandler.previewRows();
                if (index >= 0 && index < visible.size() && canExtract(visible.get(index))) {
                    byte action = btn == GLFW.GLFW_MOUSE_BUTTON_LEFT ? RSSidePanelClickPacket.ACTION_EXTRACT_ONE
                            : RSSidePanelClickPacket.ACTION_EXTRACT_STACK;
                    RSSidePanelClickPacket.sendClick(action, false, visible.get(index).getId(), generation);
                }
            }
            return;
        }
        UiRect track = SidePanelState.grid().scrollTrack(SidePanelState.panelX, SidePanelState.panelY, SidePanelState.visibleRows);
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && track.contains(mx, my)) {
            SidePanelState.beginScroll(track, mx, my);
            return;
        }
        UiRect grid = gridRect();
        if (!grid.contains(mx, my)) return;
        long generation = SyncHandler.appliedGeneration();
        if (generation <= 0) return;
        int col = ((int) mx - grid.x()) / SidePanelState.SLOT_SIZE;
        int row = ((int) my - grid.y()) / SidePanelState.SLOT_SIZE;
        ItemStack carried = mc.player.containerMenu.getCarried();
        if (!carried.isEmpty()) {
            handleInsert(carried, btn, generation);
            return;
        }
        PanelStack ps = slotAt(col, row);
        if (Screen.hasControlDown() && canExtract(ps)) {
            SidePanelState.gridDragging = true;
            SidePanelState.gridDragButton = btn;
            SidePanelState.gridDragGeneration = generation;
            SidePanelState.gridDragKeys.clear();
            SidePanelState.gridDragCrossedSlots = false;
            SidePanelState.gridDragKeys.add(ps.getId());
            return;
        }
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && ps != null) {
            UiRect icon = SidePanelLayout.machineIcon(grid.x() + col * SidePanelState.SLOT_SIZE,
                    grid.y() + row * SidePanelState.SLOT_SIZE);
            if (icon.contains(mx, my)) {
                String key = ps.getRegistryId();
                var info = BindingCache.getInstance().getBinding(key);
                if (info != null) {
                    GuiNavStack.pushCurrent();
                    NetworkHandler.CHANNEL.sendToServer(new OpenBoundMachineGuiPacket(info.dim(), info.pos(), key));
                    return;
                }
            }
        }
        handleExtract(ps, btn, generation);
    }

    private static void handleInsert(ItemStack carried, int btn, long generation) {
        // 部分接收或拒绝都由服务端同步真实光标和网络数量，不在本地伪扣。
        RSSidePanelClickPacket.sendInsert(carried, btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT, generation);
    }

    private static boolean canExtract(@Nullable PanelStack stack) {
        return stack != null && stack.getCount() > 0 && !stack.getStackView().isEmpty();
    }

    private static void handleExtract(@Nullable PanelStack ps, int btn, long generation) {
        if (!canExtract(ps)) return;
        ItemStack item = ps.getStackView();
        boolean shift = Screen.hasShiftDown();
        byte action = shift ? RSSidePanelClickPacket.ACTION_EXTRACT_MAX
                : btn == GLFW.GLFW_MOUSE_BUTTON_LEFT ? RSSidePanelClickPacket.ACTION_EXTRACT_ONE
                : RSSidePanelClickPacket.ACTION_EXTRACT_STACK;
        long op = RSSidePanelClickPacket.sendClick(action, shift, ps.getId(), generation);
        predictExtraction(op, ps, RSSidePanelClickPacket.plannedExtraction(action, ps.getCount(), item.getMaxStackSize()));
    }

    public static void predictExtraction(long operationId, PanelStack clickedPs, int extractCount) {
        SidePanelState.dataModel.predictExtraction(operationId, clickedPs.getId(), extractCount, System.currentTimeMillis());
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (Minecraft.getInstance().player == null || !SidePanelState.releaseButton(event.getButton())) return;
        event.setCanceled(true);
        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.movingPanel) {
            SidePanelState.movingPanel = false;
            SidePanelState.dock.reset();
            if (SidePanelState.isFolded() && !SidePanelState.panelMoved
                    && Math.abs((int) event.getMouseX() - SidePanelState.moveStartMouseX) < 3
                    && Math.abs((int) event.getMouseY() - SidePanelState.moveStartMouseY) < 3) expandPanel();
            if (SidePanelState.panelMoved && event.getScreen() instanceof AbstractContainerScreen<?> host) {
                var window = Minecraft.getInstance().getWindow();
                SidePanelState.settleDrop(host, window.getGuiScaledWidth(), window.getGuiScaledHeight());
                SidePanelState.savePosition();
            }
            return;
        }
        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.scrolling) {
            SidePanelState.endScroll();
        } else if (SidePanelState.gridDragging && event.getButton() == SidePanelState.gridDragButton) {
            finishGridDrag();
        }
    }

    static void finishGridDrag() {
        if (!SidePanelState.gridDragging) return;
        try {
            var player = Minecraft.getInstance().player;
            long generation = SyncHandler.appliedGeneration();
            if (generation > 0 && generation == SidePanelState.gridDragGeneration && player != null
                    && player.containerMenu.getCarried().isEmpty() && SidePanelState.dataModel.networkAvailable()) {
                handleDragRelease(generation);
            }
        } finally {
            SidePanelState.cancelGridDrag();
        }
    }

    private static void handleDragRelease(long generation) {
        if (SidePanelState.gridDragKeys.size() > 1 || SidePanelState.gridDragCrossedSlots) {
            // 整次操作要么提交，要么取消；不能只发前若干行却预测全部库存。
            if (SidePanelState.gridDragKeys.size() > RSSidePanelClickPacket.MAX_DRAG_ITEMS) {
                Minecraft.getInstance().player.displayClientMessage(RsiChatNotifier.formatBody(
                        RsiChatNotifier.Level.WARN, "rsi.side_panel.drag_too_many", RSSidePanelClickPacket.MAX_DRAG_ITEMS), true);
                return;
            }
            List<UUID> ids = new ArrayList<>(SidePanelState.gridDragKeys.size());
            for (UUID key : SidePanelState.gridDragKeys) {
                PanelStack ps = SidePanelState.dataModel.getById(key);
                if (canExtract(ps)) ids.add(key);
            }
            if (!ids.isEmpty()) {
                long opId = RSSidePanelClickPacket.sendDragDistribute(ids, generation);
                SidePanelState.dataModel.predictDistribution(opId, ids, System.currentTimeMillis());
            }
        } else if (!SidePanelState.gridDragKeys.isEmpty()) {
            PanelStack ps = SidePanelState.dataModel.getById(SidePanelState.gridDragKeys.iterator().next());
            if (canExtract(ps)) {
                int extractCount = Math.min(ps.getStackView().getMaxStackSize(), ps.getCount());
                long opId = RSSidePanelClickPacket.sendClick(
                        RSSidePanelClickPacket.ACTION_EXTRACT_MAX, false, ps.getId(), generation);
                predictExtraction(opId, ps, extractCount);
            }
        }
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (!SidePanelState.panelVisible || (SidePanelState.isFolded() && !SidePanelState.movingPanel)) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        int btn = event.getMouseButton();
        if (!SidePanelState.ownsButton(btn)) return;
        event.setCanceled(true);

        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.movingPanel) {
            int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
            int dx = (int) mx - SidePanelState.moveStartMouseX;
            int dy = (int) my - SidePanelState.moveStartMouseY;
            SidePanelState.panelMoved |= Math.abs(dx) >= 3 || Math.abs(dy) >= 3;
            if (!SidePanelState.panelMoved) return;
            UiRect host = event.getScreen() instanceof AbstractContainerScreen<?> container
                    ? new UiRect(container.getGuiLeft(), container.getGuiTop(), container.getXSize(), container.getYSize())
                    : UiRect.EMPTY;
            SidePanelState.dragPanelTo(SidePanelState.moveStartPanelX + dx,
                    SidePanelState.moveStartPanelY + dy, sw, sh, host);
            return;
        }
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT && SidePanelState.scrolling) {
            SidePanelState.updateScrollFromMouse(my);
            return;
        }
        if (SidePanelState.gridDragging && btn == SidePanelState.gridDragButton) {
            UiRect grid = gridRect();
            if (!grid.contains(mx, my)) return;
            PanelStack ps = slotAt(((int) mx - grid.x()) / SidePanelState.SLOT_SIZE,
                    ((int) my - grid.y()) / SidePanelState.SLOT_SIZE);
            if (canExtract(ps) && SidePanelState.gridDragKeys.size() <= RSSidePanelClickPacket.MAX_DRAG_ITEMS) {
                if (SidePanelState.gridDragKeys.add(ps.getId())) SidePanelState.gridDragCrossedSlots = true;
            }
        }
    }

    @SuppressWarnings("resource")
    public static void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!SidePanelState.panelVisible || SidePanelState.isFolded()) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen == null) return;
        if (!SidePanelState.anyPanelContains(event.getMouseX(), event.getMouseY())) return;
        event.setCanceled(true);
        if (SidePanelState.dataModel.networkAvailable()) applyScrollDelta(event.getScrollDelta());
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
        SidePanelState.dock.reset();
        SidePanelState.movingPanel = true;
        SidePanelState.panelMoved = false;
        SidePanelState.moveStartMouseX = (int) mx;
        SidePanelState.moveStartMouseY = (int) my;
        SidePanelState.moveStartPanelX = SidePanelState.panelX;
        SidePanelState.moveStartPanelY = SidePanelState.panelY;
    }

    private static void expandPanel() {
        if (!SidePanelState.panelHidden) return; // 空间不足时只临时折叠，不覆盖玩家的展开偏好。
        SidePanelState.panelHidden = false;
        SidePanelState.saveFold();
        SearchController.searchFocused = false;
        SyncHandler.setViewActive(true);
    }

    private static UiRect gridRect() {
        return SidePanelState.grid().items(SidePanelState.panelX, SidePanelState.panelY, SidePanelState.visibleRows);
    }

    @Nullable
    private static PanelStack slotAt(int col, int row) {
        int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.grid().columns() + col;
        var list = SidePanelState.displayList();
        return dIdx >= 0 && dIdx < list.size() ? list.get(dIdx) : null;
    }
}
