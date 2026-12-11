package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelMouseHandler;
import com.huanghuang.rsintegration.feature.sidepanel.client.SyncHandler;
import com.huanghuang.rsintegration.feature.sidepanel.model.DisplayListManager;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class FeatureSidepanelConsolidatedTest {
    @Nested
    class AtomicBatchQueueTest {

        @Test
        void drainRemovesOnlyCurrentBatch() {
            AtomicBatchQueue<String, Integer> queue = new AtomicBatchQueue<>();
            queue.add("player", 1);
            queue.add("player", 2);

            assertEquals(List.of(1, 2), queue.drain("player"));
            assertTrue(queue.drain("player").isEmpty());

            queue.add("player", 3);
            assertEquals(List.of(3), queue.drain("player"));
        }

        @Test
        void queuesAreIndependentAndClearable() {
            AtomicBatchQueue<String, Integer> queue = new AtomicBatchQueue<>();
            queue.add("a", 1);
            queue.add("b", 2);
            queue.clear("a");

            assertTrue(queue.drain("a").isEmpty());
            assertEquals(List.of(2), queue.drain("b"));
        }
    }

    @Nested
    class IdentityInvalidationQueueTest {
        @Test
        void coalescesTheSameCacheAndKeepsTheFirstNetwork() {
            IdentityInvalidationQueue<Object, Object> queue = new IdentityInvalidationQueue<>();
            Object cache = new Object();
            Object firstNetwork = new Object();

            queue.offer(cache, firstNetwork);
            queue.offer(cache, new Object());

            var drained = queue.drain();
            assertEquals(1, drained.size());
            assertSame(cache, drained.get(0).getKey());
            assertSame(firstNetwork, drained.get(0).getValue());
            assertTrue(queue.drain().isEmpty());
        }

        @Test
        void usesIdentityInsteadOfEqualsForNativeCaches() {
            IdentityInvalidationQueue<EqualKey, String> queue = new IdentityInvalidationQueue<>();
            EqualKey first = new EqualKey();
            EqualKey second = new EqualKey();

            queue.offer(first, "first");
            queue.offer(second, "second");

            var drained = queue.drain();
            assertEquals(2, drained.size());
            assertTrue(drained.stream().anyMatch(entry -> entry.getKey() == first
                    && entry.getValue().equals("first")));
            assertTrue(drained.stream().anyMatch(entry -> entry.getKey() == second
                    && entry.getValue().equals("second")));
        }

        private static final class EqualKey {
            @Override public boolean equals(Object ignored) { return true; }
            @Override public int hashCode() { return 1; }
        }
    }

    @Nested
    class PanelDataModelTest extends BootstrapTest {
        private final PanelDataModel model = new PanelDataModel();
        private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        private final PanelStack first = new PanelStack(a, new ItemStack(Items.STONE, 3), 30, true);
        private final PanelStack second = new PanelStack(b, new ItemStack(Items.DIRT, 6), 20, false);

        @Test void dragAcrossSortedSlotsKeepsIdsAndRestoresOnlyUnconfirmedItems() {
            model.fullSync(List.of(first, second), 10, true, "rs");
            var view = new DisplayListManager();
            var sorted = view.project(model, "", 0, 1, false, true);
            assertEquals(List.of(second, first), sorted);
            model.predictDistribution(7, sorted.stream().map(PanelStack::getId).toList(), 100);
            var filtered = view.project(model, "", 2, 1, false, true);
            assertEquals(List.of(a), filtered.stream().map(PanelStack::getId).toList());
            assertEquals(2, filtered.get(0).getCount());
            var delta = model.applyDelta(UUID.randomUUID(), new ItemStack(Items.STONE, 7), 200, true, 2, 200);
            assertEquals(new PanelDataModel.Change(a, 5), delta);
            assertEquals(3, first.getCount());
            assertTrue(model.tick(20, 301, 200));
            assertFalse(model.tick(40, 302, 200));
            assertEquals(6, model.getById(b).getCount());
            assertEquals(7, model.getById(a).getCount());
        }

        @Test void projectionsAreReadOnlyAndKnownIdsWinOverMatchingResourceKeys() {
            model.fullSync(List.of(first, new PanelStack(b, first.getStack(), 0, false)), 2, true, "rs");
            var list = model.entries();
            assertThrows(UnsupportedOperationException.class, list::clear);
            list.get(0).getStack().setCount(99);
            model.applyDelta(b, new ItemStack(Items.STONE, 8), 2, true, 2, 3);
            assertEquals(3, model.getById(a).getCount());
            assertEquals(8, model.getById(b).getCount());
            model.applyDelta(a, ItemStack.EMPTY, 3, false, 2, 4);
            assertNull(model.getById(a));
            assertEquals(1, model.getTotalSlotCount());
            assertEquals(b, model.entries().get(0).getId());
        }
    }

    @Nested
    class PanelStackTest extends BootstrapTest {
        @Test
        void searchKeyIncludesStableNbtIdentity() {
            ItemStack first = taggedStack(false);
            ItemStack second = taggedStack(true);

            assertEquals(PanelStack.searchKeyOf(first),
                    new PanelStack(UUID.randomUUID(), first, 0L, false).searchKey());
            assertEquals(PanelStack.searchKeyOf(first), PanelStack.searchKeyOf(second));
        }

        @Test
        void searchKeyStillSeparatesItemTypesAndValues() {
            ItemStack stone = new ItemStack(Items.STONE, 8);
            ItemStack dirt = new ItemStack(Items.DIRT, 8);

            assertNotEquals(PanelStack.searchKeyOf(stone),
                    PanelStack.searchKeyOf(dirt));
            assertNotEquals(PanelStack.searchKeyOf(taggedStack(false)),
                    PanelStack.searchKeyOf(new ItemStack(Items.STONE, 1)));
        }

        @Test
        void emptyStacksHaveEmptyIdentity() {
            assertEquals("", PanelStack.searchKeyOf(ItemStack.EMPTY));
        }

        private static ItemStack taggedStack(boolean reverse) {
            CompoundTag tag = new CompoundTag();
            if (reverse) {
                tag.putInt("second", 2);
                tag.putString("first", "a");
            } else {
                tag.putString("first", "a");
                tag.putInt("second", 2);
            }
            ItemStack stack = new ItemStack(Items.STONE, 3);
            stack.setTag(tag);
            return stack;
        }
    }

    @Nested
    class SidePanelPredictionTest extends BootstrapTest {
        private final UUID id = UUID.randomUUID();
        private final AtomicInteger requests = new AtomicInteger();

        @BeforeEach
        void start() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            fullSync(8);
        }

        @AfterEach
        void end() {
            RSSidePanelClient.clearOnLogout();
            RSIntegrationConfig.SERVER_SPEC.setConfig(null);
        }

        private void fullSync(int count) {
            SyncHandler.onSyncReceived(new RSSidePanelSyncPacket(List.of(id),
                    List.of(new ItemStack(Items.STONE, count)), List.of(42L), List.of(true),
                    1, true, "test"));
        }

        private PanelStack entry() {
            return RSSidePanelClient.dataModel.getById(id);
        }

        private void extract(int count) {
            SidePanelMouseHandler.predictExtraction(17L, entry(), count);
        }

        private void timeout() {
            if (RSSidePanelClient.dataModel.tick(20, System.currentTimeMillis() + 10_000, 2_000)) requests.incrementAndGet();
        }

        private void acknowledge(boolean success) {
            SyncHandler.onOperationResult(new RSSidePanelOperationResultPacket(17, success, id, success ? 2 : 0,
                    success ? RSSidePanelOperationResultPacket.ErrorCode.NONE
                            : RSSidePanelOperationResultPacket.ErrorCode.CURSOR_FULL));
        }

        private RSSidePanelSyncPacket chunk(long generation, int index, UUID slot, int count) {
            return new RSSidePanelSyncPacket(List.of(slot), List.of(new ItemStack(Items.STONE, count)),
                    List.of(1L), List.of(false), 2, true, "test", index, 2, generation);
        }

        @Test void reorderedChunksAndLogoutDoNotApplyAnOldGeneration() {
            UUID second = UUID.randomUUID();
            SyncHandler.onSyncReceived(chunk(4, 1, second, 10));
            SyncHandler.onSyncReceived(chunk(3, 0, id, 99));
            assertEquals(8, entry().getCount());
            SyncHandler.onSyncReceived(chunk(4, 0, id, 12));
            assertEquals(12, entry().getCount());
            assertEquals(10, RSSidePanelClient.dataModel.getById(second).getCount());
            SyncHandler.onSyncReceived(chunk(5, 1, second, 33));
            RSSidePanelClient.clearOnLogout();
            SyncHandler.onSyncReceived(chunk(1, 0, id, 7));
            assertNull(entry());
            SyncHandler.onSyncReceived(chunk(1, 1, second, 8));
            assertEquals(7, entry().getCount());
            assertEquals(8, RSSidePanelClient.dataModel.getById(second).getCount());
        }

        @Test
        void successWaitsForAuthoritativeQuantity() {
            extract(3);
            assertEquals(5, entry().getCount());
            acknowledge(true);
            assertEquals(5, entry().getCount());
            SyncHandler.onDeltaReceived(id, new ItemStack(Items.STONE, 6), 100, false);
            timeout();
            assertEquals(0, requests.get());
            assertEquals(6, entry().getCount());
            assertEquals(100, entry().timestamp);
            assertFalse(entry().craftable);
        }

        @Test
        void failureWithoutDeltaRequestsConfirmationBeforeRestoringSnapshot() {
            extract(8);
            acknowledge(false);
            assertEquals(0, entry().getCount());
            assertFalse(entry().getStack().isEmpty());
            timeout();
            assertEquals(1, requests.get());
            assertEquals(0, entry().getCount());
            timeout();
            assertEquals(8, entry().getCount());
            assertEquals(42, entry().timestamp);
            assertTrue(entry().craftable);
            timeout();
            assertEquals(1, requests.get());
        }

        @Test
        void fullSyncSupersedesPendingRecoveryAndLateReceipt() {
            extract(3);
            timeout();
            fullSync(12);
            acknowledge(false);
            timeout();
            timeout();
            assertEquals(12, entry().getCount());
            assertEquals(1, requests.get());
        }
    }

    @Nested
    class SidePanelRequestRateLimiterTest {

        @Test
        void immediateSecondDropped() {
            UUID p = UUID.randomUUID();
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(p));
            assertTrue(SidePanelRequestRateLimiter.isRateLimited(p));
        }

        @Test
        void perPlayer() {
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            SidePanelRequestRateLimiter.isRateLimited(a);
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(b));
        }

        @Test
        void logoutResets() {
            UUID p = UUID.randomUUID();
            SidePanelRequestRateLimiter.isRateLimited(p);
            SidePanelRequestRateLimiter.onPlayerLogout(p);
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(p));
        }

        /** Dropped attempts must NOT slide the window (timestamp only refreshes when allowed). */
        @Test
        void droppedAttemptsDoNotSlideWindow() throws InterruptedException {
            UUID p = UUID.randomUUID();
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(p)); // t0 accepted
            Thread.sleep(30);
            assertTrue(SidePanelRequestRateLimiter.isRateLimited(p));  // t0+30 dropped
            Thread.sleep(30); // t0+60 — past 50ms from t0
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(p));
        }
    }

}
