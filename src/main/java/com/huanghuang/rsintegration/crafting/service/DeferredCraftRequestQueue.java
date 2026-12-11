package com.huanghuang.rsintegration.crafting.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/** 有界请求队列，只合并同一预览的重复入队，不覆盖同玩家的其他预览。 */
public final class DeferredCraftRequestQueue<T> {
    public record Entry<T>(UUID playerId, boolean preview, long generation, T payload, long queuedAtNanos) {
        public Entry(UUID playerId, boolean preview, long generation, T payload) {
            this(playerId, preview, generation, payload, System.nanoTime());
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
    public synchronized Entry<T> pollExpired(long nowNanos, long timeoutNanos) {
        var iterator = entries.iterator();
        while (iterator.hasNext()) {
            Entry<T> entry = iterator.next();
            if (nowNanos - entry.queuedAtNanos() >= timeoutNanos) {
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
