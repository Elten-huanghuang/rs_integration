package com.huanghuang.rsintegration.storage;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 不可变流体会话快照，amount 使用 mB 的 long。 */
public final class StorageFluidSnapshot {
    private final StorageBackendId backendId;
    private final List<StoredFluid> fluids;
    private final Map<StorageFluidKey, Long> amounts;
    private final Map<ResourceLocation, List<StoredFluid>> fluidsById;
    private final Set<StorageFluidKey> infiniteFluids;

    public StorageFluidSnapshot(
            StorageBackendId backendId,
            List<StoredFluid> fluids
    ) {
        this(backendId, fluids, Set.of());
    }

    public StorageFluidSnapshot(
            StorageBackendId backendId,
            List<StoredFluid> fluids,
            Set<StorageFluidKey> infiniteFluids
    ) {
        this.backendId = Objects.requireNonNull(backendId, "backendId");
        Objects.requireNonNull(fluids, "fluids");
        this.infiniteFluids = Set.copyOf(infiniteFluids);
        if (this.infiniteFluids.stream().anyMatch(key -> !backendId.equals(key.backendId()))) {
            throw new IllegalArgumentException("infinite fluid source belongs to another backend");
        }
        Map<StorageFluidKey, Long> normalized = new LinkedHashMap<>();
        for (StoredFluid fluid : fluids) {
            Objects.requireNonNull(fluid, "fluid");
            if (!backendId.equals(fluid.key().backendId())) {
                throw new IllegalArgumentException(
                        "fluid snapshot contains another backend");
            }
            normalized.merge(
                    fluid.key(), fluid.amount(), StorageFluidSnapshot::saturatedAdd);
        }
        List<StoredFluid> stored = new ArrayList<>(normalized.size());
        Map<ResourceLocation, List<StoredFluid>> byId = new HashMap<>(Math.max(4, normalized.size() * 4 / 3 + 1));
        normalized.forEach((key, amount) -> {
            StoredFluid entry = new StoredFluid(key, amount);
            stored.add(entry);
            byId.computeIfAbsent(key.fluidId(), ignored -> new ArrayList<>(1)).add(entry);
        });
        this.fluids = List.copyOf(stored);
        this.amounts = Collections.unmodifiableMap(normalized);
        this.fluidsById = byId;
    }

    public StorageBackendId backendId() {
        return backendId;
    }

    public List<StoredFluid> fluids() {
        return fluids;
    }

    public Set<StorageFluidKey> infiniteFluids() {
        return infiniteFluids;
    }

    public long countExact(StorageFluidKey key) {
        return amounts.getOrDefault(Objects.requireNonNull(key, "key"), 0L);
    }

    public long availableExact(StorageFluidKey key) {
        return infiniteFluids.contains(key) ? Long.MAX_VALUE : countExact(key);
    }

    public long countMatching(StorageFluidKey template, boolean exactTag) {
        if (exactTag && backendId.equals(template.backendId())) {
            return amounts.getOrDefault(template, 0L);
        }
        List<StoredFluid> bucket = fluidsById.get(template.fluidId());
        if (bucket == null) return 0L;
        long total = 0L;
        for (int i = 0, n = bucket.size(); i < n; i++) {
            StoredFluid fluid = bucket.get(i);
            if (exactTag && !fluid.key().sameTag(template)) continue;
            total = saturatedAdd(total, fluid.amount());
        }
        return total;
    }

    private static long saturatedAdd(long left, long right) {
        return Long.MAX_VALUE - left < right
                ? Long.MAX_VALUE : left + right;
    }
}
