package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SharedMonitorContractTest {
    private static final String ROOT = "com/huanghuang/rsintegration/";

    @Test void sharedUiHasNoLinkageToOptionalStorageMods() throws IOException {
        for (Class<?> view : List.of(MonitorPanel.class, MonitorLayout.class, MonitorTaskList.class,
                MonitorDetailsPanel.class, MonitorMaterialCell.class, MonitorExecution.class, MonitorStepEntry.class)) {
            var constants = new String(bytecode(view.getName().replace('.', '/')), StandardCharsets.ISO_8859_1);
            assertFalse(constants.contains("com/refinedmods/refinedstorage"), view.getName());
            assertFalse(constants.contains("com/wintercogs/beyonddimensions"), view.getName());
            assertFalse(constants.contains(ROOT + "mods/rs/monitor"), view.getName());
        }
    }

    @Test void threeColumnsFitAtNormalScaleAndCompactModeKeepsBothControlsAccessible() {
        for (int width : new int[]{320, 480, 570, 576, 640, 750, 854, 1_000}) {
            for (int height : new int[]{240, 300, 360, 480}) {
                var layout = MonitorLayout.forViewport(width, height);
                int main = layout.mainLeft(width);
                int top = layout.mainTop(height);
                // 窗体尺寸与位置必须与计划列表、绑定机器完全一致，切换顶部页签无跳动
                assertEquals(ControlCenterChrome.panelWidth(width), layout.width(), "panel width " + width);
                assertEquals(ControlCenterChrome.panelHeight(height), layout.height(), "panel height " + height);
                assertEquals((width - layout.width()) / 2, main);
                assertEquals((height - layout.height()) / 2, top);
                assertTrue(main >= 4, "left margin " + width);
                assertTrue(main + layout.width() <= width, "fits width " + width);
                assertTrue(top + layout.height() <= height, "fits height " + width + "x" + height);
                // 顶部三段页签在带/不带「← 终端」按钮时均保持水平对齐
                int returnBtnW = layout.width() >= 470 ? 44 : 20;
                var navPlain = ControlCenterChrome.layoutHeaderNav(main, top, layout.width(), 0);
                var navMonitor = ControlCenterChrome.layoutHeaderNav(main, top, layout.width(), returnBtnW);
                if (layout.width() >= 456) {
                    assertEquals(navPlain.wellX(), navMonitor.wellX(), "tab X aligned at " + width);
                    assertEquals(navPlain.wellW(), navMonitor.wellW(), "tab W aligned at " + width);
                }
                // 左栏、中栏、右栏互不重叠且全部容纳在统一主窗体内部
                assertTrue(layout.railX() + layout.railWidth() < layout.centerX());
                assertTrue(layout.gridScrollbarX() + MonitorLayout.GRID_BAR_WIDTH <= layout.gridWellX() + layout.gridWellWidth());
                assertTrue(layout.gridY() + layout.gridHeight() <= layout.gridWellY() + layout.gridWellHeight());
                assertTrue(layout.gridWellY() + layout.gridWellHeight() < layout.footerTop());
                if (layout.detailsWidth() > 0) {
                    assertTrue(layout.centerX() + layout.materialWidth() < layout.detailsX());
                    assertEquals(layout.width() - MonitorLayout.PAD_X, layout.detailsX() + layout.detailsWidth());
                } else {
                    assertEquals(layout.centerX(), layout.detailsX());
                    assertEquals(layout.materialWidth(), layout.detailsPanelWidth());
                }
                assertEquals(width < 576, layout.detailsWidth() == 0);
            }
        }
    }

    private static byte[] bytecode(String name) throws IOException {
        try (var stream = SharedMonitorContractTest.class.getResourceAsStream("/" + name + ".class")) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }
}
