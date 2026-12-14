package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/** 侧栏每 tick 维护：动画与超时清理、周期同步及指针状态兜底。 */
public final class SidePanelTickManager {

    private SidePanelTickManager() {}

    @SuppressWarnings("resource")
    public static void onClientTick(TickEvent.ClientTickEvent event) {        SidePanelState.loadPanelPreferences();
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (event.phase == TickEvent.Phase.START) return;

        // 打开侧栏的界面关闭时自动收起
        if (SidePanelState.panelScreenBound && mc.screen == null && SidePanelState.panelVisible) {
            SidePanelState.panelVisible = false;
            SidePanelState.panelScreenBound = false;
            SidePanelState.resetPointerState();
            RSSidePanelRequestPacket.sendCloseRequest();
            return;
        }

        if (!SidePanelState.panelVisible) return;

        SidePanelState.tickCounter++;
        SidePanelState.isShifting = Screen.hasShiftDown();
        if (SidePanelState.gridDragging && SidePanelState.gridDragButton >= 0
                && GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                        SidePanelState.gridDragButton) == GLFW.GLFW_RELEASE) {
            SidePanelMouseHandler.finishGridDrag();
        }

        int guiScale = (int) mc.getWindow().getGuiScale();
        int mx = (int) (mc.mouseHandler.xpos() / guiScale);
        int my = (int) (mc.mouseHandler.ypos() / guiScale);
        SidePanelState.hoveredSideButton = -1;

        if (mc.screen == null) {
            if (SidePanelState.scrolling && !SidePanelState.panelHidden)
                SidePanelState.updateScrollFromMouse(my);
            if (SidePanelState.movingPanel) {
                int sw = mc.getWindow().getGuiScaledWidth();
                int sh = mc.getWindow().getGuiScaledHeight();
                SidePanelState.panelX = SidePanelState.moveStartPanelX + (mx - SidePanelState.moveStartMouseX);
                SidePanelState.panelY = SidePanelState.moveStartPanelY + (my - SidePanelState.moveStartMouseY);
                SidePanelState.clampPanelToScreen(sw, sh);
            }
        }

        if (SidePanelState.searchMode >= 2 && SidePanelState.tickCounter % 5 == 0)
            SearchController.pullJeiFilter();

        // 周期全量同步
        int syncInterval = SidePanelSyncPolicy.requestInterval(
                RSIntegrationConfig.SIDE_PANEL_SYNC_INTERVAL.get(),
                SidePanelState.dataModel.networkAvailable());
        boolean confirmation = SidePanelState.dataModel.tick(SidePanelState.tickCounter,
                System.currentTimeMillis(), RSIntegrationConfig.SIDE_PANEL_EXTRACTION_TIMEOUT.get());
        if (confirmation || (SidePanelState.tickCounter % syncInterval == 0 && !SidePanelState.panelHidden)) {
            RSSidePanelRequestPacket.sendRequestSync();
        }
    }

}
