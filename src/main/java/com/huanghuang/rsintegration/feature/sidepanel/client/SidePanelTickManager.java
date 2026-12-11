package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.Mth;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Extracts per-tick maintenance from {@link RSSidePanelClient}.
 * Handles animation cleanup, extraction timeout, zeroed-item removal,
 * delta batch flushing and periodic sync.
 */
public final class SidePanelTickManager {

    private SidePanelTickManager() {}

    @SuppressWarnings("resource")
    public static void onClientTick(TickEvent.ClientTickEvent event) {        SidePanelState.loadPanelPreferences();
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (event.phase == TickEvent.Phase.START) return;

        // Auto-close panel when the screen it was opened from is closed
        if (SidePanelState.panelScreenBound && mc.screen == null && SidePanelState.panelVisible) {
            SidePanelState.panelVisible = false;
            SidePanelState.panelScreenBound = false;
            RSSidePanelRequestPacket.sendCloseRequest();
            return;
        }

        if (!SidePanelState.panelVisible) return;

        SidePanelState.tickCounter++;
        SidePanelState.isShifting = Screen.hasShiftDown();
        if (SidePanelState.gridDragging
                && GLFW.glfwGetMouseButton(mc.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_RELEASE)
            SidePanelState.gridDragging = false;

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
                SidePanelState.panelX = Mth.clamp(
                        SidePanelState.moveStartPanelX + (mx - SidePanelState.moveStartMouseX),
                        0, sw - SidePanelState.panelWidth());
                SidePanelState.panelY = Mth.clamp(
                        SidePanelState.moveStartPanelY + (my - SidePanelState.moveStartMouseY),
                        0, sh - SidePanelState.panelHeight());
            }
        }

        if (SidePanelState.searchMode >= 2 && SidePanelState.tickCounter % 5 == 0)
            SearchController.pullJeiFilter();

        // Periodic full sync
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
