package com.huanghuang.rsintegration.crafting.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 有界请求队列，只合并同一预览的重复入队，不覆盖同玩家的其他预览。 */
public final class DeferredCraftRequestQueue<T> {
    // 大型整合包冷启动时，分片采集可能超过两分钟。只有只读预览可以长时间等待。
    private static final long PREVIEW_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(3);
    private static final long EXECUTION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30);

    public record Entry<T>(UUID playerId, boolean preview, long generation, T payload, long queuedAtNanos) {
        public Entry(UUID playerId, boolean preview, long generation, T payload) {
            this(playerId, preview, generation, payload, System.nanoTime());
        }

        boolean expired(long nowNanos) {
            return nowNanos - queuedAtNanos >= (preview ? PREVIEW_TIMEOUT_NANOS : EXECUTION_TIMEOUT_NANOS);
        }
    }

    private final int capacity;
    private final Deque<Entry<T>> entries = new ArrayDeque<>();

    public DeferredCraftRequestQueue(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    public synchronized boolean offer(Entry<T> request) {
        if (request.preview()) {
            entries.removeIf(existing -> existing.preview()
                    && existing.playerId().equals(request.playerId())
                    && existing.generation() == request.generation());
        }
        if (entries.size() >= capacity) return false;
        entries.addLast(request);
        return true;
    }

    public synchronized Entry<T> poll() {
        return entries.pollFirst();
    }

    /** 无论目录是否就绪，都逐个结束到期请求，避免无限等待或以后意外执行。 */
    public synchronized Entry<T> pollExpired(long nowNanos) {
        var iterator = entries.iterator();
        while (iterator.hasNext()) {
            Entry<T> entry = iterator.next();
            if (entry.expired(nowNanos)) {
                iterator.remove();
                return entry;
            }
        }
        return null;
    }

    public synchronized void removePlayer(UUID playerId) {
        entries.removeIf(request -> request.playerId().equals(playerId));
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized void cancelPreview(UUID playerId, long generation) {
        entries.removeIf(request -> request.preview() && request.playerId().equals(playerId)
                && request.generation() == generation);
    }

    public synchronized int size() {
        return entries.size();
    }
}
