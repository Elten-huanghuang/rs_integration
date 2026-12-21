package com.huanghuang.rsintegration.feature.anvilmemory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AnvilMemorySidebarTest {
    @Test
    void keepsMemoryOnRightAtAllVanillaGuiScales() {
        for (int width : new int[]{320, 480, 640, 960, 1920}) {
            int left = (width - 176) / 2;
            var panel = AnvilMemoryClientAdapters.sidebar(width, 240, left, 37, 176);
            assertEquals(left + 176 + 4, panel.x());
            assertEquals(48, panel.width());
            assertEquals(37, panel.y());
            assertTrue(panel.contains(panel.x() + 32, panel.y() + 20 * 5 + 12));
            assertFalse(panel.contains(left + 178, 48));
        }
    }

    @Test
    void shiftedContainerKeepsCompactMemoryOnRight() {
        var panel = AnvilMemoryClientAdapters.sidebar(390, 240, 165, 20, 190);
        assertEquals(new AnvilMemoryClientAdapter.Bounds(359, 20, 22, 122), panel);
        var one = AnvilMemoryClient.visiblePanel(panel, 1);
        assertEquals(22, one.height());
        assertFalse(one.contains(363, 42));
    }

    @Test
    void onlyPopulatedRowsAndTheirFrameOwnHover() {
        var full = AnvilMemoryClientAdapters.sidebar(640, 360, 232, 97, 176);
        var empty = AnvilMemoryClient.visiblePanel(full, 0);
        var one = AnvilMemoryClient.visiblePanel(full, 1);
        assertFalse(empty.contains(full.x() + 12, full.y() + 12));
        assertTrue(one.contains(full.x() + 12, full.y() + 12));
        assertTrue(one.contains(full.x() + 34, full.y() + 12));
        assertTrue(one.contains(full.x(), full.y()));
        assertFalse(one.contains(full.x() + 12, full.y() + 28));
        assertFalse(one.contains(full.x() + 48, full.y() + 12));
        assertEquals(full, AnvilMemoryClient.visiblePanel(full, 6));
    }
}
