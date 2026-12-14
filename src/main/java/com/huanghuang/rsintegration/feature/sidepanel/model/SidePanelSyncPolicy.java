package com.huanghuang.rsintegration.feature.sidepanel.model;

public final class SidePanelSyncPolicy {
    public static final int UNAVAILABLE_RETRY_TICKS = 40;

    private SidePanelSyncPolicy() {}

    public static int requestInterval(int configuredInterval, boolean networkAvailable) {
        return networkAvailable
                ? configuredInterval
                : Math.min(configuredInterval, UNAVAILABLE_RETRY_TICKS);
    }

    public static boolean shouldRetainCurrentEntries(int currentEntries, int incomingEntries,
                                              boolean networkAvailable) {
        return currentEntries > 0 && incomingEntries == 0 && !networkAvailable;
    }

    public static int snapshotLimit(int configuredMaxSlots, int availableEntries) {
        return Math.min(Math.max(configuredMaxSlots, 0), Math.max(availableEntries, 0));
    }

}
