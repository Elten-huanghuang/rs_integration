package com.huanghuang.rsintegration.feature.doll.mob.client;

import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 限制缓存容量及每刻新建开销，避免同屏种类超出容量时反复构造实体。 */
final class MobModelPreviewCache<T> {
    private final int capacity;
    private final int creationsPerTick;
    private final Map<ResourceLocation, T> entries = new LinkedHashMap<>(32, .75F, true);
    private long lastTick = Long.MIN_VALUE;
    private int attempts;

    MobModelPreviewCache(int capacity, int creationsPerTick) {
        this.capacity = capacity;
        this.creationsPerTick = creationsPerTick;
    }

    @Nullable
    T get(ResourceLocation id, long tick, Supplier<T> factory) {
        T cached = entries.get(id);
        if (cached != null) return cached;
        if (tick != lastTick) {
            lastTick = tick;
            attempts = 0;
        }
        if (attempts >= creationsPerTick) return null;
        attempts++;
        T created = factory.get();
        if (created != null) {
            entries.put(id, created);
            if (entries.size() > capacity) entries.remove(entries.keySet().iterator().next());
        }
        return created;
    }

    void remove(ResourceLocation id) { entries.remove(id); }

    void clear() {
        entries.clear();
        lastTick = Long.MIN_VALUE;
        attempts = 0;
    }
}
