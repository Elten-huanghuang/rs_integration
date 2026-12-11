package com.huanghuang.rsintegration.crafting.service;

import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.function.Consumer;

/** 目录 warm-up 与执行请求的有界队列，不包含规划或执行业务。 */
public final class CraftRequestQueues {
    public static final long CATALOG_TIMEOUT_NANOS = 30_000_000_000L;
    private static final int MAX_WARM_UP_REQUESTS = 128;
    private static final int MAX_EXECUTION_REQUESTS = 64;

    private static final DeferredCraftRequestQueue<Consumer<ServerPlayer>> WARM_UP =
            new DeferredCraftRequestQueue<>(MAX_WARM_UP_REQUESTS);
    private static final DeferredCraftRequestQueue<Consumer<ServerPlayer>> EXECUTION =
            new DeferredCraftRequestQueue<>(MAX_EXECUTION_REQUESTS);

    private CraftRequestQueues() {}

    public static boolean offerWarmUp(
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request) {
        return WARM_UP.offer(request);
    }

    public static boolean offerExecution(
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request) {
        return EXECUTION.offer(request);
    }

    public static DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> pollWarmUp() {
        return WARM_UP.poll();
    }

    public static DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> pollExecution() {
        return EXECUTION.poll();
    }

    public static DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> pollExpiredWarmUp(
            long nowNanos) {
        return WARM_UP.pollExpired(nowNanos, CATALOG_TIMEOUT_NANOS);
    }

    public static DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> pollExpiredExecution(
            long nowNanos) {
        return EXECUTION.pollExpired(nowNanos, CATALOG_TIMEOUT_NANOS);
    }

    public static int warmUpSize() {
        return WARM_UP.size();
    }

    public static int executionSize() {
        return EXECUTION.size();
    }

    public static void removePlayer(UUID playerId) {
        WARM_UP.removePlayer(playerId);
        EXECUTION.removePlayer(playerId);
    }

    public static void clear() {
        WARM_UP.clear();
        EXECUTION.clear();
    }

    public static void cancelPreview(UUID playerId, long generation) {
        WARM_UP.cancelPreview(playerId, generation);
    }
}
