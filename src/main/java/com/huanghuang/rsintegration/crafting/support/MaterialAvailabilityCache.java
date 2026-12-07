package com.huanghuang.rsintegration.crafting.support;

import com.huanghuang.rsintegration.crafting.model.StackKey;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 同一 tick 内共用的库存快照缓存；查询与写回各自独立。 */
public final class MaterialAvailabilityCache {
    private static final Map<String, Map<StackKey, Long>> cache = new ConcurrentHashMap<>();
    private static final Object cacheLock = new Object();
    private static volatile int lastTick = -1;

    private MaterialAvailabilityCache() {}

    public static Map<StackKey, Long> get(String key, int tick) {
        rotate(tick);
        return cache.get(key);
    }

    public static void replace(String key, Map<StackKey, Long> counts) {
        cache.put(key, counts);
    }

    public static void store(String key, Map<StackKey, Long> counts) {
        cache.putIfAbsent(key, counts);
    }

    public static void invalidate(UUID playerId) {
        String prefix = playerId + ":";
        cache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    private static void rotate(int currentTick) {
        if (currentTick == lastTick) return;
        synchronized (cacheLock) {
            if (currentTick != lastTick) {
                cache.clear();
                lastTick = currentTick;
            }
        }
    }
}
