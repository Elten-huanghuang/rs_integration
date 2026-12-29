package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestKey;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatternPreviewRuntimeTest extends BootstrapTest {
    private static final long AGE = 1_000_000_000L;

    @Test
    void consumedConfirmationsShareNativePreviewMemoryAndReleaseOnEveryLifecycleExit() {
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var max = PatternPreviewRuntime.MAX_BATCH_WEIGHT;
        var keys = new ArrayList<PlanningRequestKey>();
        for (int i = 0; i < 4; i++) {
            var key = new PlanningRequestKey(i == 0 ? stamp.player() : UUID.randomUUID(), i + 1L);
            keys.add(key);
            assertNotNull(jobs.reserveConfirmation(key, max));
        }
        assertEquals(PatternPreviewRuntime.MAX_GLOBAL_WEIGHT, jobs.retainedWeight());
        assertNull(jobs.reserveConfirmation(new PlanningRequestKey(UUID.randomUUID(), 7L), 1L));
        var errors = new ArrayList<IntegrationDiagnostic>();
        var queue = new TypedPreviewAdmissionQueue(2);
        var next = ticket(stamp, 8, 17, 1, 1);
        jobs.submit(queue, next, () -> true, () -> null, ignored -> Map.of(),
                ignored -> fail("must not publish"), errors::add, 0L, AGE, () -> 0L);
        assertEquals(IntegrationDiagnosticCode.PLANNER_BUSY, errors.get(0).code());
        assertEquals(0, queue.size());

        jobs.remove(keys.get(0).playerId(), keys.get(0).generation()); // preview close/confirmation cancellation
        jobs.removePlayer(keys.get(1).playerId()); // logout
        assertEquals(2 * max, jobs.retainedWeight());
        var reservation = jobs.reserveConfirmation(new PlanningRequestKey(UUID.randomUUID(), 9L), max - 1000L);
        assertNotNull(reservation);
        var small = new NativePatternPreview(NativePatternPreview.Status.OK,
                List.of(), 0, Map.of(), true, 1L);
        assertTrue(reservation.retain(small));
        assertTrue(reservation.retain(small));
        assertTrue(reservation.retain(small)); // 3 * 256 <= 1000 additional bytes
        assertFalse(reservation.retain(small));
        assertEquals(3 * max - 1000L + 3 * 256L, jobs.retainedWeight());
        reservation.release();
        reservation.release(); // expiry/failure and callback finally may both release
        assertEquals(2 * max, jobs.retainedWeight());
        jobs.clear(); // reload/shutdown
        assertEquals(0L, jobs.retainedWeight());
        assertFalse(reservation.active());
    }

    @Test
    void thirtyTwoGroupsAndDuplicateSubmissionComputeExactlyOncePerGroupThenVerifyCombinedStock() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var ticket = ticket(stamp, 1, 7, 32, 1);
        var access = mock(PatternRequest.class);
        when(access.stamp()).thenReturn(stamp);
        var iron = FrozenKey.item(new ItemStack(Items.IRON_INGOT));
        when(access.preview(any(PatternTarget.class), anyLong())).thenReturn(new NativePatternPreview(
                NativePatternPreview.Status.OK, List.of(), 0, Map.of(iron, 3L), true, 1L));
        when(access.readStock(Set.of(iron))).thenReturn(Map.of(iron, 100L));
        when(access.simulateStock(Map.of(iron, 96L))).thenReturn(Map.of(iron, 96L));
        AtomicLong clock = new AtomicLong();
        var batches = new ArrayList<PatternPreviewBatch>();
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, ticket, () -> true, () -> access, ignored -> Map.of(),
                batches::add, errors::add, 0, AGE, clock::get);
        // 重复收包/展开不重建批次，也不覆盖已累计的结果。
        for (int i = 0; i < 32; i++) {
            jobs.submit(queue, ticket, () -> true, () -> access, ignored -> Map.of(),
                    ignored -> fail("duplicate completion"), errors::add, 0, AGE, clock::get);
            assertEquals(1, jobs.size());
            assertEquals(1, queue.run(10, clock.get(), AGE, ignored -> true));
            verify(access, times(i + 1)).preview(any(PatternTarget.class), anyLong());
            clock.addAndGet(1_000);
        }
        assertEquals(1, batches.size());
        assertEquals(32, batches.get(0).entries().size());
        assertEquals(PatternBatchStock.Status.VERIFIED, batches.get(0).stock().status());
        assertFalse(batches.get(0).incomplete());
        assertTrue(errors.isEmpty());
        assertEquals(0, jobs.size());
        assertEquals(0, queue.size());
        verify(access, times(1)).readStock(Set.of(iron));
        verify(access, times(1)).simulateStock(Map.of(iron, 96L));
    }

    @Test
    void closeAndQuantityChangeNeverDispatchOldGeneration() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var first = ticket(stamp, 1, 4, 2, 1);
        var newest = ticket(stamp, 2, 5, 1, 17);
        var access = mock(PatternRequest.class);
        when(access.stamp()).thenReturn(stamp);
        when(access.preview(any(PatternTarget.class), anyLong())).thenReturn(ok());
        when(access.readStock(anySet())).thenReturn(Map.of());
        var completed = new ArrayList<PatternPreviewBatch>();
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, first, () -> true, () -> access, ignored -> Map.of(),
                completed::add, errors::add, 0, AGE, () -> 0L);
        jobs.remove(stamp.player(), first.key().generation());
        queue.remove(stamp.player(), first.key().generation());
        jobs.submit(queue, newest, () -> true, () -> access, ignored -> Map.of(),
                completed::add, errors::add, 0, AGE, () -> 0L);
        assertEquals(1, queue.run(10, 0, AGE, ignored -> true));
        verify(access).preview(newest.probes().get(0).target(), 17L);
        verify(access, times(1)).preview(any(PatternTarget.class), anyLong());
        assertEquals(1, completed.size());
        assertTrue(errors.isEmpty());
    }

    @Test
    void crossGenerationRequestIdReuseRejectsDifferentQuantityWithoutSecondNativeCalculation() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var ticket = ticket(stamp, 1, 4, 1, 1);
        var conflicting = ticket(stamp, 2, 4, 1, 2);
        var access = mock(PatternRequest.class);
        when(access.stamp()).thenReturn(stamp);
        when(access.preview(any(PatternTarget.class), anyLong())).thenReturn(ok());
        when(access.readStock(anySet())).thenReturn(Map.of());
        var errors = new ArrayList<IntegrationDiagnostic>();
        var batches = new ArrayList<PatternPreviewBatch>();
        jobs.submit(queue, ticket, () -> true, () -> access, ignored -> Map.of(), batches::add,
                errors::add, 0, AGE, () -> 0L);
        jobs.submit(queue, conflicting, () -> true, () -> access, ignored -> Map.of(), batches::add,
                errors::add, 0, AGE, () -> 0L);
        assertEquals(1, errors.size());
        assertEquals(IntegrationDiagnosticCode.STALE_PLAN, errors.get(0).code());
        assertEquals(1, queue.run(10, 0, AGE, ignored -> true));
        verify(access, times(1)).preview(any(PatternTarget.class), anyLong());
        assertEquals(1, batches.size());
    }

    @Test
    void changedAuthorityDuringSynchronousCalculationDiscardsResultBeforePublication() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var ticket = ticket(stamp, 1, 4, 2, 1);
        var original = mock(PatternRequest.class);
        var replaced = mock(PatternRequest.class);
        when(original.stamp()).thenReturn(stamp);
        when(replaced.stamp()).thenReturn(new PatternStamp(stamp.reference(), stamp.player(),
                PatternStamp.Mode.AUTHORIZED, stamp.version() + 1, stamp.configVersion()));
        var currentAccess = new AtomicReference<>(original);
        when(original.preview(any(PatternTarget.class), anyLong())).thenAnswer(invocation -> {
            currentAccess.set(replaced);
            return ok();
        });
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, ticket, () -> true, currentAccess::get, ignored -> Map.of(),
                ignored -> fail("stale preview published"), errors::add, 0, AGE, () -> 0L);
        assertEquals(1, queue.run(10, 0, AGE, ignored -> true));
        assertEquals(0, queue.size());
        assertEquals(0, jobs.size());
        assertEquals(IntegrationDiagnosticCode.STALE_PLAN, errors.get(0).code());
        verify(original, never()).readStock(anySet());
        verify(replaced, never()).preview(any(PatternTarget.class), anyLong());
    }

    @Test
    void absoluteExpiryAfterNonPreemptibleCalculationCannotPublish() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var access = mock(PatternRequest.class);
        var clock = new AtomicLong();
        when(access.stamp()).thenReturn(stamp);
        when(access.preview(any(PatternTarget.class), anyLong())).thenAnswer(invocation -> {
            clock.set(AGE + 1L);
            return ok();
        });
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, ticket(stamp, 1, 7, 1, 1), () -> true, () -> access, ignored -> Map.of(),
                ignored -> fail("expired preview published"), errors::add, 0, AGE, clock::get);
        assertEquals(1, queue.run(10, 0, AGE, ignored -> true));
        assertEquals(0, jobs.size());
        assertEquals(IntegrationDiagnosticCode.PLANNER_BUSY, errors.get(0).code());
        verify(access, never()).readStock(anySet());
    }

    @Test
    void slowNativeGroupRetainsOnlyExplicitPartialPreviewAndStopsFurtherGroups() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var access = mock(PatternRequest.class);
        var clock = new AtomicLong();
        when(access.stamp()).thenReturn(stamp);
        when(access.preview(any(PatternTarget.class), anyLong())).thenAnswer(invocation -> {
            clock.addAndGet(60_000_000L);
            return ok();
        });
        var batches = new ArrayList<PatternPreviewBatch>();
        jobs.submit(queue, ticket(stamp, 1, 7, 2, 1), () -> true, () -> access, ignored -> Map.of(),
                batches::add, diagnostic -> fail(diagnostic.toString()), 0, AGE, clock::get);
        assertEquals(1, queue.run(10, 0, AGE, ignored -> true));
        assertEquals(1, batches.size());
        assertTrue(batches.get(0).incomplete());
        assertEquals(1, batches.get(0).entries().size());
        assertEquals(PatternBatchStock.Status.UNKNOWN, batches.get(0).stock().status());
        verify(access, times(1)).preview(any(PatternTarget.class), anyLong());
        verify(access, never()).simulateStock(anyMap());
    }

    @Test
    void fullQueueAndLifecycleClearReleaseAllBatchState() {
        var queue = new TypedPreviewAdmissionQueue(1);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var access = mock(PatternRequest.class);
        when(access.stamp()).thenReturn(stamp);
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, ticket(stamp, 1, 7, 2, 1), () -> true, () -> access, ignored -> Map.of(),
                ignored -> fail("should not publish"), errors::add, 0, AGE, () -> 0L);
        jobs.submit(queue, ticket(stamp, 2, 8, 1, 1), () -> true, () -> access, ignored -> Map.of(),
                ignored -> fail("full queue"), errors::add, 0, AGE, () -> 0L);
        assertEquals(1, jobs.size());
        assertEquals(IntegrationDiagnosticCode.PLANNER_BUSY, errors.get(0).code());
        jobs.clear();
        queue.clear();
        assertEquals(0, jobs.size());
        assertEquals(0, queue.size());
        verify(access, never()).preview(any(PatternTarget.class), anyLong());
    }

    @Test
    void hugeFrozenTargetCannotBypassByteBudgetWithEmptyOrdinaryAccount() {
        var queue = new TypedPreviewAdmissionQueue(4);
        var jobs = new PatternPreviewRuntime.Jobs();
        var stamp = stamp();
        var ordinary = new PatternInitialUse(stamp, MaterialSourceSelection.ALL, Map.of(),
                PatternInitialUse.Detail.NONE);
        var stack = new ItemStack(Items.IRON_INGOT);
        stack.getOrCreateTag().putByteArray("oversized", new byte[(int) PatternPreviewRuntime.MAX_BATCH_WEIGHT]);
        var target = PatternTarget.of(stack);
        assertTrue(target.estimatedBytes() > PatternPreviewRuntime.MAX_BATCH_WEIGHT);
        var ticket = new PatternPreviewRuntime.Ticket(new PlanningRequestKey(stamp.player(), 1), 7, 1,
                stamp, ResourceLocation.parse("test:recipe"), PlanningPreferences.empty(), Map.of(),
                "binding", List.of(new PatternPreviewRuntime.Probe(target, 1)), ordinary, false, 512L);
        var access = mock(PatternRequest.class);
        var errors = new ArrayList<IntegrationDiagnostic>();
        jobs.submit(queue, ticket, () -> true, () -> access, ignored -> Map.of(),
                ignored -> fail("oversized batch"), errors::add, 0, AGE, () -> 0L);
        assertEquals(0, jobs.size());
        assertEquals(0, queue.size());
        assertEquals(IntegrationDiagnosticCode.PLANNER_BUSY, errors.get(0).code());
        verifyNoInteractions(access);
    }

    private static NativePatternPreview ok() {
        return new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, Map.of(), true, 1L);
    }

    private static PatternStamp stamp() {
        return new PatternStamp(new StorageReference(new StorageBackendId("refinedstorage"), "test"),
                UUID.randomUUID(), PatternStamp.Mode.AUTHORIZED, 1L, 1L);
    }

    private static PatternPreviewRuntime.Ticket ticket(PatternStamp stamp, long generation, long requestId,
                                                       int groups, long amount) {
        List<PatternPreviewRuntime.Probe> probes = new ArrayList<>();
        for (int i = 0; i < groups; i++) {
            var stack = new ItemStack(Items.IRON_INGOT);
            stack.getOrCreateTag().putInt("variant", i);
            probes.add(new PatternPreviewRuntime.Probe(PatternTarget.of(stack), amount));
        }
        var ordinary = new PatternInitialUse(stamp, MaterialSourceSelection.ALL, Map.of(),
                PatternInitialUse.Detail.NONE);
        return new PatternPreviewRuntime.Ticket(new PlanningRequestKey(stamp.player(), generation), requestId,
                1, stamp, ResourceLocation.parse("test:recipe"), PlanningPreferences.empty(), Map.of(),
                "binding", probes, ordinary, false, 512L);
    }
}
