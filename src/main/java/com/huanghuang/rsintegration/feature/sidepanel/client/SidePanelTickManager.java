package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;


/** 侧栏每 tick 维护：动画与超时清理、周期同步及指针状态兜底。 */
public final class SidePanelTickManager {

    private SidePanelTickManager() {}

    @SuppressWarnings("resource")
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        SidePanelState.loadPanelPreferences();

        // 打开侧栏的界面关闭时自动收起
        if (SidePanelState.panelScreenBound && mc.screen == null && SidePanelState.panelVisible) {
            SidePanelState.panelVisible = false;
            SidePanelState.panelScreenBound = false;
            SearchController.releaseInput();
            SyncHandler.setViewActive(false);
            return;
        }

        boolean host = SidePanelState.isHost(mc.screen);
        SyncHandler.setViewActive(SidePanelState.panelVisible && !SidePanelState.panelHidden && host);
        if (!SidePanelState.panelVisible || SidePanelState.panelHidden || !host) return;

        SidePanelState.tickCounter++;
        SidePanelState.isShifting = Screen.hasShiftDown();
        if (SidePanelState.gridDragging && SidePanelState.gridDragButton >= 0
                && GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                        SidePanelState.gridDragButton) == GLFW.GLFW_RELEASE) {
            SidePanelState.releaseButton(SidePanelState.gridDragButton);
            SidePanelState.cancelGridDrag();
        }

        if (SidePanelState.searchMode >= 2 && SidePanelState.tickCounter % 5 == 0)
            SearchController.pullJeiFilter();

        long now = System.currentTimeMillis();
        SyncHandler.checkSnapshotTimeout(now);
        int syncInterval = SidePanelSyncPolicy.requestInterval(
                RSIntegrationConfig.SIDE_PANEL_SYNC_INTERVAL.get(),
                SidePanelState.dataModel.networkAvailable());
        boolean confirmation = SidePanelState.dataModel.tick(SidePanelState.tickCounter,
                now, RSIntegrationConfig.SIDE_PANEL_EXTRACTION_TIMEOUT.get());
        if (confirmation) {
            RSSidePanelRequestPacket.sendRequestSync();
        } else if (SidePanelState.tickCounter % syncInterval == 0) {
            RSSidePanelRequestPacket.sendHeartbeat();
        }
    }

}
