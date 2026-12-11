package com.huanghuang.rsintegration.crafting.runtime;

/** Times out only after a continuous period without meaningful progress. */
public final class ProgressWatchdog {
    private final int timeoutTicks;
    private int idleTicks;

    public ProgressWatchdog(int timeoutTicks) {
        if (timeoutTicks < 1) throw new IllegalArgumentException("timeoutTicks must be positive");
        this.timeoutTicks = timeoutTicks;
    }

    public boolean tick() {
        return ++idleTicks > timeoutTicks;
    }

    public void markProgress() {
        idleTicks = 0;
    }

    public int timeoutTicks() {
        return timeoutTicks;
    }

    public int idleTicks() {
        return idleTicks;
    }
}
