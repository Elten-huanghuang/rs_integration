package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.api.VersionRange;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.registry.ModType;
import org.apache.maven.artifact.versioning.ComparableVersion;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers version-aware delegate classes per {@link ModType}.
 */
public final class ModVersionDelegateRegistry {

    private record Entry(String modId, Class<? extends IBatchDelegate> delegateClass, String minVersion) {}

    private static final Map<ModType, Map<String, Entry>> REGISTRY = new ConcurrentHashMap<>();

    private ModVersionDelegateRegistry() {}

    public static void register(ModType modType, String modId, String minVersion,
                                Class<? extends IBatchDelegate> delegateClass) {
        REGISTRY.computeIfAbsent(modType, k -> new ConcurrentHashMap<>())
                .put(modId, new Entry(modId, delegateClass, minVersion));
        RsiCore.LOGGER.debug("[RSI-VersionReg] Registered {} for {} >= {}",
                delegateClass.getSimpleName(), modType.id(), minVersion);
    }

    @Nullable
    public static Class<? extends IBatchDelegate> resolve(ModType modType) {
        Map<String, Entry> entries = REGISTRY.get(modType);
        if (entries == null || entries.isEmpty()) return null;

        Entry best = null;
        for (Entry entry : entries.values()) {
            if (VersionRange.isAtLeast(entry.modId, entry.minVersion)) {
                if (best == null || new ComparableVersion(entry.minVersion).compareTo(
                        new ComparableVersion(best.minVersion)) > 0) {
                    best = entry;
                }
            }
        }
        return best != null ? best.delegateClass : null;
    }

    public static int size() {
        int count = 0;
        for (Map<String, Entry> m : REGISTRY.values()) count += m.size();
        return count;
    }
}
