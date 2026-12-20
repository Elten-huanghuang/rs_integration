package com.huanghuang.rsintegration.crafting.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlanTextShadowTest {
    @Test void darkFieldsStaySharpWhileWhiteCountsRetainTheirShadow() {
        assertFalse(PlanGraphics.textShadow(0xFF252525, true));
        assertFalse(PlanGraphics.textShadow(0xFF404040, true));
        assertFalse(PlanGraphics.textShadow(0xFF8A1E24, true));
        assertTrue(PlanGraphics.textShadow(0xFFFFFFFF, true));
        assertTrue(PlanGraphics.textShadow(0xFFFFFF, true));
        assertFalse(PlanGraphics.textShadow(0xFFFFFFFF, false));
    }
}
