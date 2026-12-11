package com.huanghuang.rsintegration.crafting.plan.client;

/** 以界面 tick 调度预览，仍由同一个请求状态关联响应和执行资格。 */
public final class PlanPreviewRefresh {
    private final PlanResponseRequestState requests;
    private int ticksOpen;
    private int refreshTick = -1;
    private int lastCount;

    PlanPreviewRefresh(PlanResponseRequestState requests, int initialCount) {
        this.requests = requests;
        this.lastCount = initialCount;
    }

    boolean countChanged(int count) {
        if (count == lastCount) return false;
        rememberCount(count);
        return true;
    }

    void rememberCount(int count) {
        lastCount = count;
    }

    long schedule(boolean inputFocused) {
        refreshTick = ticksOpen + PlanQuantityControls.debounceTicks(inputFocused);
        return requests.scheduleRefresh();
    }

    void postponeInput() {
        if (requests.refreshScheduled()) {
            refreshTick = ticksOpen + PlanQuantityControls.INPUT_DEBOUNCE_TICKS;
        }
    }

    boolean inputCommitted(boolean flushImmediately) {
        if (!requests.refreshScheduled()) return false;
        if (flushImmediately) return true;
        refreshTick = PlanQuantityControls.shortenRefreshTick(refreshTick, ticksOpen);
        return false;
    }

    boolean tick(boolean inputFocused, boolean incomplete) {
        ticksOpen++;
        return PlanQuantityControls.shouldFlushRefresh(refreshTick, ticksOpen, inputFocused, incomplete);
    }

    long beginPreview(long requestId, String recipeId, int count) {
        clear();
        rememberCount(count);
        return requests.beginPreview(requestId, recipeId);
    }

    void clear() {
        refreshTick = -1;
    }
}
