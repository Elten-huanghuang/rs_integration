package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import org.junit.jupiter.api.Test;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PlanRequestServiceTest {
    @Test
    void cancellationStillStopsComputationAfterTerminalPublicationReleasedIdentity() throws Exception {
        try (var service = new PlanRequestService(1, 1)) {
            UUID player = UUID.randomUUID();
            long generation = service.begin(player);
            var field = PlanRequestService.class.getDeclaredField("coordinator");
            field.setAccessible(true);
            var coordinator = (AsyncPlanningCoordinator) field.get(service);
            var snapshot = new PlanningSnapshot(player, generation, 1L,
                    new ResourceLocation("test", "recipe"), Map.of(), Map.of(),
                    new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            AtomicInteger commits = new AtomicInteger();
            coordinator.submit(snapshot, ignored -> {
                started.countDown();
                try { while (true) PlanningThreadContext.throwIfCancelled(); }
                finally { exited.countDown(); }
            }, Runnable::run, ignored -> true, ignored -> commits.incrementAndGet(), ignored -> {});
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertTrue(service.complete(player, generation));
            assertFalse(service.cancel(player, generation));
            assertTrue(exited.await(2, TimeUnit.SECONDS));
            assertEquals(0, coordinator.activeCount());
            assertEquals(0, commits.get());
        }
    }

    @Test
    void capacityIsReleasedOnCompletionAndCancellationWithoutReusingIds() {
        try (var service = new PlanRequestService(1, 1)) {
            UUID player = UUID.randomUUID();
            long first = service.begin(player);
            long second = service.begin(player);
            assertEquals(0L, service.begin(player));
            assertTrue(service.complete(player, first));
            long third = service.begin(player);
            assertTrue(third > second);
            assertTrue(service.cancel(player, second));
            assertFalse(service.isCurrent(player, second));
            assertTrue(service.isCurrent(player, third));
        }
    }

    @Test
    void replacingTheServiceCannotReuseAGenerationForTheSamePlayer() {
        UUID player = UUID.randomUUID();
        long old;
        try (var service = new PlanRequestService(1)) {
            old = service.begin(player, 10L);
        }
        try (var service = new PlanRequestService(1)) {
            long current = service.begin(player, 10L);
            assertTrue(current > old);
            assertFalse(service.complete(player, old));
            assertEquals(current, service.generationForRequest(player, 10L));
        }
    }

    @Test
    void independentGenerationsAreCancelledIndividuallyAndForgetClearsAll() {
        try (PlanRequestService service = new PlanRequestService(1)) {
            UUID player = UUID.randomUUID();
            long first = service.begin(player, 10L);
            assertTrue(service.isCurrent(player, first));
            long second = service.begin(player, 11L);
            assertEquals(10L, service.requestIdForGeneration(player, first));
            assertEquals(first, service.generationForRequest(player, 10L));
            assertEquals(second, service.generationForRequest(player, 11L));
            assertEquals(0L, service.generationForRequest(UUID.randomUUID(), 10L));
            assertTrue(service.isCurrent(player, first));
            assertTrue(service.isCurrent(player, second));
            assertTrue(service.cancel(player, first));
            assertFalse(service.cancel(player, first));
            assertFalse(service.isCurrent(player, first));
            assertTrue(service.isCurrent(player, second));
            service.forget(player);
            assertFalse(service.isCurrent(player, second));
        }
    }
}
