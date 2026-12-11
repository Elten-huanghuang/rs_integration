package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClickPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;



import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import net.minecraft.util.Mth;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Extracts mouse-event handling from {@link RSSidePanelClient}.
 * All methods are package-private static; they access RSSidePanelClient
 * fields directly (same package).
 */
public final class SidePanelMouseHandler {

    private SidePanelMouseHandler() {}

    // ── Mouse press ───────────────────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {        var mc = Minecraft.getInstance();
        if (!SidePanelState.panelVisible || mc.player == null) return;
        if (mc.screen != null && SidePanelState.RS_SCREEN_CLASSES.contains(mc.screen.getClass().getName())) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        int btn = event.getButton();

        if (SidePanelState.panelHidden) {
            if (mx >= SidePanelState.panelX && mx < SidePanelState.panelX + SidePanelState.GRID_W
                    && my >= SidePanelState.panelY && my < SidePanelState.panelY + SidePanelState.HEADER_H) {
                if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    SidePanelState.movingPanel = true;
                    SidePanelState.moveStartMouseX = (int) mx;
                    SidePanelState.moveStartMouseY = (int) my;
                    SidePanelState.moveStartPanelX = SidePanelState.panelX;
                    SidePanelState.moveStartPanelY = SidePanelState.panelY;
                } else if (btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    SidePanelState.panelHidden = false;
                    SidePanelState.savePosition();
                    SidePanelState.searchText = "";
                    if (SearchController.searchWidget != null) SearchController.searchWidget.setValue("");
                    SearchController.searchFocused = false;
                    SidePanelState.scrollRow = 0;
                    RSSidePanelRequestPacket.sendRequestSync();
                }
                event.setCanceled(true);
            }
            return;
        }

        if (!SidePanelState.anyPanelContains(mx, my)) return;
        event.setCanceled(true);

        // Search bar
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

        // Fold button
        int foldX = SidePanelState.panelX + SidePanelState.panelWidth() - 16;
        if (mx >= foldX && mx < foldX + 14 && my >= SidePanelState.panelY + 2 && my < SidePanelState.panelY + 16) {
            SidePanelState.panelHidden = true;
            SidePanelState.savePosition(); // persist hidden state
            SearchController.onSearchBlur();
            RSSidePanelRequestPacket.sendCloseRequest();
            return;
        }

        // Header drag
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && SidePanelState.headerContains(mx, my)
                && !SidePanelState.searchBarContains(mx, my)) {
            SidePanelState.movingPanel = true;
            SidePanelState.moveStartMouseX = (int) mx;
            SidePanelState.moveStartMouseY = (int) my;
            SidePanelState.moveStartPanelX = SidePanelState.panelX;
            SidePanelState.moveStartPanelY = SidePanelState.panelY;
            SearchController.onSearchBlur();
            return;
        }

        // Side buttons — use per-button bounds, not division
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int i = SidePanelInputHandler.sideButtonIndex(mx, my,
                    SidePanelState.panelX, SidePanelState.panelY);
            if (i >= 0) {
                handleSideButtonClick(i);
                SearchController.onSearchBlur();
                return;
            }
        }

        SearchController.onSearchBlur();

        if (!SidePanelState.dataModel.networkAvailable()) return;

        // Scrollbar
        int scrollX = SidePanelState.panelX + SidePanelState.SCROLLBAR_X;
        int scrollY = SidePanelState.panelY + SidePanelState.HEADER_H;
        int scrollH = SidePanelState.visibleRows * SidePanelState.SLOT_SIZE;
        if (SidePanelState.needsScrollbar() && mx >= scrollX && mx < scrollX + 12
                && my >= scrollY && my < scrollY + scrollH) {
            SidePanelState.scrolling = true;
            SidePanelState.updateScrollFromMouse(my);
            return;
        }

        // Grid slots
        int itemLeft = SidePanelState.panelX + SidePanelState.GRID_ITEM_X;
        int itemTop  = SidePanelState.panelY + SidePanelState.HEADER_H;
        if (mx < itemLeft || mx >= itemLeft + SidePanelState.COLUMNS * SidePanelState.SLOT_SIZE
                || my < itemTop || my >= itemTop + SidePanelState.visibleRows * SidePanelState.SLOT_SIZE) return;

        int col = ((int) mx - itemLeft) / SidePanelState.SLOT_SIZE;
        int row = ((int) my - itemTop) / SidePanelState.SLOT_SIZE;
        if (col < 0 || col >= SidePanelState.COLUMNS || row < 0 || row >= SidePanelState.visibleRows) return;

        // Ctrl+drag selects multiple grid entries.  This state was never
        // armed on mouse press, so the existing release handler could never
        // send the selected entries as one batch.
        if (Screen.hasControlDown()
                && (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT || btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT)) {
            int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.COLUMNS + col;
            if (dIdx >= 0 && dIdx < SidePanelState.displayList().size()) {
                PanelStack ps = SidePanelState.displayList().get(dIdx);
                if (ps != null && !ps.zeroed && !ps.getStack().isEmpty()) {
                    SidePanelState.gridDragging = true;
                    SidePanelState.gridDragKeys.clear();
                    SidePanelState.gridDragCrossedSlots = false;
                    SidePanelState.gridDragKeys.add(ps.getId());
                    return;
                }
            }
        }

        // GUI icon click — open bound machine
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            int ix = itemLeft + col * SidePanelState.SLOT_SIZE + 1;
            int iy = itemTop + row * SidePanelState.SLOT_SIZE + 1;
            int guiIconX = ix + 10;
            int guiIconY = iy + 10;
            if (mx >= guiIconX && mx < guiIconX + 8 && my >= guiIconY && my < guiIconY + 8) {
                int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.COLUMNS + col;
                if (dIdx >= 0 && dIdx < SidePanelState.displayList().size()) {
                    PanelStack ps = SidePanelState.displayList().get(dIdx);
                    if (ps != null) {
                        String itemKey = SidePanelState.keyOf(ps.getStack());
                        var info = BindingCache.getInstance().getBinding(itemKey);
                        if (info != null) {
                            GuiNavStack.pushCurrent();
                            NetworkHandler.CHANNEL.sendToServer(
                                    new OpenBoundMachineGuiPacket(
                                            info.dim(), info.pos(), itemKey));
                            return;
                        }
                    }
                }
            }
        }

        // Insert carried item
        ItemStack carried = mc.player.containerMenu.getCarried();
        if (!carried.isEmpty()) {
            handleInsert(carried, btn, mc);
            return;
        }

        // Extract / drag from occupied slot
        handleExtract(col, row, btn);
    }

    private static void handleInsert(ItemStack carried, int btn, Minecraft mc) {
        if (btn != GLFW.GLFW_MOUSE_BUTTON_LEFT && btn != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        ItemStack inserted = carried.copy();
        if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            RSSidePanelClickPacket.sendInsert(carried, false);
            mc.player.containerMenu.setCarried(ItemStack.EMPTY);
        } else if (btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            RSSidePanelClickPacket.sendInsert(carried, true);
            carried.shrink(1);
            if (carried.isEmpty()) {
                mc.player.containerMenu.setCarried(ItemStack.EMPTY);
            }
        }
        SidePanelState.dataModel.predictInsert(inserted,
                btn == GLFW.GLFW_MOUSE_BUTTON_RIGHT ? 1 : inserted.getCount(), System.currentTimeMillis());
    }

    private static void handleExtract(int col, int row, int btn) {
        int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.COLUMNS + col;
        if (dIdx < 0 || dIdx >= SidePanelState.displayList().size()) return;
        PanelStack clickedPs = SidePanelState.displayList().get(dIdx);
        if (clickedPs == null || clickedPs.zeroed || clickedPs.getStack().isEmpty()) return;

        ItemStack clickedItem = clickedPs.getStack();
        byte action;
        int extractCount;
        if (Screen.hasShiftDown()) {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_MAX;
            extractCount = Math.min(clickedItem.getMaxStackSize(), clickedPs.getCount());
        } else if (btn == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_ONE;
            extractCount = 1;
        } else {
            action = RSSidePanelClickPacket.ACTION_EXTRACT_STACK;
            extractCount = Math.max(1, clickedPs.getCount() / 2);
        }
        long operationId = RSSidePanelClickPacket.sendClick(clickedItem, action,
                Screen.hasShiftDown(), clickedPs.getId());
        predictExtraction(operationId, clickedPs, extractCount);
    }

    public static void predictExtraction(long operationId, PanelStack clickedPs, int extractCount) {        SidePanelState.dataModel.predictExtraction(operationId, clickedPs.getId(), extractCount, System.currentTimeMillis());
    }

    // ── Mouse release ─────────────────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        if (SidePanelState.movingPanel) {
            SidePanelState.movingPanel = false;
            if (SidePanelState.panelHidden) {
                int dx = (int) event.getMouseX() - SidePanelState.moveStartMouseX;
                int dy = (int) event.getMouseY() - SidePanelState.moveStartMouseY;
                if (Math.abs(dx) < 3 && Math.abs(dy) < 3) {
                    SidePanelState.panelHidden = false;
                    SidePanelState.savePosition();
                    SidePanelState.searchText = "";
                    if (SearchController.searchWidget != null) SearchController.searchWidget.setValue("");
                    SearchController.searchFocused = false;
                    SidePanelState.scrollRow = 0;
                    RSSidePanelRequestPacket.sendRequestSync();
                }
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
            handleDragRelease();
            SidePanelState.gridDragging = false;
            SidePanelState.gridDragKeys.clear();
            event.setCanceled(true);
            return;
        }

        if (!SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        if (SidePanelState.anyPanelContains(event.getMouseX(), event.getMouseY()))
            event.setCanceled(true);
    }

    private static void handleDragRelease() {
        if (SidePanelState.gridDragKeys.size() > 1 || SidePanelState.gridDragCrossedSlots) {
            List<ItemStack> dragItems = new ArrayList<>();
            for (UUID key : SidePanelState.gridDragKeys) {
                PanelStack ps = SidePanelState.dataModel.getById(key);
                if (ps != null && ps.getCount() > 0) dragItems.add(ps.getStack());
            }
            if (!dragItems.isEmpty()) {
                long operationId = RSSidePanelClickPacket.sendDragDistribute(dragItems);
                SidePanelState.dataModel.predictDistribution(operationId, SidePanelState.gridDragKeys, System.currentTimeMillis());
            }
        } else if (!SidePanelState.gridDragKeys.isEmpty()) {
            UUID key = SidePanelState.gridDragKeys.iterator().next();
            PanelStack ps = SidePanelState.dataModel.getById(key);
            if (ps != null) {
                int extractCount = Math.min(ps.getStack().getMaxStackSize(), ps.getCount());
                long operationId = RSSidePanelClickPacket.sendClick(ps.getStack(),
                        RSSidePanelClickPacket.ACTION_EXTRACT_MAX, false, ps.getId());
                predictExtraction(operationId, ps, extractCount);
            }
        }
    }

    // ── Mouse dragged ─────────────────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenMouseDragged(ScreenEvent.MouseDragged.Pre event) {        if (!SidePanelState.panelVisible) return;
        if (SidePanelState.panelHidden && !SidePanelState.movingPanel) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        if (!(SidePanelState.movingPanel || SidePanelState.scrolling
                || SidePanelState.gridDragging || SidePanelState.anyPanelContains(mx, my)))
            return;
        event.setCanceled(true);

        if (SidePanelState.movingPanel) {
            int sw = mc.getWindow().getGuiScaledWidth();
            int sh = mc.getWindow().getGuiScaledHeight();
            int pw = SidePanelState.panelWidth(), ph = SidePanelState.panelHeight();
            SidePanelState.panelX = Mth.clamp(
                    SidePanelState.moveStartPanelX + ((int) mx - SidePanelState.moveStartMouseX), 0, sw - pw);
            SidePanelState.panelY = Mth.clamp(
                    SidePanelState.moveStartPanelY + ((int) my - SidePanelState.moveStartMouseY), 0, sh - ph);
            return;
        }

        if (SidePanelState.scrolling) {
            SidePanelState.updateScrollFromMouse(my);
            return;
        }

        if (SidePanelState.gridDragging) {
            int itemLeft = SidePanelState.panelX + SidePanelState.GRID_ITEM_X;
            int itemTop  = SidePanelState.panelY + SidePanelState.HEADER_H;
            int col = ((int) mx - itemLeft) / SidePanelState.SLOT_SIZE;
            int row = ((int) my - itemTop) / SidePanelState.SLOT_SIZE;
            if (col >= 0 && col < SidePanelState.COLUMNS && row >= 0 && row < SidePanelState.visibleRows) {
                int dIdx = (SidePanelState.scrollRow + row) * SidePanelState.COLUMNS + col;
                if (dIdx >= 0 && dIdx < SidePanelState.displayList().size()) {
                    PanelStack ps = SidePanelState.displayList().get(dIdx);
                    if (ps != null && !ps.getStack().isEmpty()) {
                        UUID k = ps.getId();
                        if (!SidePanelState.gridDragKeys.contains(k))
                            SidePanelState.gridDragCrossedSlots = true;
                        SidePanelState.gridDragKeys.add(k);
                    }
                }
            }
        }
    }

    // ── Scroll wheel ──────────────────────────────────────────────

    @SuppressWarnings("resource")
    public static void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {        if (!SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen == null) return;

        double mx = event.getMouseX(), my = event.getMouseY();
        if (!SidePanelState.anyPanelContains(mx, my)) return;
        event.setCanceled(true);
        applyScrollDelta(event.getScrollDelta());
    }

    @SuppressWarnings("resource")
    public static void onInputMouseScrolled(InputEvent.MouseScrollingEvent event) {        var mc = Minecraft.getInstance();
        if (mc.player == null || !SidePanelState.panelVisible || SidePanelState.panelHidden) return;
        if (mc.screen != null) return;

        double mx = SidePanelState.lastMouseX, my = SidePanelState.lastMouseY;
        if (!SidePanelState.anyPanelContains(mx, my)) return;
        event.setCanceled(true);
        applyScrollDelta(event.getScrollDelta());
    }

    private static void applyScrollDelta(double delta) {
        if (delta < 0) SidePanelState.scrollRow++;
        else if (delta > 0) SidePanelState.scrollRow--;
        SidePanelState.clampScroll();
    }

    public static void handleSideButtonClick(int idx) {        var result = SidePanelInputHandler.cycleSideButton(idx,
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
            com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelJeiBridge.clearFilter();
        }
        SidePanelState.savePanelPreferences();
    }
}
