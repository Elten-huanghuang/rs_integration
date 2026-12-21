package com.huanghuang.rsintegration.feature.anvilmemory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AnvilMemorySidebarTest {
    @Test
    void keepsEffectColumnFreeAtAllVanillaGuiScales() {
        for (int width : new int[]{320, 480, 640, 960, 1920}) {
            int left = (width - 176) / 2;
            var panel = AnvilMemoryClientAdapters.sidebar(width, 240, left, 37, 176);
            assertEquals(left - 4, panel.x() + panel.width());
            assertEquals(48, panel.width());
            assertEquals(37, panel.y());
            assertTrue(panel.contains(panel.x() + 32, panel.y() + 20 * 5 + 12));
            assertFalse(panel.contains(left + 178, 48));
        }
    }

    @Test
    void shiftedContainerUsesCompactLeftBeforeFallingBackToRight() {
        var compact = AnvilMemoryClientAdapters.sidebar(390, 240, 26, 20, 190);
        assertEquals(new AnvilMemoryClientAdapter.Bounds(0, 20, 22, 122), compact);
        var right = AnvilMemoryClientAdapters.sidebar(390, 240, 10, 20, 190);
        assertEquals(new AnvilMemoryClientAdapter.Bounds(204, 20, 48, 128), right);
    }
}
