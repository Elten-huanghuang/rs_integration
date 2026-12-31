package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;

/**
 * 服务端瞬态 Vis（centivis）缓冲注册表，按 RS {@link INetwork} 隔离。
 *
 * <p>仅用于共振 Vis 中继跨维度桥接充能灵气节点；不落盘持久化，
 * 并在服务器停止时由 {@link #clearAll()} 显式清空。</p>
 */
public final class ResonantVisBufferRegistry {
    private static final int DEFAULT_BUFFER_CAPACITY_PER_PRIMAL = 500;
    private static final Object LOCK = new Object();
    private static final Map<INetwork, Map<ResourceLocation, Integer>> BUFFERS = new WeakHashMap<>();

    private ResonantVisBufferRegistry() {}

    public static Map<ResourceLocation, Integer> snapshot(@Nullable INetwork network) {
        if (network == null) return Map.of();
        synchronized (LOCK) {
            Map<ResourceLocation, Integer> pool = BUFFERS.get(network);
            if (pool == null || pool.isEmpty()) return Map.of();
            return Collections.unmodifiableMap(new TreeMap<>(pool));
        }
    }

    public static int stored(@Nullable INetwork network, @Nullable ResourceLocation primalId) {
        if (network == null || primalId == null) return 0;
        synchronized (LOCK) {
            Map<ResourceLocation, Integer> pool = BUFFERS.get(network);
            return pool == null ? 0 : Math.max(0, pool.getOrDefault(primalId, 0));
        }
    }

    public static int totalStored(@Nullable INetwork network) {
        if (network == null) return 0;
        synchronized (LOCK) {
            Map<ResourceLocation, Integer> pool = BUFFERS.get(network);
            if (pool == null || pool.isEmpty()) return 0;
            long total = 0L;
            for (int value : pool.values()) {
                if (value > 0) total += value;
            }
            return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
        }
    }

    public static int capacityPerPrimal() {
        if (RSIntegrationConfig.COMMON_SPEC != null
                && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                && RSIntegrationConfig.THAUMCRAFT_VIS_RELAY_BUFFER_CENTIVIS != null) {
            return Math.max(1, RSIntegrationConfig.THAUMCRAFT_VIS_RELAY_BUFFER_CENTIVIS.get());
        }
        return DEFAULT_BUFFER_CAPACITY_PER_PRIMAL;
    }

    public static int insert(@Nullable INetwork network, @Nullable ResourceLocation primalId,
                             int centivis, boolean simulate) {
        if (network == null || primalId == null || centivis <= 0) return 0;
        int cap = capacityPerPrimal();
        synchronized (LOCK) {
            Map<ResourceLocation, Integer> pool = BUFFERS.get(network);
            int current = pool == null ? 0 : Math.max(0, pool.getOrDefault(primalId, 0));
            int space = Math.max(0, cap - current);
            int accepted = Math.min(centivis, space);
            if (accepted <= 0) return 0;
            if (!simulate) {
                if (pool == null) {
                    pool = new TreeMap<>();
                    BUFFERS.put(network, pool);
                }
                pool.put(primalId, current + accepted);
            }
            return accepted;
        }
    }

    public static int extract(@Nullable INetwork network, @Nullable ResourceLocation primalId,
                              int centivis, boolean simulate) {
        if (network == null || primalId == null || centivis <= 0) return 0;
        synchronized (LOCK) {
            Map<ResourceLocation, Integer> pool = BUFFERS.get(network);
            if (pool == null) return 0;
            int current = Math.max(0, pool.getOrDefault(primalId, 0));
            int taken = Math.min(centivis, current);
            if (taken <= 0) return 0;
            if (!simulate) {
                int remaining = current - taken;
                if (remaining <= 0) {
                    pool.remove(primalId);
                    if (pool.isEmpty()) BUFFERS.remove(network);
                } else {
                    pool.put(primalId, remaining);
                }
            }
            return taken;
        }
    }

    public static void clearAll() {
        synchronized (LOCK) {
            BUFFERS.clear();
        }
    }
}
