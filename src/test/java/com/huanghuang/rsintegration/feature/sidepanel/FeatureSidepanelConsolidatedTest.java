package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelLayout;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelMouseHandler;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelState;
import com.huanghuang.rsintegration.feature.sidepanel.client.SyncHandler;
import com.huanghuang.rsintegration.feature.sidepanel.model.DisplayListManager;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.storage.tracker.IStorageTracker;
import com.refinedmods.refinedstorage.api.storage.tracker.StorageTrackerEntry;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraftforge.event.TickEvent;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Random;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class FeatureSidepanelConsolidatedTest {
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

        @Test void newDeltaEntryJoinsCurrentSortOrder() {
            PanelDataModel model = new PanelDataModel();
            var view = new DisplayListManager();
            UUID dirt = UUID.randomUUID(), stone = UUID.randomUUID(), apple = UUID.randomUUID();
            model.fullSync(List.of(
                    new PanelStack(stone, new ItemStack(Items.STONE, 1), 0L, false),
                    new PanelStack(dirt, new ItemStack(Items.DIRT, 1), 0L, false)), 2, true, "rs");
            assertEquals(List.of(dirt, stone), view.project(model, "", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList());

            model.applyDelta(apple, new ItemStack(Items.APPLE, 1), 1L, false, 256, 1L);

            assertEquals(List.of(apple, dirt, stone), view.project(model, "", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList());
        }

        @Test void idSortUsesRegistryKeyOrderInsteadOfNumericItemId() {
            PanelDataModel model = new PanelDataModel();
            var view = new DisplayListManager();
            UUID apple = UUID.randomUUID(), stone = UUID.randomUUID();
            model.fullSync(List.of(
                    new PanelStack(stone, new ItemStack(Items.STONE, 1), 0L, false),
                    new PanelStack(apple, new ItemStack(Items.APPLE, 1), 0L, false)), 2, true, "rs");

            assertEquals(List.of(apple, stone), view.project(model, "", 0, 2, true, true)
                    .stream().map(PanelStack::getId).toList());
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

        @Test void keyIndexFallbackStaysConsistentAfterRepresentativeRemovalAndDuplicateKeys() {
            UUID c = UUID.randomUUID();
            model.fullSync(List.of(first, new PanelStack(b, new ItemStack(Items.STONE, 4), 1, false)),
                    2, true, "rs");
            // 首条 Stone（a）被移除后，keyIndex 仍须通过次条（b）匹配相同物料键的新未知 ID。
            model.applyDelta(a, ItemStack.EMPTY, 2, false, 4, 2);
            var fallback = model.applyDelta(c, new ItemStack(Items.STONE, 12), 3, false, 4, 3);
            assertEquals(new PanelDataModel.Change(b, 8), fallback);
            assertEquals(12, model.getById(b).getCount());
            assertNull(model.getById(c));
        }

        @Test void inPlaceQuantityUpdatePublishesNewImmutableSnapshotWithoutMutatingPreviousOne() {
            model.fullSync(List.of(first, second), 2, true, "rs");
            var view = new DisplayListManager();
            // 按名称升序：Dirt(b, 6), Stone(a, 3)
            var before = view.project(model, "", 0, 0, true, true);
            assertEquals(List.of(b, a), before.stream().map(PanelStack::getId).toList());
            assertEquals(3, before.get(1).getCount());

            // 仅数量变化触发增量槽位替换路径
            model.applyDelta(a, new ItemStack(Items.STONE, 27), 40, true, 2, 1);
            var after = view.project(model, "", 0, 0, true, true);
            assertNotSame(before, after);
            assertEquals(List.of(b, a), after.stream().map(PanelStack::getId).toList());
            assertEquals(27, after.get(1).getCount());
            // 此前对外发布的旧快照不得被后续增量更新静默改写
            assertEquals(3, before.get(1).getCount());
            assertThrows(UnsupportedOperationException.class, after::clear);
        }

        @Test void quantityDependentNameCanEnterTheCurrentSearchFromAHiddenSlot() {
            model.fullSync(List.of(
                    new PanelStack(a, quantityDependentStack(1), 0, false),
                    new PanelStack(b, new ItemStack(Items.DIRT).setHoverName(Component.literal("matching")),
                            0, false)), 2, true, "rs");
            var view = new DisplayListManager();
            assertEquals(List.of(b), view.project(model, "matching", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList());

            model.applyDelta(a, quantityDependentStack(9), 1, false, 2, 1);

            assertEquals(Set.of(a, b), new HashSet<>(view.project(model, "matching", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList()));
        }

        @Test void tooltipSearchUsesTheCurrentQuantityAndRechecksHiddenSlots() {
            PanelStack dynamic = new PanelStack(a, quantityDependentStack(1), 0, false);
            PanelStack alwaysMatches = new PanelStack(b, quantityDependentStack(9), 0, false);
            assertEquals(1, DisplayListManager.refilter(List.of(dynamic), "#fewunits", 0).size());
            assertEquals(1, DisplayListManager.refilter(List.of(dynamic.withQuantity(9, 1, false)),
                    "#manyunits", 0).size());
            model.fullSync(List.of(dynamic, alwaysMatches), 2, true, "rs");
            var view = new DisplayListManager();
            assertEquals(List.of(b), view.project(model, "#manyunits", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList());

            model.applyDelta(a, quantityDependentStack(9), 1, false, 2, 1);
            assertEquals(2, view.project(model, "#manyunits", 0, 0, true, true).size());

            model.applyDelta(a, quantityDependentStack(1), 2, false, 2, 2);
            assertEquals(List.of(b), view.project(model, "#manyunits", 0, 0, true, true)
                    .stream().map(PanelStack::getId).toList());
        }

        @Test void tooltipSearchRefreshesExternalContextWithoutChangingItemIdentity() {
            ItemStack stack = quantityDependentStack(1);
            var tooltip = new AtomicReference<>("before");
            when(stack.getTooltipLines(any(), any()))
                    .thenAnswer(call -> List.of(Component.literal(tooltip.get())));
            PanelStack entry = new PanelStack(a, stack, 0, false);
            assertEquals(1, DisplayListManager.refilter(List.of(entry), "#before", 0).size());

            tooltip.set("after");

            assertEquals(1, DisplayListManager.refilter(List.of(entry), "#after", 0).size());
            assertTrue(DisplayListManager.refilter(List.of(entry), "#before", 0).isEmpty());
        }

        private ItemStack quantityDependentStack(int count) {
            ItemStack stack = mock(ItemStack.class);
            when(stack.copy()).thenReturn(stack);
            when(stack.copyWithCount(anyInt())).thenAnswer(call -> quantityDependentStack(call.getArgument(0)));
            when(stack.getItem()).thenReturn(Items.STONE);
            when(stack.getCount()).thenReturn(count);
            when(stack.getHoverName()).thenReturn(Component.literal(count > 5 ? "matching" : "hidden"));
            when(stack.getTooltipLines(any(), any())).thenReturn(
                    List.of(Component.literal(count > 5 ? "manyunits" : "fewunits")));
            return stack;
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

        @Test
        void deltasDuringChunkedSyncReplayAfterTheSnapshotAndStayBounded() {
            try (var request = mockStatic(RSSidePanelRequestPacket.class)) {
                UUID second = UUID.randomUUID();
                SyncHandler.onSyncReceived(chunk(7, 0, id, 10));
                SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.STONE, 7), 42L, true));
                SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(second, ItemStack.EMPTY, 43L, false));
                SyncHandler.onSyncReceived(chunk(7, 1, second, 10));

                assertEquals(7, entry().getCount());
                assertEquals(42L, entry().timestamp);
                assertTrue(entry().craftable);
                assertNull(RSSidePanelClient.dataModel.getById(second));

                SyncHandler.onSyncReceived(chunk(8, 0, id, 10));
                for (int i = 0; i < 1025; i++) {
                    SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(new UUID(2, i), new ItemStack(Items.STONE, i % 63 + 1), i, false));
                }
                SyncHandler.onSyncReceived(chunk(8, 1, new UUID(1, 2), 10));
                request.verify(RSSidePanelRequestPacket::sendRequestSync);
                assertEquals(10, entry().getCount());
            }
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
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.STONE, 6), 100, false));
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
        void automaticRefreshDoesNotSwallowRecipeTransfers() {
            UUID player = UUID.randomUUID();
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(player));
            assertFalse(SidePanelRequestRateLimiter.isTransferRateLimited(player));
            assertTrue(SidePanelRequestRateLimiter.isTransferRateLimited(player));
            SidePanelRequestRateLimiter.onPlayerLogout(player);
            assertFalse(SidePanelRequestRateLimiter.isTransferRateLimited(player));
            SidePanelRequestRateLimiter.onPlayerLogout(player);
        }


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

        @Test
        void dragUsesAnIndependentWindow() {
            UUID p = UUID.randomUUID();
            assertFalse(SidePanelRequestRateLimiter.isRateLimited(p));
            assertFalse(SidePanelRequestRateLimiter.isDragRateLimited(p));
            assertTrue(SidePanelRequestRateLimiter.isDragRateLimited(p));
        }

        @Test
        void dragLogoutResets() {
            UUID p = UUID.randomUUID();
            SidePanelRequestRateLimiter.isDragRateLimited(p);
            SidePanelRequestRateLimiter.onPlayerLogout(p);
            assertFalse(SidePanelRequestRateLimiter.isDragRateLimited(p));
        }

        /** 窗口语义由共享限流器负责，使用显式时间避免线程调度影响边界断言。 */
        @Test
        void droppedAttemptsDoNotSlideWindow() {
            UUID p = UUID.randomUUID();
            var limiter = new PlayerRateLimiter();
            assertFalse(limiter.isRateLimited(p, 1000L, 50L));
            assertTrue(limiter.isRateLimited(p, 1030L, 50L));
            assertTrue(limiter.isRateLimited(p, 1049L, 50L));
            assertFalse(limiter.isRateLimited(p, 1050L, 50L));
            assertTrue(limiter.isRateLimited(p, 1080L, 50L));
            assertFalse(limiter.isRateLimited(p, 1100L, 50L));
        }
    }

    @Nested
    class SidePanelDeltaPolicyTest extends BootstrapTest {
        private RSSidePanelDeltaPacket.Entry entry(UUID id, int count, long timestamp) {
            return new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.STONE, count),
                    timestamp, false);
        }

        @Test
        void removalsPrecedeUpdatesAndAdditions() {
            UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
            Map<UUID, Long> tracked = new java.util.LinkedHashMap<>();
            tracked.put(a, 10L);
            tracked.put(b, 20L);
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            pending.put(a, entry(a, 5, 11L));
            pending.put(b, entry(b, 0, 12L));
            pending.put(c, entry(c, 7, 13L));

            var plan = SidePanelDeltaPolicy.plan(pending, tracked, 2,
                    id -> new ItemStack(Items.STONE));

            assertEquals(List.of(b, a, c),
                    plan.entries().stream().map(e -> e.stackId).toList());
            assertEquals(11L, plan.tracked().get(a));
            assertFalse(plan.tracked().containsKey(b));
            assertEquals(13L, plan.tracked().get(c));
            assertEquals(2, plan.tracked().size());
        }

        @Test
        void newEntryEvictsOldestTrackedWhenFull() {
            UUID old = UUID.randomUUID(), middle = UUID.randomUUID();
            UUID recent = UUID.randomUUID(), added = UUID.randomUUID();
            Map<UUID, Long> tracked = new java.util.LinkedHashMap<>();
            tracked.put(old, 1L);
            tracked.put(middle, 2L);
            tracked.put(recent, 3L);
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            pending.put(added, entry(added, 4, 4L));

            var plan = SidePanelDeltaPolicy.plan(pending, tracked, 3,
                    id -> new ItemStack(Items.DIRT));

            assertEquals(List.of(old, added),
                    plan.entries().stream().map(e -> e.stackId).toList());
            assertEquals(0, plan.entries().get(0).stack.getCount());
            assertEquals(4, plan.entries().get(1).stack.getCount());
            assertFalse(plan.tracked().containsKey(old));
            assertTrue(plan.tracked().containsKey(added));
        }

        @Test
        void updatedTrackedEntryIsKeptOverUnchangedOlderEntry() {
            UUID updated = UUID.randomUUID(), unchanged = UUID.randomUUID();
            UUID added = UUID.randomUUID();
            Map<UUID, Long> tracked = new java.util.LinkedHashMap<>();
            tracked.put(updated, 1L);
            tracked.put(unchanged, 10L);
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            pending.put(updated, entry(updated, 5, 100L));
            pending.put(added, entry(added, 6, 101L));

            var plan = SidePanelDeltaPolicy.plan(pending, tracked, 2,
                    id -> new ItemStack(Items.DIRT));

            assertFalse(plan.tracked().containsKey(unchanged));
            assertTrue(plan.tracked().containsKey(updated));
            assertTrue(plan.tracked().containsKey(added));
        }

        @Test
        void largeNewBatchSelectsNewestEntriesWithoutFullRefresh() {
            Map<UUID, Long> tracked = new java.util.LinkedHashMap<>();
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            for (int i = 0; i < 1024; i++) {
                UUID id = UUID.randomUUID();
                pending.put(id, entry(id, 1, i));
            }

            var plan = SidePanelDeltaPolicy.plan(pending, tracked, 256,
                    id -> ItemStack.EMPTY);

            assertEquals(256, plan.entries().size());
            assertEquals(256, plan.tracked().size());
            assertTrue(plan.tracked().values().stream().allMatch(time -> time >= 768));
        }

        @Test
        void equalTimestampAdditionsUseStableIdOrder() {
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            for (int i = 8; i >= 0; i--) {
                UUID id = new UUID(0, i);
                pending.put(id, entry(id, 1, 42L));
            }

            var plan = SidePanelDeltaPolicy.plan(pending, Map.of(), 3,
                    id -> ItemStack.EMPTY);

            assertEquals(List.of(new UUID(0, 0), new UUID(0, 1), new UUID(0, 2)),
                    plan.entries().stream().map(e -> e.stackId).toList());
            assertEquals(List.of(new UUID(0, 0), new UUID(0, 1), new UUID(0, 2)),
                    List.copyOf(plan.tracked().keySet()));
        }

        @Test
        void fullUpdatedWindowKeepsBothNewEntriesAndMatchesClient() {
            Map<UUID, Long> tracked = new LinkedHashMap<>();
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new LinkedHashMap<>();
            PanelDataModel client = new PanelDataModel();
            var initial = new ArrayList<PanelStack>();
            for (int i = 0; i < 36; i++) {
                UUID id = new UUID(0, i);
                tracked.put(id, (long) i);
                pending.put(id, entry(id, 2, 100 + i));
                initial.add(new PanelStack(id, identifiedStack(i, 1), i, false));
            }
            client.fullSync(initial, 36, true, "rs");
            UUID newest = new UUID(1, 1), next = new UUID(1, 2);
            pending.put(newest, new RSSidePanelDeltaPacket.Entry(newest, identifiedStack(100, 1), 300, false));
            pending.put(next, new RSSidePanelDeltaPacket.Entry(next, identifiedStack(101, 1), 299, false));
            var plan = SidePanelDeltaPolicy.plan(pending, tracked, 36, id -> ItemStack.EMPTY);
            for (var delta : plan.entries()) {
                client.applyDelta(delta.stackId, delta.stack, delta.timestamp, delta.craftable, 36, 0);
            }
            assertTrue(plan.tracked().keySet().containsAll(List.of(newest, next)));
            assertEquals(plan.tracked().keySet(), new HashSet<>(client.entries().stream().map(PanelStack::getId).toList()));
        }

        @Test
        void randomizedBatchesKeepServerAndClientInAgreement() {
            Random random = new Random(14);
            Map<UUID, Long> tracked = new LinkedHashMap<>();
            PanelDataModel client = new PanelDataModel();
            for (int round = 0; round < 300; round++) {
                Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new LinkedHashMap<>();
                for (int i = 0; i < 150; i++) {
                    int key = random.nextInt(500);
                    UUID id = new UUID(0, key);
                    pending.put(id, new RSSidePanelDeltaPacket.Entry(id,
                            identifiedStack(key, random.nextInt(5)), round * 1000L + i, false));
                }
                int limit = round % 3 == 0 ? 36 : 64;
                var plan = SidePanelDeltaPolicy.plan(pending, tracked, limit, id -> ItemStack.EMPTY);
                for (var delta : plan.entries()) {
                    client.applyDelta(delta.stackId, delta.stack, delta.timestamp, delta.craftable, limit, round);
                }
                tracked = plan.tracked();
                assertTrue(tracked.size() <= limit);
                assertEquals(tracked.keySet(), new HashSet<>(client.entries().stream().map(PanelStack::getId).toList()), "round " + round);
                for (var delta : pending.values()) {
                    if (tracked.containsKey(delta.stackId)) {
                        assertEquals(delta.stack.getCount(), client.getById(delta.stackId).getCount());
                    }
                }
            }
        }

        private ItemStack identifiedStack(int key, int count) {
            ItemStack stack = new ItemStack(Items.STONE, count);
            stack.getOrCreateTag().putInt("identity", key);
            return stack;
        }

        @Test
        void untrackedZeroEntryIsIgnored() {
            UUID id = UUID.randomUUID();
            Map<UUID, RSSidePanelDeltaPacket.Entry> pending = new java.util.LinkedHashMap<>();
            pending.put(id, entry(id, 0, 1L));

            var plan = SidePanelDeltaPolicy.plan(pending, new java.util.LinkedHashMap<>(),
                    256, ignored -> ItemStack.EMPTY);

            assertTrue(plan.entries().isEmpty());
            assertTrue(plan.tracked().isEmpty());
        }

        @Test
        void shrinkingLimitWithEmptyPendingEvictsExcessTrackedEntries() {
            Map<UUID, Long> tracked = new LinkedHashMap<>();
            for (int i = 0; i < 6; i++) {
                tracked.put(new UUID(0, i), 100L + i);
            }

            var plan = SidePanelDeltaPolicy.plan(Map.of(), tracked, 2,
                    id -> new ItemStack(Items.STONE));

            assertEquals(4, plan.entries().size());
            assertTrue(plan.entries().stream().allMatch(e -> e.stack.getCount() == 0));
            assertEquals(Set.of(new UUID(0, 4), new UUID(0, 5)), plan.tracked().keySet());
        }
    }

    @Nested
    class SidePanelChangeBufferTest extends BootstrapTest {
        @Test
        void burstResolvesOnlyFinalStateAndPreservesZero() {
            SidePanelChangeBuffer buffer = new SidePanelChangeBuffer();
            UUID id = UUID.randomUUID();
            ItemStack template = new ItemStack(Items.STONE, 5);
            template.getOrCreateTag().putString("identity", "original");
            for (int i = 0; i < 10_000; i++) buffer.mark(id, template);
            template.getOrCreateTag().putString("identity", "mutated");
            AtomicInteger resolutions = new AtomicInteger();
            var drained = buffer.drain((key, frozen) -> {
                resolutions.incrementAndGet();
                assertEquals("original", frozen.getTag().getString("identity"));
                return new RSSidePanelDeltaPacket.Entry(key, frozen, 0, 1, false, 0);
            });
            assertEquals(1, resolutions.get());
            assertEquals(0, drained.get(0).stack.getCount());
            assertTrue(buffer.drain((key, stack) -> null).isEmpty());
        }
    }

    @Nested
    class SidePanelLayoutTest extends BootstrapTest {
        @Test
        void floatingButtonColumnStaysInsideTheScreen() {
            int oldX = SidePanelState.panelX;
            int oldY = SidePanelState.panelY;
            int oldRows = SidePanelState.visibleRows;
            try {
                SidePanelState.panelX = 0;
                SidePanelState.panelY = 10_000;
                SidePanelState.visibleRows = 3;

                SidePanelState.clampPanelToScreen(800, 600);

                assertTrue(SidePanelState.panelX >= SidePanelLayout.SIDE_BTN_LEFT_MARGIN);
                assertTrue(SidePanelState.panelY + SidePanelLayout.SIDE_BTN_COLUMN_H <= 600);
            } finally {
                SidePanelState.panelX = oldX;
                SidePanelState.panelY = oldY;
                SidePanelState.visibleRows = oldRows;
            }
        }

        @Test
        void pointerResetClearsStuckDragState() {
            SidePanelState.gridDragging = true;
            SidePanelState.gridDragButton = 1;
            SidePanelState.gridDragKeys.add(UUID.randomUUID());

            SidePanelState.resetPointerState();

            assertFalse(SidePanelState.gridDragging);
            assertEquals(-1, SidePanelState.gridDragButton);
            assertTrue(SidePanelState.gridDragKeys.isEmpty());
        }
    }

    @Nested
    class SharedStorageListenerTest extends BootstrapTest {
        @Test
        @SuppressWarnings("unchecked")
        void zeroAfterQueuedAdditionDoesNotReappearAndRefreshKeepsNewestIds() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(36);
            ServerPlayer player = mock(ServerPlayer.class);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            UUID playerId = UUID.randomUUID();
            when(player.getUUID()).thenReturn(playerId);
            when(player.getServer()).thenReturn(server);
            when(server.getPlayerList()).thenReturn(players);
            when(players.getPlayer(playerId)).thenReturn(player);
            when(server.getTickCount()).thenReturn(1);
            INetwork network = mock(INetwork.class);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            IStackList<ItemStack> list = mock(IStackList.class);
            Map<UUID, ItemStack> stored = new LinkedHashMap<>();
            when(network.getItemStorageCache()).thenReturn(cache);
            when(cache.getList()).thenReturn(list);
            when(list.get(any(UUID.class))).thenAnswer(inv -> stored.get(inv.getArgument(0)));
            when(list.getStacks()).thenAnswer(inv -> stored.entrySet().stream()
                    .map(e -> new StackListEntry<>(e.getKey(), e.getValue())).toList());
            var listener = ArgumentCaptor.forClass(IStorageCacheListener.class);
            try (var flag = mockStatic(RSSidePanelFeatureFlag.class);
                 var networks = mockStatic(RSIntegrationNetwork.class);
                 var packets = mockStatic(RSSidePanelDeltaPacket.class)) {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                networks.when(() -> RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(player)).thenReturn(network);
                RSSidePanelNetworkHandler.registerListener(player, network);
                verify(cache).addListener(listener.capture());
                UUID temporary = UUID.randomUUID();
                stored.put(temporary, new ItemStack(Items.APPLE, 5));
                listener.getValue().onChanged(new StackListResult<>(stored.get(temporary), temporary, 5));
                RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                        TickEvent.Phase.END, () -> true, server));
                stored.remove(temporary);
                listener.getValue().onChanged(new StackListResult<>(new ItemStack(Items.APPLE), temporary, -5));
                assertTrue(RSSidePanelNetworkHandler.prepareRefresh(playerId, 36).isEmpty());
                RSSidePanelNetworkHandler.clearPendingDeltas(playerId);

                var newIds = new HashSet<UUID>();
                for (int i = 0; i < 101; i++) {
                    UUID id = new UUID(1, i);
                    ItemStack stack = new ItemStack(Items.STONE, 1);
                    stack.getOrCreateTag().putInt("identity", i);
                    stored.put(id, stack);
                    listener.getValue().onChanged(new StackListResult<>(stack, id, 1));
                    newIds.add(id);
                }
                assertTrue(RSSidePanelRequestPacket.refreshOnServerThread(player, true));
                try (var handler = mockStatic(RSSidePanelNetworkHandler.class,
                        org.mockito.Mockito.CALLS_REAL_METHODS)) {
                    handler.when(() -> RSSidePanelNetworkHandler.sendSync(any(), any(), any(), any(),
                            any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean(), any()))
                            .thenAnswer(inv -> {
                                List<UUID> ids = inv.getArgument(1);
                                assertEquals(36, ids.size());
                                assertTrue(newIds.containsAll(ids));
                                return null;
                            });
                    RSSidePanelRequestPacket.advanceRefreshTasks(server);
                    handler.verify(() -> RSSidePanelNetworkHandler.sendSync(any(), any(), any(), any(),
                            any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean(), any()));
                }
            } finally {
                RSSidePanelRequestPacket.cancelAllRefreshTasks();
                RSSidePanelNetworkHandler.unregisterListener(playerId);
                RSIntegrationConfig.SERVER_SPEC.setConfig(null);
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void playersOnSameNetworkShareOneCacheListener() {
            ServerPlayer first = mock(ServerPlayer.class);
            ServerPlayer second = mock(ServerPlayer.class);
            UUID firstId = UUID.randomUUID();
            UUID secondId = UUID.randomUUID();
            when(first.getUUID()).thenReturn(firstId);
            when(second.getUUID()).thenReturn(secondId);
            INetwork network = mock(INetwork.class);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            when(network.getItemStorageCache()).thenReturn(cache);

            try (var flag = mockStatic(RSSidePanelFeatureFlag.class);
                 var networks = mockStatic(RSIntegrationNetwork.class)) {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                try {
                    assertTrue(RSSidePanelNetworkHandler.registerListener(first, network));
                    assertTrue(RSSidePanelNetworkHandler.registerListener(second, network));
                    assertTrue(RSSidePanelNetworkHandler.hasListener(firstId));
                    assertTrue(RSSidePanelNetworkHandler.hasListener(secondId));
                    verify(cache, times(1)).addListener(any());

                    RSSidePanelNetworkHandler.unregisterListener(firstId);
                    verify(cache, times(0)).removeListener(any());
                } finally {
                    RSSidePanelNetworkHandler.unregisterListener(firstId);
                    RSSidePanelNetworkHandler.unregisterListener(secondId);
                }
            }
            verify(cache, times(1)).removeListener(any());
        }

        @Test
        @SuppressWarnings("unchecked")
        void largeBurstBoundsPerPlayerPendingAndRespectsSingleTickBudget() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(36);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            when(server.getPlayerList()).thenReturn(players);
            AtomicInteger tick = new AtomicInteger(1);
            when(server.getTickCount()).thenAnswer(inv -> tick.get());

            INetwork network = mock(INetwork.class);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            ItemStackList list = new ItemStackList();
            when(network.getItemStorageCache()).thenReturn(cache);
            when(network.canRun()).thenReturn(true);
            when(cache.getList()).thenReturn(list);

            // 模拟带固定时间延迟的 Tracker，验证单 tick 预算能真正把 2000 项批量解析拆分为多 tick。
            IStorageTracker<ItemStack> slowTracker = mock(IStorageTracker.class);
            Map<ItemStack, Long> tsByStack = new java.util.IdentityHashMap<>();
            when(network.getItemStorageTracker()).thenReturn(slowTracker);
            when(slowTracker.get(any())).thenAnswer(inv -> {
                long t0 = System.nanoTime();
                while (System.nanoTime() - t0 < 5_000L) {
                    // 约 5 微秒自旋，2000 项约需 10 ms，确保超出单 tick 1.4ms 预算
                }
                Long ts = tsByStack.get(inv.getArgument(0));
                return ts == null ? null : new StorageTrackerEntry(ts, "p");
            });

            List<ServerPlayer> playerObjs = new ArrayList<>();
            Map<UUID, ServerPlayer> playerMap = new ConcurrentHashMap<>();
            for (int p = 0; p < 10; p++) {
                ServerPlayer sp = mock(ServerPlayer.class);
                UUID pid = new UUID(2, p);
                when(sp.getUUID()).thenReturn(pid);
                when(sp.getServer()).thenReturn(server);
                playerObjs.add(sp);
                playerMap.put(pid, sp);
            }
            when(players.getPlayer(any())).thenAnswer(inv -> playerMap.get(inv.getArgument(0)));

            var listenerCaptor = ArgumentCaptor.forClass(IStorageCacheListener.class);
            Map<UUID, Map<UUID, Integer>> clientViews = new ConcurrentHashMap<>();
            try (var flag = mockStatic(RSSidePanelFeatureFlag.class);
                 var networks = mockStatic(RSIntegrationNetwork.class);
                 var handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS);
                 var deltaPkt = mockStatic(RSSidePanelDeltaPacket.class, CALLS_REAL_METHODS)) {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                handler.when(() -> RSSidePanelNetworkHandler.dispatchSyncPackets(
                        any(), any(), any(), any(), any(), anyInt(), anyBoolean(), any()))
                        .thenAnswer(inv -> {
                            ServerPlayer sp = inv.getArgument(0);
                            List<UUID> ids = inv.getArgument(1);
                            List<ItemStack> items = inv.getArgument(2);
                            Map<UUID, Integer> view = new LinkedHashMap<>();
                            for (int i = 0; i < ids.size(); i++) view.put(ids.get(i), items.get(i).getCount());
                            clientViews.put(sp.getUUID(), view);
                            return null;
                        });
                deltaPkt.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any())).thenAnswer(inv -> {
                    ServerPlayer sp = inv.getArgument(0);
                    List<RSSidePanelDeltaPacket.Entry> entries = inv.getArgument(1);
                    Map<UUID, Integer> view = clientViews.computeIfAbsent(sp.getUUID(), ignored -> new LinkedHashMap<>());
                    for (var entry : entries) {
                        if (entry.stack.getCount() <= 0) view.remove(entry.stackId);
                        else view.put(entry.stackId, entry.stack.getCount());
                    }
                    return null;
                });

                List<StackListResult<ItemStack>> initEvents = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    ItemStack s = new ItemStack(Items.STONE, i + 1);
                    s.getOrCreateTag().putInt("k", i);
                    var res = list.add(s);
                    tsByStack.put(res.getStack(), 10L + i);
                    initEvents.add(res);
                }
                for (ServerPlayer sp : playerObjs) {
                    RSSidePanelNetworkHandler.registerListener(sp, network);
                    RSSidePanelNetworkHandler.sendSync(sp,
                            initEvents.stream().map(StackListResult::getId).toList(),
                            initEvents.stream().map(StackListResult::getStack).toList(),
                            initEvents.stream().map(e -> tsByStack.get(e.getStack())).toList(),
                            java.util.Collections.nCopies(20, false), 20, true, "rs");
                }
                verify(cache).addListener(listenerCaptor.capture());

                // 插入 2000 种新物品，验证单 tick 预算将其拆分且每名玩家 pendingDeltaCount 始终严格有界。
                for (int i = 0; i < 2000; i++) {
                    ItemStack s = new ItemStack(Items.DIRT, 5);
                    s.getOrCreateTag().putInt("burst", i);
                    var res = list.add(s);
                    tsByStack.put(res.getStack(), 1000L + i);
                    listenerCaptor.getValue().onChanged(res);
                }

                RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                        TickEvent.Phase.END, () -> true, server));
                assertTrue(RSSidePanelNetworkHandler.hasPendingWork(), "首个 tick 后应受时间预算约束留待后续 tick");
                for (ServerPlayer sp : playerObjs) {
                    assertTrue(RSSidePanelNetworkHandler.pendingDeltaCount(sp.getUUID()) <= 72,
                            "玩家待发队列不应积压全量 2000 条");
                }

                int guard = 0;
                while (RSSidePanelNetworkHandler.hasPendingWork() && guard++ < 200) {
                    tick.incrementAndGet();
                    RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                            TickEvent.Phase.END, () -> true, server));
                    for (ServerPlayer sp : playerObjs) {
                        assertTrue(RSSidePanelNetworkHandler.pendingDeltaCount(sp.getUUID()) <= 72);
                    }
                }
                assertFalse(RSSidePanelNetworkHandler.hasPendingWork());
                for (ServerPlayer sp : playerObjs) {
                    assertEquals(36, clientViews.get(sp.getUUID()).size());
                    assertEquals(RSSidePanelNetworkHandler.trackedStackIds(sp.getUUID()),
                            clientViews.get(sp.getUUID()).keySet());
                }
            } finally {
                RSSidePanelNetworkHandler.clearServerState();
                RSIntegrationConfig.SERVER_SPEC.setConfig(null);
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void concurrentRefreshOfManyPlayersRespectsTickBudgetAndPreservesPostCaptureDeltas() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(300);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            when(server.getPlayerList()).thenReturn(players);
            AtomicInteger tick = new AtomicInteger(1);
            when(server.getTickCount()).thenAnswer(inv -> tick.get());

            INetwork network = mock(INetwork.class);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            ItemStackList list = new ItemStackList();
            when(network.getItemStorageCache()).thenReturn(cache);
            when(network.canRun()).thenReturn(true);
            when(cache.getList()).thenReturn(list);

            List<StackListResult<ItemStack>> storedItems = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                ItemStack s = new ItemStack(Items.STONE, 10);
                s.getOrCreateTag().putInt("id", i);
                storedItems.add(list.add(s));
            }

            List<ServerPlayer> playerObjs = new ArrayList<>();
            Map<UUID, ServerPlayer> playerMap = new ConcurrentHashMap<>();
            for (int p = 0; p < 10; p++) {
                ServerPlayer sp = mock(ServerPlayer.class);
                UUID pid = new UUID(3, p);
                when(sp.getUUID()).thenReturn(pid);
                when(sp.getServer()).thenReturn(server);
                playerObjs.add(sp);
                playerMap.put(pid, sp);
            }
            when(players.getPlayer(any())).thenAnswer(inv -> playerMap.get(inv.getArgument(0)));

            var listenerCaptor = ArgumentCaptor.forClass(IStorageCacheListener.class);
            Map<UUID, Integer> syncCounts = new ConcurrentHashMap<>();
            Map<UUID, Map<UUID, Integer>> clientViews = new ConcurrentHashMap<>();
            try (var flag = mockStatic(RSSidePanelFeatureFlag.class);
                 var networks = mockStatic(RSIntegrationNetwork.class);
                 var handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS);
                 var deltaPkt = mockStatic(RSSidePanelDeltaPacket.class, CALLS_REAL_METHODS)) {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                for (ServerPlayer sp : playerObjs) {
                    networks.when(() -> RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(sp)).thenReturn(network);
                }
                handler.when(() -> RSSidePanelNetworkHandler.dispatchSyncPackets(
                        any(), any(), any(), any(), any(), anyInt(), anyBoolean(), any()))
                        .thenAnswer(inv -> {
                            ServerPlayer sp = inv.getArgument(0);
                            List<UUID> ids = inv.getArgument(1);
                            List<ItemStack> items = inv.getArgument(2);
                            syncCounts.merge(sp.getUUID(), 1, Integer::sum);
                            Map<UUID, Integer> view = new LinkedHashMap<>();
                            for (int i = 0; i < ids.size(); i++) view.put(ids.get(i), items.get(i).getCount());
                            clientViews.put(sp.getUUID(), view);
                            return null;
                        });
                deltaPkt.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any())).thenAnswer(inv -> {
                    ServerPlayer sp = inv.getArgument(0);
                    List<RSSidePanelDeltaPacket.Entry> entries = inv.getArgument(1);
                    Map<UUID, Integer> view = clientViews.computeIfAbsent(sp.getUUID(), ignored -> new LinkedHashMap<>());
                    for (var entry : entries) {
                        if (entry.stack.getCount() <= 0) view.remove(entry.stackId);
                        else view.put(entry.stackId, entry.stack.getCount());
                    }
                    return null;
                });

                for (ServerPlayer sp : playerObjs) {
                    RSSidePanelRequestPacket.refreshOnServerThread(sp, true);
                }
                verify(cache).addListener(listenerCaptor.capture());

                // 单 tick 内受 MAX_REFRESH_ENTRIES_PER_TICK=512 约束，不可能把 10 名玩家 * 300 槽一次全部完成。
                RSSidePanelRequestPacket.advanceRefreshTasks(server);
                assertTrue(syncCounts.size() < 10, "单 tick 应限制并发完成的玩家刷新数量");

                int rounds = 0;
                while (playerObjs.stream().anyMatch(sp -> RSSidePanelRequestPacket.hasRefresh(sp.getUUID()))
                        && rounds++ < 30) {
                    tick.incrementAndGet();
                    RSSidePanelRequestPacket.advanceRefreshTasks(server);
                }
                assertEquals(10, syncCounts.size());

                // 再验证跨 tick 捕获后的归零/修改不会被 completeRefreshWindow 误清，且取消刷新不丢未发增量。
                ServerPlayer p0 = playerObjs.get(0);
                List<UUID> p0Ids = List.copyOf(RSSidePanelNetworkHandler.trackedStackIds(p0.getUUID()));
                UUID victimId = p0Ids.get(0);
                ItemStack victimStack = list.get(victimId).copy();
                RSSidePanelRequestPacket.refreshOnServerThread(p0, true);
                // 推进第 1 个切片（256 < 300，p0 任务停在跨 tick 在途状态）。
                RSSidePanelRequestPacket.advanceRefreshTasks(server);
                assertTrue(RSSidePanelRequestPacket.hasRefresh(p0.getUUID()));

                // 捕获后、sendSync 前发生归零移除，并扇出进 pendingDeltas，然后取消刷新。
                var removed = list.remove(victimStack, victimStack.getCount());
                listenerCaptor.getValue().onChanged(removed);
                RSSidePanelNetworkHandler.fanOutNetworkDeltas();
                RSSidePanelRequestPacket.cancelRefresh(p0.getUUID());
                int flushRounds = 0;
                while (RSSidePanelNetworkHandler.hasPendingWork() && flushRounds++ < 20) {
                    tick.addAndGet(2);
                    RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                            TickEvent.Phase.END, () -> true, server));
                }
                assertFalse(clientViews.get(p0.getUUID()).containsKey(victimId),
                        "取消刷新后，先前在途的归零增量必须完整送达客户端");

                // 场景二：跨 tick 刷新未取消并最终 sendSync 完成，捕获之后发生的归零增量不得被误清。
                UUID victim2Id = p0Ids.get(1);
                ItemStack victim2Stack = list.get(victim2Id).copy();
                RSSidePanelRequestPacket.refreshOnServerThread(p0, true);
                RSSidePanelRequestPacket.advanceRefreshTasks(server);
                assertTrue(RSSidePanelRequestPacket.hasRefresh(p0.getUUID()));
                var removed2 = list.remove(victim2Stack, victim2Stack.getCount());
                listenerCaptor.getValue().onChanged(removed2);
                RSSidePanelNetworkHandler.fanOutNetworkDeltas();
                // 第 2 次推进触发 sendSync（包含旧快照）并调用 completeRefreshWindow。
                RSSidePanelRequestPacket.advanceRefreshTasks(server);
                assertFalse(RSSidePanelRequestPacket.hasRefresh(p0.getUUID()));
                assertTrue(clientViews.get(p0.getUUID()).containsKey(victim2Id));
                // 紧接其后的 tick 应把捕获后的归零补发给客户端，不留下幽灵物品。
                flushRounds = 0;
                while (RSSidePanelNetworkHandler.hasPendingWork() && flushRounds++ < 20) {
                    tick.addAndGet(2);
                    RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                            TickEvent.Phase.END, () -> true, server));
                }
                assertFalse(clientViews.get(p0.getUUID()).containsKey(victim2Id),
                        "快照捕获后发生的归零增量不得被 completeRefreshWindow 清掉");
            } finally {
                RSSidePanelNetworkHandler.clearServerState();
                RSIntegrationConfig.SERVER_SPEC.setConfig(null);
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void craftableChangesWhilePanelStaysOpenPropagateViaTickRefresh() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(36);
            MinecraftServer server = mock(MinecraftServer.class);
            PlayerList players = mock(PlayerList.class);
            when(server.getPlayerList()).thenReturn(players);
            AtomicInteger tick = new AtomicInteger(1);
            when(server.getTickCount()).thenAnswer(inv -> tick.get());

            INetwork network = mock(INetwork.class);
            IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            ItemStackList list = new ItemStackList();
            ICraftingManager craftingManager = mock(ICraftingManager.class);
            when(network.getItemStorageCache()).thenReturn(cache);
            when(network.getCraftingManager()).thenReturn(craftingManager);
            when(network.canRun()).thenReturn(true);
            when(cache.getList()).thenReturn(list);

            List<ICraftingPattern> patterns = new ArrayList<>();
            when(craftingManager.getPatterns()).thenReturn(patterns);

            ServerPlayer player = mock(ServerPlayer.class);
            UUID pid = UUID.randomUUID();
            when(player.getUUID()).thenReturn(pid);
            when(player.getServer()).thenReturn(server);
            when(players.getPlayer(pid)).thenReturn(player);

            var added = list.add(new ItemStack(Items.DIAMOND, 4));
            List<RSSidePanelDeltaPacket.Entry> sent = new ArrayList<>();

            try (var flag = mockStatic(RSSidePanelFeatureFlag.class);
                 var networks = mockStatic(RSIntegrationNetwork.class);
                 var handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS);
                 var deltaPkt = mockStatic(RSSidePanelDeltaPacket.class, CALLS_REAL_METHODS)) {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                handler.when(() -> RSSidePanelNetworkHandler.dispatchSyncPackets(
                        any(), any(), any(), any(), any(), anyInt(), anyBoolean(), any()))
                        .thenAnswer(inv -> null);
                deltaPkt.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any())).thenAnswer(inv -> {
                    sent.addAll(inv.getArgument(1));
                    return null;
                });

                RSSidePanelNetworkHandler.registerListener(player, network);
                RSSidePanelNetworkHandler.sendSync(player, List.of(added.getId()),
                        List.of(added.getStack()), List.of(1L), List.of(false), 1, true, "rs");

                // 20 tick 后加入钻石合成样板，无需重开侧栏即可由 tick 刷新推送 craftable=true。
                ICraftingPattern diamondPattern = mock(ICraftingPattern.class);
                when(diamondPattern.getOutputs()).thenReturn(
                        NonNullList.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND)));
                patterns.add(diamondPattern);
                tick.set(25);
                RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(
                        TickEvent.Phase.END, () -> true, server));

                assertEquals(1, sent.size());
                assertEquals(added.getId(), sent.get(0).stackId);
                assertTrue(sent.get(0).craftable);
            } finally {
                RSSidePanelNetworkHandler.clearServerState();
                RSIntegrationConfig.SERVER_SPEC.setConfig(null);
            }
        }
    }

}
