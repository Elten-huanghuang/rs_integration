package com.huanghuang.rsintegration.feature.sidepanel.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class SidePanelSyncPolicy {
    public static final int UNAVAILABLE_RETRY_TICKS = 40;
    private SidePanelSyncPolicy() {}

    public static int requestInterval(int configuredInterval, boolean networkAvailable) {        return networkAvailable
                ? configuredInterval
                : Math.min(configuredInterval, UNAVAILABLE_RETRY_TICKS);
    }

    public static boolean shouldRetainCurrentEntries(int currentEntries, int incomingEntries,                                              boolean networkAvailable) {
        return currentEntries > 0 && incomingEntries == 0 && !networkAvailable;
    }

    public static int snapshotLimit(int configuredMaxSlots, int availableEntries) {        return Math.min(Math.max(configuredMaxSlots, 0), Math.max(availableEntries, 0));
    }

    public static void rememberPriority(Map<UUID, Long> priorities, UUID stackId,                                 long timestamp, int maximum) {
        if (maximum <= 0) {
            priorities.clear();
            return;
        }
        priorities.put(stackId, timestamp);
        while (priorities.size() > maximum) {
            priorities.entrySet().stream()
                    .min(Map.Entry.comparingByValue())
                    .ifPresent(entry -> priorities.remove(entry.getKey(), entry.getValue()));
        }
    }

    public static Map<UUID, Long> newestPrioritiesFirst(Map<UUID, Long> priorities) {        Map<UUID, Long> ordered = new LinkedHashMap<>();
        priorities.entrySet().stream()
                .sorted(Map.Entry.<UUID, Long>comparingByValue().reversed())
                .forEach(entry -> ordered.put(entry.getKey(), entry.getValue()));
        return ordered;
    }
}
