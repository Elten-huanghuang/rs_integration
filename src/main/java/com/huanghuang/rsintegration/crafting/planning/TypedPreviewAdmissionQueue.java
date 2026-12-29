package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor.PlanningLatencyPhase;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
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
                          Runnable task, Runnable expired, Consumer<Throwable> failed,
                          boolean nativePreview, Runnable discarded, @Nullable UUID workerNonce) {
        public Request(UUID playerId, long generation, long queuedNanos, Runnable task,
                       Runnable expired, Consumer<Throwable> failed) {
            this(playerId, generation, queuedNanos, task, expired, failed, false, () -> {}, null);
        }

        public Request(UUID playerId, long generation, long queuedNanos, Runnable task,
                       Runnable expired, Consumer<Throwable> failed, boolean nativePreview, Runnable discarded) {
            this(playerId, generation, queuedNanos, task, expired, failed, nativePreview, discarded, null);
        }

        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(task, "task");
            Objects.requireNonNull(expired, "expired");
            Objects.requireNonNull(failed, "failed");
            Objects.requireNonNull(discarded, "discarded");
            if (workerNonce != null && (!nativePreview || generation != 0L)) {
                throw new IllegalArgumentException("invalid native worker admission");
            }
        }
    }

    public enum OfferResult {
        QUEUED,
        REPLACED,
        FULL
    }

    private record QueueKey(UUID playerId, long generation, @Nullable UUID workerNonce) {
        static QueueKey of(Request request) {
            return new QueueKey(request.playerId(), request.generation(), request.workerNonce());
        }
    }

    private final int capacity;
    private final ArrayDeque<QueueKey> order = new ArrayDeque<>();
    private final Map<QueueKey, Request> latest = new HashMap<>();
    private Request admitted;
    private long tickStarted;
    private long tickBudgetNanos;

    public TypedPreviewAdmissionQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    public OfferResult offer(Request request) {
        Request previous;
        synchronized (this) {
            QueueKey key = QueueKey.of(request);
            previous = latest.get(key);
            if (previous != null && request.workerNonce() != null) return OfferResult.FULL;
            if (previous == null && latest.size() >= capacity) return OfferResult.FULL;
            latest.put(key, request);
            if (previous == null) {
                order.offer(key);
                return OfferResult.QUEUED;
            }
        }
        if (previous != request) notifyDiscarded(previous);
        return OfferResult.REPLACED;
    }

    @Nullable
    public PatternNativeAdmission.Handle enqueueWorker(UUID player, UUID nonce, Runnable admitted, Runnable discarded) {
        Objects.requireNonNull(nonce, "nonce");
        var request = new Request(player, 0L, System.nanoTime(), admitted, discarded,
                failure -> discarded.run(), true, discarded, nonce);
        if (offer(request) != OfferResult.QUEUED) return null;
        return () -> discard(QueueKey.of(request), request);
    }

    public int run(int maximum, long nowNanos, long maxQueueNanos,
                   Predicate<Request> current) {
        return run(maximum, nowNanos, maxQueueNanos, Long.MAX_VALUE, current);
    }

    public int run(int maximum, long nowNanos, long maxQueueNanos, long budgetNanos,
                   Predicate<Request> current) {
        int executed = 0;
        boolean nativeAdmitted = false;
        tickStarted = System.nanoTime();
        tickBudgetNanos = budgetNanos;
        Set<QueueKey> ranThisTick = new HashSet<>();
        while (executed < Math.max(0, maximum) && remainingTickNanos() > 0L) {
            Request request = nativeAdmitted ? pollOrdinary(ranThisTick) : poll(ranThisTick);
            if (request == null) break;
            if (!current.test(request)) {
                if (request.nativePreview()) notifyDiscarded(request);
                else request.discarded().run();
                continue;
            }
            if (maxQueueNanos >= 0L && nowNanos - request.queuedNanos() > maxQueueNanos) {
                try {
                    request.expired().run();
                } catch (RuntimeException | LinkageError failure) {
                    if (request.nativePreview()) notifyDiscarded(request);
                    else throw failure;
                }
                continue;
            }
            synchronized (this) {
                admitted = request;
            }
            nativeAdmitted |= request.nativePreview();
            try {
                PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.TYPED_QUEUE_WAIT,
                        nowNanos - request.queuedNanos());
                if (request.nativePreview()) runNative(request);
                else request.task().run();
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
            ranThisTick.add(QueueKey.of(request));
            executed++;
        }
        return executed;
    }

    private void runNative(Request request) {
        long started = System.nanoTime();
        try (var slot = PatternNativeAdmission.openSlot()) {
            try {
                request.task().run();
            } finally {
                if (slot.consumed()) {
                    long elapsed = System.nanoTime() - started;
                    long calculation = slot.calculationNanos();
                    PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.NATIVE_PATTERN_CREATE,
                            calculation >= 0L ? calculation : elapsed);
                    if (elapsed > 50_000_000L) {
                        RsiCore.LOGGER.warn("[RSI-pattern] Native admission exceeded a server tick: createMs={} totalMs={} worker={}",
                                calculation < 0L ? -1L : calculation / 1_000_000L, elapsed / 1_000_000L,
                                request.workerNonce() != null);
                    }
                }
            }
        }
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

    public void remove(UUID playerId) {
        List<Request> removed = new ArrayList<>();
        synchronized (this) {
            latest.entrySet().removeIf(entry -> {
                if (!entry.getKey().playerId().equals(playerId)) return false;
                removed.add(entry.getValue());
                return true;
            });
            order.removeIf(key -> key.playerId().equals(playerId));
        }
        removed.forEach(TypedPreviewAdmissionQueue::notifyDiscarded);
    }

    public void remove(UUID playerId, long generation) {
        discard(new QueueKey(playerId, generation, null), null);
    }

    private void discard(QueueKey key, @Nullable Request expected) {
        Request removed;
        synchronized (this) {
            removed = latest.get(key);
            if (removed == null || expected != null && expected != removed) return;
            latest.remove(key);
            order.remove(key);
        }
        notifyDiscarded(removed);
    }

    public void clear() {
        List<Request> removed;
        synchronized (this) {
            removed = List.copyOf(latest.values());
            order.clear();
            latest.clear();
            admitted = null;
        }
        removed.forEach(TypedPreviewAdmissionQueue::notifyDiscarded);
    }

    private static void notifyDiscarded(Request request) {
        if (!request.nativePreview()) return;
        try {
            request.discarded().run();
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.error("[RSI-pattern] Native admission discard failed", failure);
        }
    }

    /** 原生同步计算不可抢占：每 tick 只准入一次，后面的普通切片仍可使用剩余预算。 */
    private synchronized Request pollOrdinary(Set<QueueKey> ranThisTick) {
        // 原地跳过本 tick 不能运行的原生任务，保留它们之间的 FIFO 次序。
        var pending = order.iterator();
        while (pending.hasNext()) {
            QueueKey key = pending.next();
            Request request = latest.get(key);
            if (request == null) {
                pending.remove();
                continue;
            }
            if (request.nativePreview() || ranThisTick.contains(key)) continue;
            pending.remove();
            latest.remove(key);
            return request;
        }
        return null;
    }

    private synchronized Request poll(Set<QueueKey> ranThisTick) {
        for (int left = order.size(); left > 0; left--) {
            QueueKey key = order.poll();
            if (ranThisTick.contains(key)) {
                order.offer(key);
                continue;
            }
            Request request = latest.remove(key);
            if (request != null) return request;
        }
        return null;
    }
}
