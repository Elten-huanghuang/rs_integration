package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;

import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ControlCenterUiTest extends BootstrapTest {
    @Test
    void pinyinQuerySupportsMultiTermFullPinyinAndInitials() {
        assertTrue(ControlCenterChrome.matchesPinyinQuery("", "德鲁伊巨著", "minecraft:overworld"));
        assertTrue(ControlCenterChrome.matchesPinyinQuery("dly", "德鲁伊巨著", "minecraft:overworld"));
        assertTrue(ControlCenterChrome.matchesPinyinQuery("deluyi rs", "德鲁伊巨著", "RS 网络"));
        assertTrue(ControlCenterChrome.matchesPinyinQuery("tg 64", "铁镐", "目标 ×64"));
        assertFalse(ControlCenterChrome.matchesPinyinQuery("zuanshi", "铁镐", "工作台"));
    }

    @Test
    void planStatusClassificationDistinguishesReadyMissingBlockedAndDraft() {
        PlanResponse ready = mockPlan(true, false, PlanOutcome.READY, List.of());
        assertEquals(PlanningTasksScreen.Status.READY, PlanningTasksScreen.classify(ready));

        PlanResponse missing = mockPlan(false, false, PlanOutcome.MISSING_INPUTS, List.of("minecraft:diamond"));
        assertEquals(PlanningTasksScreen.Status.MISSING, PlanningTasksScreen.classify(missing));

        PlanResponse blocked = mockPlan(false, true, PlanOutcome.RUNTIME_UNAVAILABLE, List.of());
        assertEquals(PlanningTasksScreen.Status.BLOCKED, PlanningTasksScreen.classify(blocked));

        PlanResponse draft = mockPlan(false, true, PlanOutcome.BUDGET_EXHAUSTED, List.of());
        assertEquals(PlanningTasksScreen.Status.DRAFT, PlanningTasksScreen.classify(draft));
    }

    @Test
    void planListFiltersByStatusAndPinyinQueryTogether() {
        var ready = new PlanningTasksScreen.Row(1L, "铁镐", "minecraft:iron_pickaxe",
                PlanningTasksScreen.Status.READY, true, true, ItemStack.EMPTY, 1, 3, 0,
                "RS 网络", "可合成", "", 0L);
        var missing = new PlanningTasksScreen.Row(2L, "德鲁伊巨著", "test:druid_tome",
                PlanningTasksScreen.Status.MISSING, true, true, ItemStack.EMPTY, 2, 8, 3,
                "个人", "缺料 3 项", "", 0L);
        var calc = new PlanningTasksScreen.Row(3L, "秘法核心", "test:arcane_core",
                PlanningTasksScreen.Status.CALCULATING, false, true, ItemStack.EMPTY, 0, 0, 0,
                "个人", "计算中", "搜索路线", 1200L);
        List<PlanningTasksScreen.Row> all = List.of(ready, missing, calc);

        assertEquals(List.of(ready), PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.READY, ""));
        assertEquals(List.of(missing), PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.ATTENTION, ""));
        assertEquals(List.of(calc), PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.CALCULATING, ""));
        assertEquals(List.of(missing), PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.ALL, "dly"));
        assertEquals(List.of(calc), PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.ALL, "mfhx ss"));
        assertTrue(PlanningTasksScreen.filterRows(all, PlanningTasksScreen.Filter.READY, "dly").isEmpty());
    }

    @Test
    void headerNavLayoutCentersSymmetricallyRelativeToPanel() {
        var standard = ControlCenterChrome.layoutHeaderNav(100, 40, 580);
        int leftMargin = standard.wellX() - 100;
        int rightMargin = (100 + 580) - (standard.wellX() + standard.wellW());
        assertEquals(leftMargin, rightMargin);
        assertTrue(standard.wellX() + standard.wellW() <= standard.themeX() - 8);

        var compact = ControlCenterChrome.layoutHeaderNav(12, 12, 531);
        int compactLeft = compact.wellX() - 12;
        int compactRight = (12 + 531) - (compact.wellX() + compact.wellW());
        assertTrue(Math.abs(compactLeft - compactRight) <= 1);
        assertTrue(compact.wellX() + compact.wellW() <= compact.themeX() - 8);
    }

    @Test
    void compactAndWideFilterBarsStayWithinTheirPanels() {
        for (int viewport : List.of(320, 427, 640, 960)) {
            int panel = ControlCenterChrome.panelWidth(viewport);
            assertTrue(panel < viewport);
            for (int count : List.of(2, 4)) {
                var fullPanel = ControlCenterChrome.layoutFilters(panel - 20, count, 64, 96);
                assertEquals(0, fullPanel.chipRowOffset());
                assertTrue(fullPanel.searchWidth() < fullPanel.chipX(0));
                assertTrue(fullPanel.chipX(count - 1) + fullPanel.chipWidth() <= panel - 20);
            }
        }
    }

    private static PlanResponse mockPlan(boolean success, boolean blocked, PlanOutcome outcome, List<String> missing) {
        PlanResponse plan = mock(PlanResponse.class);
        when(plan.success()).thenReturn(success);
        when(plan.executionBlocked()).thenReturn(blocked);
        when(plan.outcome()).thenReturn(outcome);
        when(plan.missing()).thenReturn(missing);
        when(plan.materials()).thenReturn(Map.of());
        return plan;
    }

    @Nested
    class ProgressTimeoutTest {
        @Test
        void longComputationOnlyTimesOutWhenHeartbeatStops() {
            long now = 600_000L;
            assertFalse(PlanningProgressTracker.heartbeatTimedOut(now - 1_000L, now));
            assertTrue(PlanningProgressTracker.heartbeatTimedOut(now - 60_000L, now));
        }

        @Test
        void successFallbackIsBriefButFailuresRemainReadable() {
            assertEquals(400L, PlanningProgressTracker.terminalVisibleMillis(
                    PlanningProgressSnapshot.State.SUCCEEDED));
            assertEquals(3_000L, PlanningProgressTracker.terminalVisibleMillis(
                    PlanningProgressSnapshot.State.FAILED));
            assertEquals(3_000L, PlanningProgressTracker.terminalVisibleMillis(
                    PlanningProgressSnapshot.State.TIMED_OUT));
        }

        @Test
        void finalizingHasAnIndependentClientFallbackTimeout() {
            long started = 1_000L;

            assertEquals(8_000L, PlanningProgressTracker.FINALIZING_VISIBLE_MS);
            assertFalse(PlanningProgressTracker.finalizingTimedOut(
                    PlanningProgressSnapshot.State.FINALIZING, started, started + 7_999L));
            assertTrue(PlanningProgressTracker.finalizingTimedOut(
                    PlanningProgressSnapshot.State.FINALIZING, started, started + 8_000L));
            assertFalse(PlanningProgressTracker.finalizingTimedOut(
                    PlanningProgressSnapshot.State.RUNNING, started, started + 8_000L));
        }
    }
}
