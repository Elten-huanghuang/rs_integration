package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor.PlanningLatencyPhase;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** 有界的服务器线程准入队列，每个预览请求独立排队。 */
public final class TypedPreviewAdmissionQueue {
    public record Request(UUID playerId, long generation, long queuedNanos,
                          Runnable task, Runnable expired, Consumer<Throwable> failed) {
        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(task, "task");
            Objects.requireNonNull(expired, "expired");
            Objects.requireNonNull(failed, "failed");
        }
    }

    public enum OfferResult {
        QUEUED,
        REPLACED,
        FULL
    }

    private final int capacity;
    private final ArrayDeque<PlanningRequestKey> order = new ArrayDeque<>();
    private final Map<PlanningRequestKey, Request> latest = new HashMap<>();
    private Request admitted;
    private long tickStarted;
    private long tickBudgetNanos;

    public TypedPreviewAdmissionQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    public synchronized OfferResult offer(Request request) {
        PlanningRequestKey key = new PlanningRequestKey(request.playerId(), request.generation());
        Request previous = latest.put(key, request);
        if (previous != null) return OfferResult.REPLACED;
        if (latest.size() > capacity) {
            latest.remove(key);
            return OfferResult.FULL;
        }
        order.offer(key);
        return OfferResult.QUEUED;
    }

    public int run(int maximum, long nowNanos, long maxQueueNanos,
                   Predicate<Request> current) {
        return run(maximum, nowNanos, maxQueueNanos, Long.MAX_VALUE, current);
    }

    public int run(int maximum, long nowNanos, long maxQueueNanos, long budgetNanos,
                   Predicate<Request> current) {
        int executed = 0;
        tickStarted = System.nanoTime();
        tickBudgetNanos = budgetNanos;
        Set<PlanningRequestKey> ranThisTick = new HashSet<>();
        while (executed < Math.max(0, maximum) && remainingTickNanos() > 0L) {
            Request request = poll(ranThisTick);
            if (request == null) break;
            if (!current.test(request)) continue;
            if (maxQueueNanos >= 0L && nowNanos - request.queuedNanos() > maxQueueNanos) {
                request.expired().run();
                continue;
            }
            synchronized (this) {
                admitted = request;
            }
            try {
                PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.TYPED_QUEUE_WAIT,
                        nowNanos - request.queuedNanos());
                request.task().run();
            } catch (RuntimeException | LinkageError failure) {
                try {
                    request.failed().accept(failure);
                } catch (RuntimeException | LinkageError ignored) {
                    // A reporting failure must not escape into the server tick.
                }
            } finally {
                synchronized (this) {
                    admitted = null;
                }
            }
            ranThisTick.add(new PlanningRequestKey(request.playerId(), request.generation()));
            executed++;
        }
        return executed;
    }

    public long remainingTickNanos() {
        return Math.max(0L, tickBudgetNanos - (System.nanoTime() - tickStarted));
    }

    public synchronized boolean isAdmitted(UUID playerId, long generation) {
        return admitted != null && admitted.playerId().equals(playerId)
                && admitted.generation() == generation;
    }

    public synchronized int size() {
        return latest.size();
    }

    public synchronized void remove(UUID playerId) {
        latest.keySet().removeIf(key -> key.playerId().equals(playerId));
        order.removeIf(key -> key.playerId().equals(playerId));
    }

    public synchronized void remove(UUID playerId, long generation) {
        PlanningRequestKey key = new PlanningRequestKey(playerId, generation);
        latest.remove(key);
        order.remove(key);
    }

    public synchronized void clear() {
        order.clear();
        latest.clear();
        admitted = null;
    }

    private synchronized Request poll(Set<PlanningRequestKey> ranThisTick) {
        while (!order.isEmpty()) {
            if (ranThisTick.contains(order.peek())) return null;
            PlanningRequestKey key = order.poll();
            Request request = latest.remove(key);
            if (request != null) return request;
        }
        return null;
    }
}
