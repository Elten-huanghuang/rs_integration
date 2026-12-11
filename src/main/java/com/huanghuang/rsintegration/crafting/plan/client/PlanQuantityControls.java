package com.huanghuang.rsintegration.crafting.plan.client;

public final class PlanQuantityControls {
    static final int BUTTON_DEBOUNCE_TICKS = 4;
    static final int INPUT_DEBOUNCE_TICKS = 12;

    private PlanQuantityControls() {}

    static long applyOffset(int current, int offset) {
        if (offset == 0) return 1L;
        if (offset == 64 && current == 1) return 64L;
        return current + (long) offset;
    }

    /** 聚焦编辑输入框时使用更宽松的停顿防抖，离散按钮/滚轮保持短防抖。 */
    static int debounceTicks(boolean inputFocused) {
        return inputFocused ? INPUT_DEBOUNCE_TICKS : BUTTON_DEBOUNCE_TICKS;
    }

    /** 防抖到期且未处于“聚焦且输入未完成（空框或 <1）”时发包，避免聚焦永久卡死。 */
    static boolean shouldFlushRefresh(int planRefreshTick, int ticksOpen,
                                      boolean inputFocused, boolean inputIncomplete) {
        return planRefreshTick >= 0 && ticksOpen >= planRefreshTick
                && !(inputFocused && inputIncomplete);
    }

    /** 非回车失焦时将较长的输入防抖收拢到按钮级短防抖，既能很快重算又不与旁边的步进按钮撞限流。 */
    static int shortenRefreshTick(int planRefreshTick, int ticksOpen) {
        int target = ticksOpen + BUTTON_DEBOUNCE_TICKS;
        return planRefreshTick < 0 ? target : Math.min(planRefreshTick, target);
    }
}
