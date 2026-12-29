package com.huanghuang.rsintegration.feature.relics.client;

import java.util.Map;

final class RelicRerollHold {
    // 槽位和经验可能分开到达。单边同步时给另一包留出时间，不能永久等待随机值变化。
    private static final int SYNC_GRACE_TICKS = 6;
    private static final int RESPONSE_TIMEOUT_TICKS = 100;

    enum Action { NONE, REROLL, FULL_QUALITY, UNAVAILABLE, TIMED_OUT }

    record Roll(Map<String, Double> stats, int quality, int maxQuality, int experienceLevel) {}

    private boolean held;
    private int queuedPresses;
    private boolean suppressRepeat;
    private Map<String, Double> previousStats;
    private int expectedExperienceLevel;
    private int waitingTicks;
    private int confirmedTicks;

    boolean press() {
        if (held) return false;
        held = true;
        queuedPresses++;
        suppressRepeat = false;
        return true;
    }

    void release() {
        // 每次真实按下只排队一次。松开停止长按，保留同步期间的独立轻按。
        held = false;
    }

    void cancel() {
        queuedPresses = 0;
        suppressRepeat = held;
    }

    void clearTarget() {
        cancel();
        previousStats = null;
    }

    boolean isHeld() {
        return held;
    }

    boolean isActive() {
        return canRequest() || previousStats != null;
    }

    Action tick(Roll roll, boolean canReroll, int cost) {
        if (canRequest() && roll.maxQuality() > 0 && roll.quality() >= roll.maxQuality()) {
            return stop(Action.FULL_QUALITY);
        }
        if (previousStats != null) {
            boolean changed = !roll.stats().isEmpty() && !previousStats.equals(roll.stats());
            boolean paid = roll.experienceLevel() <= expectedExperienceLevel;
            if (!changed && !paid) {
                confirmedTicks = 0;
                if (++waitingTicks < RESPONSE_TIMEOUT_TICKS) return Action.NONE;
                previousStats = null;
                return canRequest() ? stop(Action.TIMED_OUT) : Action.NONE;
            }
            // 重掷可能得到相同属性，经验补偿也可能使等级高于预期。
            if ((!changed || !paid) && ++confirmedTicks < SYNC_GRACE_TICKS) return Action.NONE;
            previousStats = null;
        }
        if (!canRequest()) return Action.NONE;
        if (!canReroll || cost <= 0) return stop(Action.UNAVAILABLE);

        if (queuedPresses > 0) queuedPresses--;
        previousStats = Map.copyOf(roll.stats());
        expectedExperienceLevel = roll.experienceLevel() - cost;
        waitingTicks = 0;
        confirmedTicks = 0;
        return Action.REROLL;
    }

    private Action stop(Action action) {
        cancel();
        return action;
    }

    private boolean canRequest() {
        return queuedPresses > 0 || (held && !suppressRepeat);
    }
}
