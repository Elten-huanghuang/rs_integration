package com.huanghuang.rsintegration.crafting.monitor;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SharedMonitorContractTest {
    private static final String ROOT = "com/huanghuang/rsintegration/";
    private static final String PANEL = ROOT + "crafting/monitor/MonitorPanel";

    @Test void bothHostsUseTheSharedPanelForLayoutAndRendering() throws IOException {
        for (String host : List.of("crafting/progress/CraftProgressScreen", "mixin/refinedstorage/CraftingMonitorScreenMixin")) {
            var node = new ClassNode();
            new ClassReader(bytecode(ROOT + host)).accept(node, 0);
            for (String method : List.of("<init>", "updateTasks", "updateSelection", "renderContent", "renderTooltip")) {
                assertTrue(node.methods.stream().anyMatch(body -> {
                    for (var instruction : body.instructions) {
                        if (instruction instanceof MethodInsnNode call && PANEL.equals(call.owner) && method.equals(call.name)) return true;
                    }
                    return false;
                }), host + ": " + method);
            }
        }
    }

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
        for (int width : new int[]{320, 480, 570, 750, 1_000}) {
            var layout = MonitorLayout.forViewport(width, 300);
            int main = layout.mainLeft(width);
            assertTrue(layout.railLeft(main) + layout.railWidth() < main);
            assertTrue(main + layout.width() + 21 <= width);
            assertTrue(layout.gridRight() + 15 <= layout.materialWidth());
            assertTrue(layout.gridHeight() + MonitorLayout.GRID_Y < layout.footerY());
            assertEquals(width < 576, layout.detailsWidth() == 0);
        }
    }

    private static byte[] bytecode(String name) throws IOException {
        try (var stream = SharedMonitorContractTest.class.getResourceAsStream("/" + name + ".class")) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }
}
