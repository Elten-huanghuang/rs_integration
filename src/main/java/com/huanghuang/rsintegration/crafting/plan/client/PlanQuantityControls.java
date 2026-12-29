package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.plan.PlanResponse;

import java.math.BigInteger;

public final class PlanQuantityControls {
    static final int BUTTON_DEBOUNCE_TICKS = 4;
    static final int INPUT_DEBOUNCE_TICKS = 12;

    private PlanQuantityControls() {}

    static long estimateMaxCraftable(PlanResponse plan, int limit) {
        if (plan == null || plan.outcome().incomplete() || plan.executionBlocked()) return 0L;
        // 原生回执只证明当前批次，不能从空材料表外推出更大的批量。
        if (plan.hasNativePatternPreview()) return Math.min(limit, plan.repeatCount());
        if (plan.materials() == null || plan.materials().isEmpty()) return limit;
        // 任务按单次提交报价；普通合成按上次预览的整批报价，不跟随尚未发出的输入变化。
        int quotedRuns = plan.isQuestSubmission() ? 1 : Math.max(1, plan.repeatCount());
        long max = limit;
        for (var material : plan.materials().values()) {
            long needed = material.needed(), available = material.available();
            if (needed <= 0) continue;
            if (available <= 0) return 0L;
            if (available <= Long.MAX_VALUE / quotedRuns) {
                max = Math.min(max, available * quotedRuns / needed);
            } else {
                max = BigInteger.valueOf(available).multiply(BigInteger.valueOf(quotedRuns))
                        .divide(BigInteger.valueOf(needed)).min(BigInteger.valueOf(max)).longValue();
            }
            if (max == 0) return 0L;
        }
        return max;
    }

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
