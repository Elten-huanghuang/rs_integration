package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ControlCenterScreenLayoutTest {
    @Test void navigationNeverOverlapsBackOrTools() {
        for (int width = 510; width <= 2400; width++) {
            var nav = ControlCenterChrome.centerHeader(17, 9, width);
            assertTrue(nav.tabX(0) >= 17 + 120);
            assertTrue(nav.tabX(2) + nav.tabW() + 6 <= nav.returnX(), "width " + width);
            assertTrue(nav.returnX() + nav.returnWidth() <= nav.themeX() - 21);
            assertTrue(nav.themeX() + 21 + 18 <= nav.closeX());
            assertTrue(nav.closeX() + 18 <= 17 + width);
        }
    }

    @Test void workspaceNavigationUsesTheMonitorTabGeometry() {
        for (int width : new int[]{510, 580, 608, 854, 1280, 2400}) {
            var monitor = ControlCenterChrome.layoutHeaderNav(17, 9, width);
            var workspace = ControlCenterChrome.centerHeader(17, 9, width);
            assertEquals(monitor.wellX(), workspace.wellX());
            assertEquals(monitor.wellY(), workspace.wellY());
            assertEquals(monitor.wellW(), workspace.wellW());
            assertEquals(monitor.titleRight(), workspace.titleRight());
            for (int tab = 0; tab < 3; tab++) {
                assertEquals(monitor.tabX(tab), workspace.tabX(tab));
                assertEquals(monitor.tabY(), workspace.tabY());
                assertEquals(monitor.tabW(), workspace.tabW());
            }
        }
    }

    @Test void headerToolsUseTheSameSizeSpacingAndRightEdge() {
        for (int width : new int[]{278, 320, 480, 510, 580, 854, 1280}) {
            var monitor = ControlCenterChrome.layoutHeaderNav(17, 9, width);
            var workspace = ControlCenterChrome.centerHeader(17, 9, width);
            assertEquals(monitor.closeX(), workspace.closeX());
            assertEquals(18, monitor.returnWidth());
            assertEquals(monitor.returnWidth(), workspace.returnWidth());
            assertEquals(21, monitor.closeX() - monitor.themeX());
            assertEquals(21, monitor.themeX() - monitor.returnX());
            assertEquals(21, workspace.closeX() - (workspace.themeX() + 21));
            assertEquals(3, workspace.themeX() - 21 - workspace.returnX() - workspace.returnWidth());
        }
    }

    @Test void scalingKeepsMinimumPanelAndReservesRecipeBrowserSpaceWhenAvailable() {
        int[][] sizes = {{540, 340}, {854, 480}, {1280, 960}, {1366, 768}, {1920, 1080}, {3840, 2160}};
        for (int[] size : sizes) {
            for (int scale = 1; scale <= 8 && scale * 320 <= size[0] && scale * 240 <= size[1]; scale++) {
                int w = (size[0] + scale - 1) / scale, h = (size[1] + scale - 1) / scale;
                float ratio = PlanGraphics.scaleFor(w, h, scale);
                int canvas = Math.round(w / ratio);
                int normal = ControlCenterScreen.frameWidth(canvas, ratio, false, false);
                int withJei = ControlCenterScreen.frameWidth(canvas, ratio, false, true);
                assertTrue(510 <= withJei && withJei <= normal && normal <= canvas);
                assertTrue(withJei == 510 || (canvas - withJei) * ratio >= 198);
                assertTrue(Math.round(h / ratio) >= 340);
                assertEquals(canvas, ControlCenterScreen.frameWidth(canvas, ratio, true, true));
            }
        }
    }
}
