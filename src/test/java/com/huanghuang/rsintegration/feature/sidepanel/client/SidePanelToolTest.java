package com.huanghuang.rsintegration.feature.sidepanel.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidePanelToolTest {
    @Test void buttonsStartAtTopAndGapsDoNotTriggerActions() {
        int x = 40 + SidePanelLayout.SIDE_BTN_FLOAT_X;
        for (int i = 0; i < 5; i++) {
            int y = 10 + i * SidePanelLayout.SIDE_BTN_PITCH;
            assertTrue(SidePanelInputHandler.anyPanelContains(x, y, 40, 10, 1, false));
            assertEquals(i, SidePanelInputHandler.sideButtonIndex(x, y, 40, 10));
            assertEquals(-1, SidePanelInputHandler.sideButtonIndex(x, y + SidePanelLayout.SIDE_BTN_SIZE, 40, 10));
        }
        assertFalse(SidePanelInputHandler.sideButtonContains(x, 10 + SidePanelLayout.SIDE_BTN_COLUMN_H, 40, 10));
        assertFalse(SidePanelInputHandler.anyPanelContains(x, 10, 40, 10, 5, true));
    }
}
