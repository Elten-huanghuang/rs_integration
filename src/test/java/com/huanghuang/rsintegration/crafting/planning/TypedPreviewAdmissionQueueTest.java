package com.huanghuang.rsintegration.crafting.planning;

import org.junit.jupiter.api.Test;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TypedPreviewAdmissionQueueTest {

    @Test void replacementReleasesOldNativeReservationOutsideQueueLock() {
        var queue = new TypedPreviewAdmissionQueue(1);
        var player = UUID.randomUUID();
        var events = new ArrayList<String>();
        var first = new TypedPreviewAdmissionQueue.Request(player, 1, 0,
                () -> events.add("old"), () -> {}, ignored -> {}, true,
                () -> events.add(Thread.holdsLock(queue) ? "locked" : "released"));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED, queue.offer(first));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.REPLACED,
                queue.offer(request(player, 1, 0, () -> events.add("new"))));
        queue.run(1, 1, 10, ignored -> true);
        assertEquals(List.of("released", "new"), events);
    }

    @Test void rescheduledHeadDoesNotBlockAnotherPlayerInSameTick() {
        var queue = new TypedPreviewAdmissionQueue(3);
        var player = UUID.randomUUID();
        var events = new ArrayList<String>();
        queue.offer(request(player, 1, 0, () -> {
            queue.offer(request(player, 1, 0, () -> events.add("next")));
            queue.offer(request(UUID.randomUUID(), 2, 0, () -> events.add("peer")));
        }));
        queue.run(3, 1, 10, ignored -> true);
        assertEquals(List.of("peer"), events);
        assertEquals(1, queue.size());
    }

    @Test
    void keepsIndependentRequestsForOnePlayer() {
        TypedPreviewAdmissionQueue queue = new TypedPreviewAdmissionQueue(2);
        UUID player = UUID.randomUUID();
        List<String> ran = new ArrayList<>();

        assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED,
                queue.offer(request(player, 1, 0, () -> ran.add("old"))));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED,
                queue.offer(request(player, 2, 1, () -> ran.add("new"))));

        assertEquals(1, queue.run(1, 2, 10, ignored -> true));
        assertEquals(List.of("old"), ran);
        assertEquals(1, queue.run(1, 2, 10, ignored -> true));
        assertEquals(List.of("old", "new"), ran);
    }

    @Test
    void admissionIsVisibleOnlyWhileTaskRuns() {
        TypedPreviewAdmissionQueue queue = new TypedPreviewAdmissionQueue(1);
        UUID player = UUID.randomUUID();
        List<Boolean> admitted = new ArrayList<>();
        queue.offer(request(player, 7, 0,
                () -> admitted.add(queue.isAdmitted(player, 7))));

        queue.run(1, 1, 10, ignored -> true);

        assertEquals(List.of(true), admitted);
        assertFalse(queue.isAdmitted(player, 7));
    }

    @Test
    void continuationsYieldUntilTheNextTickEvenWhenMoreAdmissionsAreAvailable() {
        var queue = new TypedPreviewAdmissionQueue(2);
        var player = UUID.randomUUID();
        var events = new ArrayList<String>();
        queue.offer(request(player, 1, 0, () -> {
            events.add("first slice");
            queue.offer(request(player, 1, 1, () -> events.add("second slice")));
        }));
        queue.offer(request(UUID.randomUUID(), 1, 0, () -> events.add("another player")));
        assertEquals(2, queue.run(8, 1, 10, ignored -> true));
        assertEquals(List.of("first slice", "another player"), events);
        assertEquals(1, queue.run(8, 2, 10, ignored -> true));
        assertEquals(List.of("first slice", "another player", "second slice"), events);
    }

    @Test
    void expiredRequestDoesNotConsumeAdmission() {
        TypedPreviewAdmissionQueue queue = new TypedPreviewAdmissionQueue(2);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<String> events = new ArrayList<>();
        queue.offer(new TypedPreviewAdmissionQueue.Request(first, 1, 0,
                () -> events.add("stale-run"), () -> events.add("expired"),
                ignored -> events.add("failed")));
        queue.offer(request(second, 1, 9, () -> events.add("fresh")));

        assertEquals(1, queue.run(1, 10, 5, ignored -> true));
        assertEquals(List.of("expired", "fresh"), events);
    }

    @Test
    void capacityCountsRequestsAndAllowsSameRequestReplacement() {
        TypedPreviewAdmissionQueue queue = new TypedPreviewAdmissionQueue(1);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertEquals(TypedPreviewAdmissionQueue.OfferResult.QUEUED,
                queue.offer(request(first, 1, 0, () -> {})));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.REPLACED,
                queue.offer(request(first, 1, 0, () -> {})));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.FULL,
                queue.offer(request(first, 2, 0, () -> {})));
        assertEquals(TypedPreviewAdmissionQueue.OfferResult.FULL,
                queue.offer(request(second, 1, 0, () -> {})));
        assertEquals(1, queue.size());
    }

    @Test
    void taskFailureIsReportedWithoutEscapingTheTick() {
        TypedPreviewAdmissionQueue queue = new TypedPreviewAdmissionQueue(1);
        UUID player = UUID.randomUUID();
        List<String> events = new ArrayList<>();
        queue.offer(new TypedPreviewAdmissionQueue.Request(player, 1, 0,
                () -> { throw new IllegalArgumentException("invalid graph"); },
                () -> events.add("expired"),
                failure -> events.add(failure.getMessage())));

        assertEquals(1, queue.run(1, 1, 10, ignored -> true));
        assertEquals(List.of("invalid graph"), events);
        assertFalse(queue.isAdmitted(player, 1));
    }

    @Test
    void nativeAdmissionsShareTickBudgetWithoutBlockingOtherRequests() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var events = new ArrayList<String>();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        queue.offer(nativeRequest(first, 1, 0, () -> {
            events.add("native A1");
            queue.offer(nativeRequest(first, 1, 0, () -> events.add("native A2")));
        }));
        queue.offer(nativeRequest(second, 1, 0, () -> events.add("native B")));
        queue.offer(request(UUID.randomUUID(), 1, 0, () -> events.add("ordinary")));
        assertEquals(2, queue.run(10, 1, 100, ignored -> true));
        assertEquals(List.of("native A1", "ordinary"), events);
        assertEquals(1, queue.run(10, 2, 100, ignored -> true));
        assertEquals(List.of("native A1", "ordinary", "native B"), events);
        assertEquals(1, queue.run(10, 3, 100, ignored -> true));
        assertEquals(List.of("native A1", "ordinary", "native B", "native A2"), events);
    }

    @Test
    void cancelledNativeAdmissionDropsWithoutComputingOrOccupyingTheNativeSlot() {
        var queue = new TypedPreviewAdmissionQueue(2);
        var events = new ArrayList<String>();
        UUID old = UUID.randomUUID();
        queue.offer(new TypedPreviewAdmissionQueue.Request(old, 1, 0,
                () -> events.add("old create"), () -> {}, ignored -> {}, true, () -> events.add("discarded")));
        queue.offer(nativeRequest(UUID.randomUUID(), 1, 0, () -> events.add("new create")));
        assertEquals(1, queue.run(10, 1, 10, request -> !request.playerId().equals(old)));
        assertEquals(List.of("discarded", "new create"), events);
    }

    @Test
    void synchronousNativeTaskCannotBePreemptedButNoOtherWorkRunsAfterItsBudget() {
        var queue = new TypedPreviewAdmissionQueue(2);
        var events = new ArrayList<String>();
        var player = UUID.randomUUID();
        queue.offer(nativeRequest(player, 1, 0, () -> {
            events.add("started");
            // 正确模拟同步调用的不透明阻塞：超过真实剩余 tick 预算后才返回。
            long deadline = System.nanoTime() + queue.remainingTickNanos() + 5_000_000L;
            do {
                LockSupport.parkNanos(Math.max(1L, deadline - System.nanoTime()));
            } while (System.nanoTime() < deadline);
            events.add("returned");
        }));
        queue.offer(request(UUID.randomUUID(), 2, 0, () -> events.add("ordinary")));
        assertEquals(1, queue.run(10, 0, Long.MAX_VALUE, 100_000_000L, ignored -> true));
        assertEquals(List.of("started", "returned"), events);
        assertEquals(1, queue.run(10, 0, Long.MAX_VALUE, ignored -> true));
        assertEquals(List.of("started", "returned", "ordinary"), events);
    }

    @Test
    void nativePreviewConfirmationAndWorkerUseOneActualCreatePermitInFifoOrder() {
        var queue = new TypedPreviewAdmissionQueue(5);
        UUID player = UUID.randomUUID(), another = UUID.randomUUID();
        var events = new ArrayList<String>();
        assertFalse(PatternNativeAdmission.consume());
        Runnable worker = () -> {
            assertTrue(PatternNativeAdmission.consume());
            assertFalse(PatternNativeAdmission.consume(), "native start must not calculate a second task");
            events.add("worker");
        };
        queue.offer(nativeRequest(player, 1, 0L, () -> {
            assertTrue(PatternNativeAdmission.consume());
            events.add("preview");
            queue.offer(nativeRequest(player, 1, 0L, () -> {
                assertTrue(PatternNativeAdmission.consume());
                events.add("preview second group");
            }));
        }));
        queue.offer(nativeRequest(another, 2, 0L, () -> {
            assertTrue(PatternNativeAdmission.consume());
            events.add("confirmation");
        }));
        var handle = queue.enqueueWorker(another, UUID.randomUUID(), worker, () -> events.add("discard"));
        assertNotNull(handle);
        queue.offer(request(player, 3, 0L, () -> {
            assertFalse(PatternNativeAdmission.consume());
            events.add("ordinary");
        }));
        assertEquals(2, queue.run(10, System.nanoTime(), Long.MAX_VALUE, ignored -> true));
        assertEquals(List.of("preview", "ordinary"), events);
        assertFalse(PatternNativeAdmission.consume());
        assertEquals(1, queue.run(10, System.nanoTime(), Long.MAX_VALUE, ignored -> true));
        assertEquals(List.of("preview", "ordinary", "confirmation"), events);
        assertEquals(1, queue.run(10, System.nanoTime(), Long.MAX_VALUE, ignored -> true));
        assertEquals(List.of("preview", "ordinary", "confirmation", "worker"), events);
        assertEquals(1, queue.run(10, System.nanoTime(), Long.MAX_VALUE, ignored -> true));
        assertEquals(List.of("preview", "ordinary", "confirmation", "worker", "preview second group"), events);
        assertFalse(PatternNativeAdmission.consume());
        handle.cancel(); // 已准入的请求不再取消、不再执行。
        assertEquals(0, queue.size());
    }

    @Test
    void workerCancellationExpiryLogoutAndReloadDiscardExactlyOnceWithoutConsumingCreate() {
        var queue = new TypedPreviewAdmissionQueue(3);
        UUID player = UUID.randomUUID();
        var events = new ArrayList<String>();
        UUID nonce = UUID.randomUUID();
        var cancelled = queue.enqueueWorker(player, nonce, () -> events.add("unexpected"),
                () -> events.add("cancel"));
        assertNotNull(cancelled);
        assertNull(queue.enqueueWorker(player, nonce, () -> {}, () -> events.add("duplicate")));
        cancelled.cancel();
        cancelled.cancel();
        queue.enqueueWorker(player, UUID.randomUUID(), () -> events.add("unexpected"),
                () -> events.add("expire"));
        assertEquals(0, queue.run(10, System.nanoTime() + 1_000_000L, 0L, ignored -> true));
        queue.enqueueWorker(player, UUID.randomUUID(), () -> events.add("unexpected"),
                () -> events.add("logout"));
        queue.remove(player);
        queue.enqueueWorker(player, UUID.randomUUID(), () -> events.add("unexpected"),
                () -> events.add("reload"));
        queue.clear();
        assertEquals(List.of("cancel", "expire", "logout", "reload"), events);
        assertEquals(0, queue.size());
        assertFalse(PatternNativeAdmission.consume());
    }

    private static TypedPreviewAdmissionQueue.Request nativeRequest(UUID player, long generation,
                                                                     long now, Runnable task) {
        return new TypedPreviewAdmissionQueue.Request(player, generation, now, task, () -> {}, ignored -> {}, true, () -> {});
    }

    private static TypedPreviewAdmissionQueue.Request request(
            UUID player, long generation, long queuedNanos, Runnable task) {
        return new TypedPreviewAdmissionQueue.Request(
                player, generation, queuedNanos, task, () -> {}, ignored -> {});
    }

    @Test
    void expandedGraceDoesNotDelayAnImmediatelyAvailableRequest() {
        var queue = new TypedPreviewAdmissionQueue(32);
        var events = new ArrayList<String>();
        queue.offer(request(UUID.randomUUID(), 1, 0, () -> events.add("ran")));
        long grace = com.huanghuang.rsintegration.config.RSIntegrationConfig
                .DEFAULT_CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS * 1_000_000L;
        assertEquals(1, queue.run(1, 0, grace, ignored -> true));
        assertEquals(List.of("ran"), events);
    }

    @Test
    void defaultGraceCanAdmitFullQueueAtOneRequestPerFiftyMillisecondTick() {
        assertEquals(List.of(20, 12), runBurst(1_000));
        assertEquals(List.of(32, 0), runBurst(com.huanghuang.rsintegration.config.RSIntegrationConfig
                .DEFAULT_CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS));
    }

    private static List<Integer> runBurst(int graceMillis) {
        var queue = new TypedPreviewAdmissionQueue(32);
        var ran = new java.util.concurrent.atomic.AtomicInteger();
        var expired = new java.util.concurrent.atomic.AtomicInteger();
        for (int index = 0; index < 32; index++) {
            queue.offer(new TypedPreviewAdmissionQueue.Request(UUID.randomUUID(), 1, 0,
                    ran::incrementAndGet, expired::incrementAndGet,
                    failure -> { throw new AssertionError(failure); }));
        }
        for (int tick = 1; tick <= 32; tick++) {
            queue.run(1, tick * 50_000_000L, graceMillis * 1_000_000L, ignored -> true);
        }
        return List.of(ran.get(), expired.get());
    }
}
