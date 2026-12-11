package com.huanghuang.rsintegration.crafting.progress;
import com.huanghuang.rsintegration.crafting.progress.client.MonitorMaterialSelection;
import com.huanghuang.rsintegration.crafting.progress.model.CraftProgressTiming;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftExecutionClock;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.batch.CraftProgressDeltaPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Result;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.Util;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingProgressConsolidatedTest {
    @Nested
    class CraftExecutionClockTest extends BootstrapTest {
        @Test void pollingAndChangingWaitReasonsDoNotRenewTheProgressClock() {
            var now = new AtomicLong(100L);
            var clock = new CraftExecutionClock(now::get);
            now.set(1_100L);
            assertEquals(new CraftProgressTiming(1_000L, 1_000L), clock.sample(
                    List.of(node(NodeState.READY, Reason.MACHINE_BUSY, 0, 0)), CraftOutputProgress.UNKNOWN, false));
            now.set(61_100L);
            assertEquals(new CraftProgressTiming(61_000L, 61_000L), clock.sample(
                    List.of(node(NodeState.BLOCKED, Reason.WAITING_MATERIALS, 0, 0)), CraftOutputProgress.UNKNOWN, false));
        }

        @Test void dispatchPartialOutputAndCompletionRenewTheClockButSteadyProcessingDoesNot() {
            var now = new AtomicLong();
            var clock = new CraftExecutionClock(now::get);
            var processing = List.of(node(NodeState.RUNNING, Reason.NONE, 0, 2));
            now.set(5_000L);
            assertEquals(0L, clock.sample(processing, CraftOutputProgress.UNKNOWN, false).sinceProgressMillis());
            now.set(15_000L);
            assertEquals(10_000L, clock.sample(processing, CraftOutputProgress.UNKNOWN, false).sinceProgressMillis());
            clock.markProgress();
            now.set(18_000L);
            assertEquals(3_000L, clock.sample(processing, CraftOutputProgress.UNKNOWN, false).sinceProgressMillis());
            now.set(19_000L);
            assertEquals(0L, clock.sample(processing, new CraftOutputProgress(1, 10), false).sinceProgressMillis());
            now.set(20_000L);
            assertEquals(0L, clock.sample(List.of(node(NodeState.RUNNING, Reason.NONE, 2, 0)),
                    new CraftOutputProgress(1, 10), false).sinceProgressMillis());
        }

        @Test void terminalTimesAreFrozenAndMissingDetailsDoNotLookLikeNewWork() {
            var now = new AtomicLong();
            var clock = new CraftExecutionClock(now::get);
            var nodes = List.of(node(NodeState.RUNNING, Reason.NONE, 0, 1));
            clock.sample(nodes, CraftOutputProgress.UNKNOWN, false);
            now.set(1_000L);
            clock.sample(List.of(), CraftOutputProgress.UNKNOWN, false);
            now.set(2_000L);
            assertEquals(2_000L, clock.sample(nodes, CraftOutputProgress.UNKNOWN, false).sinceProgressMillis());
            var ended = clock.sample(nodes, CraftOutputProgress.UNKNOWN, true);
            now.set(90_000L);
            clock.markProgress();
            assertEquals(ended, clock.sample(nodes, CraftOutputProgress.UNKNOWN, true));
        }

        @Test void unknownTimingIsDistinctFromZeroAndInvalidDurationsAreRejected() {
            assertFalse(CraftProgressTiming.UNKNOWN.known());
            assertTrue(new CraftProgressTiming(0, 0).known());
            assertThrows(IllegalArgumentException.class, () -> new CraftProgressTiming(10, 11));
            assertThrows(IllegalArgumentException.class, () -> new CraftProgressTiming(-1, 0));
        }

        private static NodeProgress node(NodeState state, Reason reason, int completed, int running) {
            return new NodeProgress(1, state, "test:recipe", "generic", ItemStack.EMPTY,
                    completed, 10, running, "", reason, "", false);
        }
    }

    @Nested
    class CraftProgressStatusSyncTest extends BootstrapTest {
        @AfterEach
        void clear() { CraftProgressTracker.clear(); }

        @Test
        void openingMonitorAndMissingDeltasForSeveralCraftsSendOnlyOneFullRequest() {
            var sends = new AtomicInteger();
            long now = Util.getMillis();
            CraftProgressTracker.requestStatusSync();
            for (int i = 0; i < 2; i++) {
                UUID id = UUID.randomUUID();
                assertFalse(CraftProgressTracker.onDelta(new CraftProgressDeltaPacket(id, 5,
                        new CraftProgressSnapshot(id, 6, Result.RUNNING, Reason.NONE, 0, 2, 1, null), List.of())));
            }
            CraftProgressTracker.tickStatusSync(now, sends::incrementAndGet);
            assertEquals(1, sends.get());
            CraftProgressTracker.requestStatusSync();
            CraftProgressTracker.tickStatusSync(now + 4_999, sends::incrementAndGet);
            assertEquals(1, sends.get());
            CraftProgressTracker.tickStatusSync(now + 5_000, sends::incrementAndGet);
            assertEquals(2, sends.get());
        }

        @Test
        void staleCraftsSyncWithoutReadingTheUiAndFullReplyPreservesRecentCompletion() {
            var sends = new AtomicInteger();
            UUID running = UUID.randomUUID();
            UUID orphan = UUID.randomUUID();
            UUID done = UUID.randomUUID();
            CraftProgressTracker.onStarted(new CraftStartedPacket(running, 1, true));
            CraftProgressTracker.onStarted(new CraftStartedPacket(orphan, 1, true));
            CraftProgressTracker.onProgress(new CraftProgressSnapshot(done, 1, Result.SUCCEEDED,
                    Reason.NONE, 1, 1, 0, null));
            CraftProgressTracker.tickStatusSync(Util.getMillis() + 5_000, sends::incrementAndGet);
            assertEquals(1, sends.get());

            CraftProgressTracker.retainOnly(List.of(running));
            assertNotNull(CraftProgressTracker.get(running));
            assertNull(CraftProgressTracker.get(orphan));
            assertEquals(Result.SUCCEEDED, CraftProgressTracker.get(done).result());
            CraftProgressTracker.clear();
            assertTrue(CraftProgressTracker.taskSnapshots().isEmpty());
        }
    }

    @Nested
    class MonitorMaterialSelectionTest extends BootstrapTest {
        @Test void switchingAwayAndBackNeverRestoresOldMaterialReplies() {
            var selection = new MonitorMaterialSelection();
            UUID a = UUID.randomUUID(), b = UUID.randomUUID();
            selection.select(a);
            var firstA = selection.poll(active(a, 1), 10);
            selection.select(b);
            assertNull(selection.poll(active(b, 2), 11));
            var firstB = selection.poll(active(b, 2), 510);
            selection.select(a);
            var currentA = selection.poll(active(a, 3), 1_010);
            assertFalse(selection.accept(response(firstA.request(), a, 100)));
            assertFalse(selection.accept(response(firstB.request(), b, 100)));
            assertFalse(selection.accept(response(currentA.request(), b, 100)));
            assertTrue(selection.accept(response(currentA.request(), a, 3)));
            assertFalse(selection.accept(response(currentA.request(), a, 4)));
            assertNull(selection.poll(active(a, 3), 3_000));
        }

        @Test void retryReplacesOutstandingRequestAndPreservesAcceptedRevision() {
            var selection = new MonitorMaterialSelection();
            UUID a = UUID.randomUUID();
            selection.select(a);
            var first = selection.poll(active(a, 1), 0);
            assertTrue(selection.accept(response(first.request(), a, 1)));
            assertNull(selection.poll(active(a, 2), 499));
            var second = selection.poll(active(a, 2), 500);
            assertEquals(1, second.knownRevision());
            assertNull(selection.poll(active(a, 2), 2_499));
            var retry = selection.poll(active(a, 2), 2_500);
            assertFalse(selection.accept(response(second.request(), a, 2)));
            assertFalse(selection.accept(response(retry.request(), a, 1)));
            assertTrue(selection.accept(response(retry.request(), a, 2)));
        }

        private static CraftProgressSnapshot active(UUID id, int revision) {
            return new CraftProgressSnapshot(id, revision, CraftProgressSnapshot.Result.RUNNING,
                    CraftProgressSnapshot.Reason.NONE, 0, 1, 1, null);
        }

        private static MonitorMaterialsResponse response(long request, UUID craft, int revision) {
            return new MonitorMaterialsResponse(request, craft, revision, CraftMaterialView.EMPTY);
        }
    }

}
