package com.huanghuang.rsintegration.crafting.plan;

import org.junit.jupiter.api.Test;

import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.BUTTON_DEBOUNCE_TICKS;
import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.INPUT_DEBOUNCE_TICKS;
import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.applyOffset;
import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.debounceTicks;
import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.shortenRefreshTick;
import static com.huanghuang.rsintegration.crafting.plan.PlanQuantityControls.shouldFlushRefresh;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CraftingPlanQuantityTest {
    @Test
    void stackButtonSetsOneToSixtyFourThenAddsSixtyFour() {
        assertEquals(64L, applyOffset(1, 64));
        assertEquals(128L, applyOffset(64, 64));
        assertEquals(192L, applyOffset(128, 64));
        assertEquals(67L, applyOffset(3, 64));
        assertEquals(Integer.MAX_VALUE + 64L, applyOffset(Integer.MAX_VALUE, 64));
    }

    @Test
    void otherButtonsKeepTheirExistingBehavior() {
        assertEquals(1L, applyOffset(128, 0));
        assertEquals(2L, applyOffset(1, 1));
        assertEquals(11L, applyOffset(1, 10));
        assertEquals(59L, applyOffset(64, -5));
    }

    @Test
    void focusedInputUsesLongerDebounceAndFlushesOnceTimerExpiresWithValidValue() {
        assertEquals(INPUT_DEBOUNCE_TICKS, debounceTicks(true));
        assertEquals(BUTTON_DEBOUNCE_TICKS, debounceTicks(false));

        // 聚焦编辑且已输入有效数字时，到期后必须放行刷新，不再因聚焦永久卡死。
        assertFalse(shouldFlushRefresh(22, 21, true, false));
        assertTrue(shouldFlushRefresh(22, 22, true, false));
        assertTrue(shouldFlushRefresh(22, 30, true, false));

        // 聚焦且输入未完成（空框或 0）时暂停自动发包；一旦失焦则恢复放行。
        assertFalse(shouldFlushRefresh(22, 22, true, true));
        assertTrue(shouldFlushRefresh(22, 22, false, true));
        assertFalse(shouldFlushRefresh(-1, 50, false, false));
    }

    @Test
    void unfocusShortensRemainingInputDebounceWithoutDelayingSoonerSchedule() {
        assertEquals(14, shortenRefreshTick(22, 10));
        assertEquals(12, shortenRefreshTick(12, 10));
        assertEquals(14, shortenRefreshTick(-1, 10));
    }
}
