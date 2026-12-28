package com.huanghuang.rsintegration.feature.sidepanel.model;

public final class SidePanelSyncPolicy {
    public static final int UNAVAILABLE_RETRY_TICKS = 40;

    private SidePanelSyncPolicy() {}

    public static int requestInterval(int configuredInterval, boolean networkAvailable) {
        return networkAvailable
                ? configuredInterval
                : Math.min(configuredInterval, UNAVAILABLE_RETRY_TICKS);
    }

}
