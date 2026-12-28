package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.RSOptionalBootstrap;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClientPacketHandler;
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
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.network.NetworkEvent;
import java.util.concurrent.CompletableFuture;
import com.mojang.blaze3d.platform.Window;
import com.mojang.authlib.GameProfile;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraftforge.event.TickEvent;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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

        @Test void dragKeepsPressedCellOrderUntilReleaseDespiteIncomingInventoryChanges() {
            model.fullSync(List.of(first, second), 2, true, "rs");
            var view = new DisplayListManager();
            // 存储顺序 Stone、Dirt，数量降序显示 Dirt、Stone。Ctrl 按下后命中的第二格仍须是 Stone。
            var visible = view.project(model, "", 0, 1, false, true);
            assertEquals(List.of(b, a), visible.stream().map(PanelStack::getId).toList());
            assertSame(visible, view.project(model, "", 0, 1, false, false));

            // 拖选期间原第一格被移除，新物品与新搜索也不能把另一个物品换到指针下。
            UUID apple = UUID.randomUUID();
            model.applyDelta(b, ItemStack.EMPTY, 31L, false, 31L);
            model.applyDelta(apple, new ItemStack(Items.APPLE, 17), 32L, false, 32L);
            model.applyDelta(a, new ItemStack(Items.STONE, 2), 33L, true, 33L);
            var held = view.project(model, "apple", 0, 1, false, false);
            assertSame(visible, held);
            assertNull(model.getById(held.get(0).getId()));
            assertEquals(2, model.getById(held.get(1).getId()).getCount());

            var after = view.project(model, "apple", 0, 1, false, true);
            assertEquals(List.of(apple), after.stream().map(PanelStack::getId).toList());
            view.clear();
            model.fullSync(List.of(first), 1, true, "other");
            assertEquals(List.of(first), view.project(model, "", 0, 0, true, false));
        }

        @Test void incrementalTimeAndQuantityMatchStableFullSortAcrossMixedBatches() {
            var random = new Random(725);
            var initial = new ArrayList<PanelStack>();
            for (int i = 0; i < 200; i++) {
                initial.add(new PanelStack(new UUID(0, i), new ItemStack(Items.STONE, 2), 4, i % 2 == 0));
            }
            for (int mode : List.of(1, 3)) for (boolean ascending : List.of(true, false)) {
                for (int filter : List.of(0, 2)) {
                    model.fullSync(initial, initial.size(), true, "rs");
                    var display = new DisplayListManager();
                    var last = display.project(model, "", filter, mode, ascending, true);
                    for (int frame = 0; frame < 36; frame++) {
                        var old = List.copyOf(last);
                        int count = frame % 5 == 0 ? 160 : 8;
                        for (int i = 0; i < count; i++) {
                            UUID id = new UUID(0, random.nextInt(240));
                            if (i % 7 == 0) model.applyDelta(id, ItemStack.EMPTY, 0, false, frame);
                            if (i % 13 == 0) continue;
                            int quantity = random.nextInt(4) + 1;
                            long time = random.nextInt(5);
                            boolean craftable = random.nextBoolean();
                            if (i % 3 == 0 && model.getById(id) != null)
                                model.applyQuantity(id, quantity, time, craftable, frame);
                            else model.applyDelta(id, new ItemStack(i % 2 == 0 ? Items.STONE : Items.DIRT, quantity),
                                    time, craftable, frame);
                        }
                        assertSame(last, display.project(model, "", filter, mode, ascending, false));
                        var result = display.project(model, "", filter, mode, ascending, true);
                        assertEquals(old, last);
                        var reference = new PanelDataModel();
                        reference.fullSync(model.entries(), model.getTotalSlotCount(), true, "rs");
                        assertEquals(new DisplayListManager().project(reference, "", filter, mode, ascending, true), result);
                        last = result;
                    }
                }
            }
        }

        @Test void qualifiedItemIdFindsRenamedStacksWithoutLosingRegexOrPinyinSearch() {
            var renamed = new PanelStack(a, new ItemStack(Items.STONE)
                    .setHoverName(Component.literal("苹果[样本]")), 0, false);
            var source = List.of(renamed, second);
            assertEquals(List.of(renamed), DisplayListManager.refilter(source, "MINECRAFT:stone", 0));
            assertEquals(List.of(), DisplayListManager.refilter(source, "missing:stone", 0));
            assertEquals(List.of(renamed), DisplayListManager.refilter(source, "^苹.*样本", 0));
            assertEquals(List.of(renamed), DisplayListManager.refilter(source, "pingguo", 0));
            assertEquals(List.of(renamed), DisplayListManager.refilter(source, "[", 0));
        }

        @Test void dragAcrossSortedSlotsKeepsIdsAndRestoresOnlyUnconfirmedItems() {
            model.fullSync(List.of(first, second), 10, true, "rs");
            var view = new DisplayListManager();
            var sorted = view.project(model, "", 0, 1, false, true);
            assertEquals(List.of(second, first), sorted);
            model.predictDistribution(7, sorted.stream().map(PanelStack::getId).toList(), 100);
            var filtered = view.project(model, "", 2, 1, false, true);
            assertEquals(List.of(a), filtered.stream().map(PanelStack::getId).toList());
            assertEquals(2, filtered.get(0).getCount());
            var delta = model.applyDelta(a, new ItemStack(Items.STONE, 7), 200, true, 200);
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

            model.applyDelta(apple, new ItemStack(Items.APPLE, 1), 1L, false, 1L);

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
            model.applyDelta(b, new ItemStack(Items.STONE, 8), 2, true, 3);
            assertEquals(3, model.getById(a).getCount());
            assertEquals(8, model.getById(b).getCount());
            model.applyDelta(a, ItemStack.EMPTY, 3, false, 4);
            assertNull(model.getById(a));
            assertEquals(1, model.getTotalSlotCount());
            assertEquals(b, model.entries().get(0).getId());
        }

        @Test void sameLookingSlotsFollowOnlyTheAuthoritativeUuidAndExactCounts() {
            UUID c = UUID.randomUUID();
            model.fullSync(List.of(first, new PanelStack(b, new ItemStack(Items.STONE, 4), 1, false)),
                    2, true, "rs");
            // 先到新增后到旧槽删除，不能把未知但长得一样的槽位合并进旧 UUID。
            assertEquals(new PanelDataModel.Change(c, Integer.MAX_VALUE), model.applyDelta(c,
                    new ItemStack(Items.STONE, Integer.MAX_VALUE), 2, false, 2));
            assertEquals(3, model.getById(a).getCount());
            assertEquals(4, model.getById(b).getCount());
            assertEquals(Integer.MAX_VALUE, model.getById(c).getCount());
            model.applyDelta(a, ItemStack.EMPTY, 3, false, 3);
            model.applyDelta(c, new ItemStack(Items.STONE, 12), 4, false, 4);
            assertEquals(12, model.getById(c).getCount());
            assertNull(model.applyDelta(a, ItemStack.EMPTY, 5, false, 5));
            assertEquals(2, model.getTotalSlotCount());
        }

        @Test void inPlaceQuantityUpdatePublishesNewImmutableSnapshotWithoutMutatingPreviousOne() {
            model.fullSync(List.of(first, second), 2, true, "rs");
            var view = new DisplayListManager();
            // 按名称升序：Dirt(b, 6), Stone(a, 3)
            var before = view.project(model, "", 0, 0, true, true);
            assertEquals(List.of(b, a), before.stream().map(PanelStack::getId).toList());
            assertEquals(3, before.get(1).getCount());

            // 仅数量变化触发增量槽位替换路径
            model.applyDelta(a, new ItemStack(Items.STONE, 27), 40, true, 1);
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

            model.applyDelta(a, quantityDependentStack(9), 1, false, 1);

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

            model.applyDelta(a, quantityDependentStack(9), 1, false, 1);
            assertEquals(2, view.project(model, "#manyunits", 0, 0, true, true).size());

            model.applyDelta(a, quantityDependentStack(1), 2, false, 2);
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
        private long nextGeneration;

        @BeforeEach
        void start() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            SyncHandler.openView();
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
                    1, true, "test", 0, 1, ++nextGeneration));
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
                assertNull(entry(), "已知不完整的目录不能交付或继续点击");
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
            SyncHandler.openView();
            SyncHandler.onSyncReceived(chunk(1, 0, id, 7));
            assertNull(entry());
            SyncHandler.onSyncReceived(chunk(1, 1, second, 8));
            assertEquals(7, entry().getCount());
            assertEquals(8, RSSidePanelClient.dataModel.getById(second).getCount());
        }

        @Test void completeCatalogBeyondLocalLimitAcceptsNewRowsAndIgnoresReplayedSnapshot() {
            int rows = 1157;
            int chunkSize = RSSidePanelSyncPacket.CHUNK_SIZE;
            int chunks = (rows + chunkSize - 1) / chunkSize;
            var packets = new ArrayList<RSSidePanelSyncPacket>();
            for (int from = 0; from < rows; from += chunkSize) {
                var ids = new ArrayList<UUID>();
                var items = new ArrayList<ItemStack>();
                var times = new ArrayList<Long>();
                var flags = new ArrayList<Boolean>();
                for (int i = from; i < Math.min(rows, from + chunkSize); i++) {
                    ids.add(new UUID(0, i));
                    items.add(new ItemStack(Items.STONE, i + 1));
                    times.add((long) i);
                    flags.add(false);
                }
                packets.add(new RSSidePanelSyncPacket(ids, items, times, flags, rows, true,
                        "rs", from / chunkSize, chunks, 9));
            }
            var model = RSSidePanelClient.dataModel;
            var display = new DisplayListManager();
            long beforeRevision = model.structureRevision();
            var beforeView = display.project(model, "", 0, 1, false, true);
            for (int i = 1; i < chunks; i++) {
                SyncHandler.onSyncReceived(packets.get(i));
                assertEquals(beforeRevision, model.structureRevision());
                assertSame(beforeView, display.project(model, "", 0, 1, false, true),
                        "尚未发布的分片不应触发整库重排");
            }
            assertEquals(8, entry().getCount(), "拼装期间不对外发布半张表");
            assertEquals(0L, SyncHandler.appliedGeneration());
            assertEquals(chunks - 1, SyncHandler.receivedSnapshotChunks());
            SyncHandler.onSyncReceived(packets.get(0));
            assertEquals(beforeRevision + 1, model.structureRevision(), "整代快照只发布一次");
            assertEquals(rows, display.project(model, "", 0, 1, false, true).size());
            assertEquals(rows, model.entries().size());
            assertEquals(9L, SyncHandler.appliedGeneration());
            assertNull(entry());
            UUID first = new UUID(0, 0), last = new UUID(0, rows - 1), extra = new UUID(0, rows);
            assertEquals(rows, model.getById(last).getCount());
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(first, ItemStack.EMPTY, 1, false));
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(extra,
                    new ItemStack(Items.STONE, Integer.MAX_VALUE), 2, false));
            packets.forEach(SyncHandler::onSyncReceived);
            assertNull(model.getById(first));
            assertEquals(Integer.MAX_VALUE, model.getById(extra).getCount());
            assertEquals(rows, model.getTotalSlotCount());
        }

        @Test void closeRollsBackPredictionsAndAcceptsInFlightChangesOnlyUntilCloseAck() {
            var model = RSSidePanelClient.dataModel;
            var display = new DisplayListManager();
            var before = display.project(model, "", 0, 3, false, true);
            extract(3);
            assertEquals(5, entry().getCount());
            SyncHandler.closeView();
            assertNull(entry());
            assertFalse(model.networkAvailable());
            assertTrue(display.project(model, "", 0, 3, false, false).isEmpty());
            SyncHandler.openView();
            SyncHandler.onSyncReceived(emptySnapshot(2, RSSidePanelSyncPacket.CLOSED_SESSION));
            SyncHandler.onSyncReceived(RSSidePanelSyncPacket.resumed(1, "rs", 3, 1));
            assertEquals(8, entry().getCount());
            assertEquals(8, before.get(0).getCount());
            SyncHandler.closeView();
            SyncHandler.onWireDeltas(3, List.of(RSSidePanelDeltaPacket.Entry.quantity(id, 16, 50, true, 0)));
            SyncHandler.onSyncReceived(emptySnapshot(4, RSSidePanelSyncPacket.CLOSED_SESSION));
            SyncHandler.openView();
            SyncHandler.onWireDeltas(3, List.of(RSSidePanelDeltaPacket.Entry.quantity(id, 99, 51, true, 0)));
            var extra = UUID.randomUUID();
            SyncHandler.onWireDeltas(5, List.of(new RSSidePanelDeltaPacket.Entry(extra, new ItemStack(Items.APPLE), 60, false)));
            assertNull(entry());
            assertEquals(0, SyncHandler.appliedGeneration());
            SyncHandler.onSyncReceived(RSSidePanelSyncPacket.resumed(2, "renamed", 5, 3));
            assertEquals(16, entry().getCount());
            assertEquals("renamed", model.networkName());
            assertEquals(extra, display.project(model, "", 0, 3, false, true).get(0).getId());
            assertEquals(5, SyncHandler.appliedGeneration());
        }

        @Test void inconsistentResumeCannotExposeAStaleRow() {
            try (var request = mockStatic(RSSidePanelRequestPacket.class)) {
                SyncHandler.closeView();
                SyncHandler.onSyncReceived(emptySnapshot(2, RSSidePanelSyncPacket.CLOSED_SESSION));
                SyncHandler.openView();
                SyncHandler.onSyncReceived(RSSidePanelSyncPacket.resumed(2, "rs", 3, 1));
                assertNull(entry());
                assertEquals(0, SyncHandler.appliedGeneration());
                request.verify(RSSidePanelRequestPacket::sendRequestSync);
            }
        }

        @Test void revocationAndCloseBarriersNeverRepublishAnOldDirectory() {
            SyncHandler.closeView();
            SyncHandler.openView();
            var old = chunk(3, 0, id, 99);
            SyncHandler.onSyncReceived(old);
            SyncHandler.onSyncReceived(chunk(3, 1, UUID.randomUUID(), 22));
            assertNull(entry());
            SyncHandler.onSyncReceived(emptySnapshot(4, 0)); // 普通撤权不能冒充 close 确认
            SyncHandler.onSyncReceived(chunk(5, 0, id, 99));
            assertEquals(0, SyncHandler.expectedSnapshotChunks());
            SyncHandler.onSyncReceived(emptySnapshot(6, RSSidePanelSyncPacket.CLOSED_SESSION));
            UUID other = UUID.randomUUID();
            SyncHandler.onSyncReceived(chunk(7, 0, id, 4));
            SyncHandler.onSyncReceived(chunk(7, 1, other, 2));
            assertEquals(4, entry().getCount());
            assertEquals(7L, SyncHandler.appliedGeneration());
            SyncHandler.onSyncReceived(emptySnapshot(8, 0));
            SyncHandler.onSyncReceived(chunk(7, 0, id, 99));
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.STONE, 44), 3, false));
            assertNull(entry());
            assertFalse(RSSidePanelClient.dataModel.networkAvailable());
            assertEquals(0L, SyncHandler.appliedGeneration());
            assertEquals(0, RSSidePanelClient.dataModel.getTotalSlotCount());
        }

        @Test void disabledPacketBridgeStillConsumesCloseAndRevocationButNeverInventory() {
            Minecraft game = mock(Minecraft.class);
            game.player = mock(LocalPlayer.class);
            try (var minecraft = mockStatic(Minecraft.class); var flag = mockStatic(RSSidePanelFeatureFlag.class)) {
                minecraft.when(Minecraft::getInstance).thenReturn(game);
                SyncHandler.closeView();
                SyncHandler.openView();
                RSSidePanelClientPacketHandler.onSync(emptySnapshot(3, RSSidePanelSyncPacket.CLOSED_SESSION));
                var online = new RSSidePanelSyncPacket(List.of(id), List.of(new ItemStack(Items.STONE, 19)),
                        List.of(1L), List.of(false), 1, true, "new", 0, 1, 4L);
                RSSidePanelClientPacketHandler.onSync(online);
                assertNull(entry(), "禁用时不接收库存");
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                RSSidePanelClientPacketHandler.onSync(online);
                assertEquals(19, entry().getCount(), "关闭确认已消费，重新启用无需重连");
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(false);
                RSSidePanelClientPacketHandler.onSync(emptySnapshot(5, 0));
                assertNull(entry(), "撤权必须清除旧目录");
            }
        }

        private RSSidePanelSyncPacket emptySnapshot(long generation, int count) {
            return new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                    count, false, "", 0, 1, generation);
        }

        @Test void streamedTailAndNewGenerationDeltasAreIsolatedEvenWhenDeliveredFirst() {
            var other = UUID.randomUUID();
            var head = new RSSidePanelSyncPacket(List.of(id), List.of(new ItemStack(Items.STONE, 10)), List.of(1L),
                    List.of(false), 2, true, "stream", 0, 0, 8);
            var tail = new RSSidePanelSyncPacket(List.of(other), List.of(new ItemStack(Items.DIRT, 3)), List.of(1L),
                    List.of(false), 2, true, "stream", 1, 2, 8);
            SyncHandler.onWireDeltas(8, List.of(RSSidePanelDeltaPacket.Entry.quantity(id, 6, 3, false, 0)));
            SyncHandler.onSyncReceived(tail);
            SyncHandler.onSyncReceived(tail);
            assertEquals(0L, SyncHandler.appliedGeneration());
            SyncHandler.onWireDeltas(7, List.of(RSSidePanelDeltaPacket.Entry.quantity(id, 999, 4, false, 0)));
            SyncHandler.onSyncReceived(head);
            assertEquals(8L, SyncHandler.appliedGeneration());
            assertEquals(6, entry().getCount());
            SyncHandler.onWireDeltas(7, List.of(RSSidePanelDeltaPacket.Entry.quantity(id, 111, 5, false, 0)));
            assertEquals(6, entry().getCount());
        }

        @Test void quickCountAcknowledgmentsDoNotPredictOrOverwriteNewerReceiptsOrGenerations() {
            var row = new RSSidePanelSyncPacket(List.of(id), List.of(new ItemStack(Items.STONE, 15)),
                    List.of(1L), List.of(false), 1, true, "stream", 0, RSSidePanelSyncPacket.EARLY_SHELF, 8);
            SyncHandler.onSyncReceived(row);
            assertEquals(15, SyncHandler.previewRows().get(0).getCount());
            for (long op : List.of(11L, 9L, 11L)) {
                var reply = new RSSidePanelOperationResultPacket(op, true, id, 1,
                        RSSidePanelOperationResultPacket.ErrorCode.NONE,
                        new RSSidePanelOperationResultPacket.ShelfCount(8, op == 11 ? 9 : 13));
                SyncHandler.onOperationResult(reply);
                assertEquals(9, SyncHandler.previewRows().get(0).getCount());
            }
            SyncHandler.onSyncReceived(emptySnapshot(9, 0));
            SyncHandler.onOperationResult(new RSSidePanelOperationResultPacket(15, true, id, 1,
                    RSSidePanelOperationResultPacket.ErrorCode.NONE, new RSSidePanelOperationResultPacket.ShelfCount(8, 7)));
            assertTrue(SyncHandler.previewRows().isEmpty());
            assertEquals(0, SyncHandler.appliedGeneration());
        }

        @Test void openEndedStreamWithoutTailExpiresAndAStaleShelfCannotReviveIt() {
            try (var request = mockStatic(RSSidePanelRequestPacket.class)) {
                var head = new RSSidePanelSyncPacket(List.of(id), List.of(new ItemStack(Items.STONE, 8)), List.of(1L),
                        List.of(false), 2, true, "stream", 0, 0, 8);
                SyncHandler.onSyncReceived(head);
                SyncHandler.checkSnapshotTimeout(System.currentTimeMillis()+11_000);
                request.verify(RSSidePanelRequestPacket::sendRequestSync);
                SyncHandler.onSyncReceived(new RSSidePanelSyncPacket(head.ids, head.items, head.timestamps, head.craftableFlags,
                        1, true, "stream", 0, RSSidePanelSyncPacket.EARLY_SHELF, 8));
                assertEquals(0, SyncHandler.shelfGeneration());
                assertEquals(0, SyncHandler.appliedGeneration());
            }
        }

        @Test void compactCountsKeepIdentityAfterZeroPredictionAndAfterBufferedInsertion() {
            extract(8);
            SyncHandler.onDeltaReceived(RSSidePanelDeltaPacket.Entry.quantity(id, Integer.MAX_VALUE, 5, true, 0));
            assertEquals(Integer.MAX_VALUE, entry().getCount());
            assertTrue(entry().getStackView().is(Items.STONE));

            UUID other = UUID.randomUUID(), added = UUID.randomUUID();
            SyncHandler.onSyncReceived(chunk(3, 0, id, 4));
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(added, new ItemStack(Items.APPLE, 4), 1, false));
            SyncHandler.onDeltaReceived(RSSidePanelDeltaPacket.Entry.quantity(added, 2, 2, true, 0));
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(id, ItemStack.EMPTY, 2, false));
            SyncHandler.onDeltaReceived(new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.DIRT, 3), 3, false));
            SyncHandler.onSyncReceived(chunk(3, 1, other, 8));
            var incoming = RSSidePanelClient.dataModel.getById(added);
            assertEquals(2, incoming.getCount());
            assertTrue(incoming.getStackView().is(Items.APPLE));
            assertTrue(incoming.craftable);
            assertEquals(3, entry().getCount());
            assertTrue(entry().getStackView().is(Items.DIRT));
        }

        @Test void unknownCompactRowRequestsOnlyOneRecoveryEvenDuringReplay() {
            UUID unknown = UUID.randomUUID(), other = UUID.randomUUID();
            var missing = RSSidePanelDeltaPacket.Entry.quantity(unknown, 12, 2, false, 0);
            try (var request = mockStatic(RSSidePanelRequestPacket.class)) {
                SyncHandler.onSyncReceived(chunk(2, 0, id, 5));
                SyncHandler.onDeltaReceived(missing);
                SyncHandler.onSyncReceived(chunk(2, 1, other, 4));
                SyncHandler.onDeltaReceived(missing);
                request.verify(RSSidePanelRequestPacket::sendRequestSync);
                assertEquals(0L, SyncHandler.appliedGeneration());
                assertTrue(SyncHandler.waitingForFirstSnapshot());
                assertNull(entry());
                SyncHandler.onSyncReceived(chunk(3, 0, id, 7));
                SyncHandler.onSyncReceived(chunk(3, 1, other, 8));
                assertEquals(3L, SyncHandler.appliedGeneration());
                SyncHandler.onDeltaReceived(missing);
                SyncHandler.onDeltaReceived(missing);
                request.verify(RSSidePanelRequestPacket::sendRequestSync, times(2));
                assertNull(entry());
            }
        }

        @Test void firstVerifiedPageProvidesBoundedReadOnlyPreviewWithoutInstallingHalfTheCatalog() {
            SyncHandler.onSyncReceived(emptySnapshot(2, 0));
            var ids = new ArrayList<UUID>();
            var items = new ArrayList<ItemStack>();
            var times = new ArrayList<Long>();
            var flags = new ArrayList<Boolean>();
            for (int i = 0; i < 80; i++) {
                ids.add(new UUID(13, i));
                items.add(new ItemStack(Items.STONE, 3 + i));
                times.add(1L);
                flags.add(false);
            }
            var page = new RSSidePanelSyncPacket(ids, items, times, flags, 81, true, "rs", 1, 2, 3);
            SyncHandler.onSyncReceived(page);
            var preview = SyncHandler.previewRows();
            assertEquals(36, preview.size());
            assertThrows(UnsupportedOperationException.class, preview::clear);
            assertEquals(ids.get(35), preview.get(35).getId());
            assertNull(RSSidePanelClient.dataModel.getById(ids.get(35)));
            assertEquals(0L, SyncHandler.appliedGeneration());
            SyncHandler.onSyncReceived(page);
            assertSame(preview, SyncHandler.previewRows());
            var first = new RSSidePanelSyncPacket(List.of(id), List.of(new ItemStack(Items.APPLE, 1)),
                    List.of(0L), List.of(false), 81, true, "rs", 0, 2, 3);
            SyncHandler.onSyncReceived(first);
            assertTrue(SyncHandler.previewRows().isEmpty());
            assertSame(preview.get(35), RSSidePanelClient.dataModel.getById(ids.get(35)),
                    "预览引用已验证的真实行，不再深拷贝物品");
            assertEquals(81, RSSidePanelClient.dataModel.getTotalSlotCount());
            assertEquals(3L, SyncHandler.appliedGeneration());
            SyncHandler.onSyncReceived(chunk(4, 0, id, 5));
            assertTrue(SyncHandler.previewRows().isEmpty(), "同网刷新时已有完整目录，不用局部预览覆盖");
            SyncHandler.onSyncReceived(emptySnapshot(5, 0));
            SyncHandler.onSyncReceived(chunk(6, 0, id, 6));
            assertFalse(SyncHandler.previewRows().isEmpty());
            SyncHandler.onSyncReceived(emptySnapshot(7, 0));
            assertTrue(SyncHandler.previewRows().isEmpty(), "撤权立即丢弃预览");
        }

        @Test void fragmentOfFirstPageLocksOldActionsAndPreservesEarlyDelta() {
            UUID other = UUID.randomUUID();
            assertTrue(SyncHandler.acceptsFragment(2, true));
            SyncHandler.fragmentProgress(2, true, System.currentTimeMillis());
            assertEquals(0L, SyncHandler.appliedGeneration());
            assertFalse(SyncHandler.acceptsFragment(1, false));
            SyncHandler.onDeltaReceived(RSSidePanelDeltaPacket.Entry.quantity(id, 13, 8, false, 0));
            SyncHandler.onSyncReceived(chunk(2, 0, id, 7));
            SyncHandler.onSyncReceived(chunk(2, 1, other, 4));
            assertEquals(13, entry().getCount());
            assertEquals(2L, SyncHandler.appliedGeneration());
            assertFalse(SyncHandler.acceptsFragment(2, true));
            assertTrue(SyncHandler.acceptsFragment(2, false));
            SyncHandler.closeView();
            assertFalse(SyncHandler.acceptsFragment(3, true));
            assertFalse(SyncHandler.acceptsFragment(2, false));
        }

        @Test void stalledSnapshotRequestsRecoveryWithoutInstallingOrRevivingPartialRows() {
            try (var request = mockStatic(RSSidePanelRequestPacket.class)) {
                UUID other = UUID.randomUUID();
                SyncHandler.onSyncReceived(chunk(10, 0, id, 50));
                SyncHandler.checkSnapshotTimeout(System.currentTimeMillis() + 20_000);
                request.verify(RSSidePanelRequestPacket::sendRequestSync);
                SyncHandler.onSyncReceived(chunk(10, 1, other, 8));
                assertNull(entry());
                assertTrue(SyncHandler.waitingForFirstSnapshot());
                SyncHandler.onSyncReceived(chunk(11, 0, id, 6));
                SyncHandler.onSyncReceived(chunk(11, 1, other, 7));
                assertEquals(6, entry().getCount());
                assertFalse(SyncHandler.waitingForFirstSnapshot());
            }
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
        void expandedButtonsStayInsideWhileCollapsedHandleCanDockFlush() {
            int oldX = SidePanelState.panelX;
            int oldY = SidePanelState.panelY;
            int oldRows = SidePanelState.visibleRows;
            boolean oldHidden = SidePanelState.panelHidden;
            try {
                SidePanelState.panelHidden = false;
                SidePanelState.panelX = 0;
                SidePanelState.panelY = 10_000;
                SidePanelState.visibleRows = 3;

                SidePanelState.clampPanelToScreen(800, 600);

                assertTrue(SidePanelState.panelX >= SidePanelLayout.SIDE_BTN_LEFT_MARGIN);
                assertTrue(SidePanelState.panelY + SidePanelLayout.SIDE_BTN_COLUMN_H <= 600);

                SidePanelState.panelHidden = true;
                SidePanelState.panelX = -100;
                SidePanelState.panelY = 10_000;
                SidePanelState.clampPanelToScreen(800, 600);
                assertEquals(0, SidePanelState.panelX);
                assertEquals(600 - SidePanelState.panelHeight(), SidePanelState.panelY);
            } finally {
                SidePanelState.panelHidden = oldHidden;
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
        @BeforeEach void configure() {
            RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
            RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(36);
        }

        @AfterEach void resetConfig() {
            RSSidePanelNetworkHandler.clearServerState();
            RSIntegrationConfig.SERVER_SPEC.setConfig(null);
        }

        /** 真实 RS 列表、监听器、同步调度；只替换玩家连接和数据包出口。 */
        private final class Fixture implements AutoCloseable {
            final MinecraftServer server = mock(MinecraftServer.class);
            final PlayerList online = mock(PlayerList.class);
            final INetwork network = mock(INetwork.class);
            final IStorageCache<ItemStack> cache = mock(IStorageCache.class);
            final ItemStackList list = new ItemStackList();
            final Map<UUID, ServerPlayer> connections = new LinkedHashMap<>();
            final Map<UUID, List<RSSidePanelSyncPacket>> packets = new LinkedHashMap<>();
            final Map<UUID, List<RSSidePanelDeltaPacket.Entry>> deltas = new LinkedHashMap<>();
            final AtomicInteger tick = new AtomicInteger(1);
            final MockedStatic<RSSidePanelFeatureFlag> flag = mockStatic(RSSidePanelFeatureFlag.class);
            final MockedStatic<RSIntegrationNetwork> access = mockStatic(RSIntegrationNetwork.class);
            final MockedStatic<RSSidePanelNetworkHandler> handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS);
            final MockedStatic<RSSidePanelDeltaPacket> delta = mockStatic(RSSidePanelDeltaPacket.class, CALLS_REAL_METHODS);
            Fixture() {
                flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
                when(server.getPlayerList()).thenReturn(online);
                when(server.getTickCount()).thenAnswer(inv -> tick.get());
                when(online.getPlayer(any(UUID.class))).thenAnswer(inv -> connections.get(inv.getArgument(0)));
                when(network.getItemStorageCache()).thenReturn(cache);
                when(network.canRun()).thenReturn(true);
                when(cache.getList()).thenReturn(list);
                handler.when(() -> RSSidePanelNetworkHandler.sendChunk(any(), any())).thenAnswer(inv -> {
                    ServerPlayer player = inv.getArgument(0);
                    packets.get(player.getUUID()).add(inv.getArgument(1));
                    return null;
                });
                handler.when(() -> RSSidePanelNetworkHandler.sendMachineState(any())).thenAnswer(inv -> null);
                delta.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any(), anyLong())).thenAnswer(inv -> {
                    ServerPlayer player = inv.getArgument(0);
                    deltas.get(player.getUUID()).addAll(inv.getArgument(1));
                    return null;
                });
            }
            ServerPlayer open() {
                var player = mock(ServerPlayer.class);
                UUID id = UUID.randomUUID();
                when(player.getUUID()).thenReturn(id);
                when(player.getServer()).thenReturn(server);
                connections.put(id, player);
                packets.put(id, new ArrayList<>());
                deltas.put(id, new ArrayList<>());
                access.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(network);
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, true));
                return player;
            }
            IStorageCacheListener<ItemStack> listener() {
                var capture = ArgumentCaptor.forClass(IStorageCacheListener.class);
                verify(cache, times(1)).addListener(capture.capture());
                return capture.getValue();
            }
            void step() {
                tick.incrementAndGet();
                RSSidePanelNetworkHandler.onServerTickEnd(new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, server));
            }
            void drain() {
                for (int i = 0; RSSidePanelNetworkHandler.hasPendingWork() && i < 10000; i++) step();
                assertFalse(RSSidePanelNetworkHandler.hasPendingWork(), "每个订阅者都必须在预算内完成");
            }
            List<RSSidePanelSyncPacket> pages(ServerPlayer player) { return packets.get(player.getUUID()); }
            @Override public void close() {
                try { RSSidePanelNetworkHandler.clearServerState(); }
                finally { delta.close(); handler.close(); access.close(); flag.close(); }
            }
        }

        @Test void unchangedResumeSendsOnlyConfirmationThenRepeatedChangesSendOneFinalCount() {
            try (var f = new Fixture()) {
                var stack = new ItemStack(Items.STONE, 48);
                var row = f.list.add(stack);
                var player = f.open();
                var id = player.getUUID();
                f.drain();
                var listener = f.listener();
                var pages = f.pages(player);
                long first = pages.get(0).generation;
                RSSidePanelNetworkHandler.closeSession(player);
                assertFalse(RSSidePanelNetworkHandler.hasListener(id));
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(id, f.network, first));
                RSSidePanelNetworkHandler.deferOpen(player, first);
                f.step();
                assertFalse(RSSidePanelNetworkHandler.hasListener(id));
                f.step();
                f.drain();
                assertEquals(3, pages.size());
                var ack = pages.get(2);
                assertEquals(RSSidePanelSyncPacket.RESUMED, ack.totalChunks);
                assertTrue(ack.items.isEmpty());
                assertTrue(ack.generation > first);
                assertEquals(first, ack.cachedGeneration);
                assertTrue(RSSidePanelNetworkHandler.matchesSubscription(id, f.network, ack.generation));

                RSSidePanelNetworkHandler.closeSession(player);
                for (int i = 0; i < 8; i++) {
                    listener.onChanged(f.list.remove(stack, 1));
                    f.step();
                }
                assertEquals(4, pages.size());
                assertTrue(f.deltas.get(id).isEmpty());
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false, ack.generation));
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(id, f.network, ack.generation));
                f.drain();
                assertEquals(5, pages.size());
                var next = pages.get(4);
                assertEquals(RSSidePanelSyncPacket.RESUMED, next.totalChunks);
                assertEquals(1, f.deltas.get(id).size());
                var change = f.deltas.get(id).get(0);
                assertTrue(change.quantityOnly());
                assertEquals(row.getId(), change.stackId);
                assertEquals(40, change.count());
                assertTrue(RSSidePanelNetworkHandler.matchesSubscription(id, f.network, next.generation));
                verify(f.cache, times(1)).addListener(any());
            }
        }

        @Test void pausedReaderReplaysAddAndRemoveWhileAnotherReaderContinues() {
            try (var f = new Fixture()) {
                var stone = new ItemStack(Items.STONE, 3);
                var old = f.list.add(stone);
                var a = f.open();
                var b = f.open();
                f.drain();
                long base = f.pages(a).get(0).generation;
                RSSidePanelNetworkHandler.closeSession(a);
                var listener = f.listener();
                listener.onChanged(f.list.remove(stone, 3));
                f.drain();
                var added = f.list.add(new ItemStack(Items.DIRT, 12));
                listener.onChanged(added);
                f.drain();
                f.step();
                assertEquals(2, f.deltas.get(b.getUUID()).size());
                assertTrue(f.deltas.get(a.getUUID()).isEmpty());
                assertTrue(RSSidePanelNetworkHandler.startRefresh(a, false, base));
                f.drain();
                var replay = f.deltas.get(a.getUUID());
                assertEquals(2, replay.size());
                assertEquals(old.getId(), replay.get(0).stackId);
                assertTrue(replay.get(0).stack.isEmpty());
                assertEquals(added.getId(), replay.get(1).stackId);
                assertEquals(12, replay.get(1).count());
                assertEquals(RSSidePanelSyncPacket.RESUMED, f.pages(a).get(2).totalChunks);
                assertEquals(2, f.deltas.get(b.getUUID()).size());
            }
        }

        @Test void sharedHistoryKeepsOnlyTheLastCountAndKnowsWhichReaderNeedsTheTemplate() {
            var history = new SidePanelResumeHistory();
            var catalog = new SidePanelCatalog<RSSidePanelDeltaPacket.Entry>(4);
            var id = UUID.randomUUID();
            var a = UUID.randomUUID();
            var b = UUID.randomUUID();
            var row = new RSSidePanelDeltaPacket.Entry(id, new ItemStack(Items.STONE, 2), 1, false);
            catalog.publish(id, row, false, row);
            history.pause(a, 0, catalog); // 旧读者还没收到新增行
            history.pause(b, 1, catalog);
            catalog.discardThrough(1);
            for (int i = 1; i <= 10000; i++) {
                var count = RSSidePanelDeltaPacket.Entry.quantity(id, i, i, false, 0);
                catalog.publish(id, row.withMetadata(i, i, false), false, count);
                history.record(catalog.sequence(), count);
                catalog.discardThrough(catalog.sequence());
            }
            assertTrue(history.covers(0));
            var added = history.replay(0, catalog);
            assertEquals(1, added.size());
            assertFalse(added.get(0).quantityOnly());
            assertEquals(10000, added.get(0).count());
            history.forget(a);
            var quantity = history.replay(1, catalog);
            assertEquals(1, quantity.size());
            assertTrue(quantity.get(0).quantityOnly());
            assertEquals(10000, quantity.get(0).count());
            assertTrue(history.replay(catalog.sequence(), catalog).isEmpty());
            history.forget(b);
            assertTrue(history.empty());
        }

        @Test void multiPageResumeStaysHiddenUntilTheFinalConfirmation() {
            RSSidePanelClient.clearOnLogout();
            try (var f = new Fixture()) {
                var items = new ArrayList<ItemStack>();
                for (int i = 0; i < 1100; i++) {
                    var stack = new ItemStack(Items.STONE, 10);
                    stack.getOrCreateTag().putInt("index", i);
                    items.add(stack.copy());
                    f.list.add(stack);
                }
                var player = f.open();
                f.drain();
                SyncHandler.openView();
                var pages = f.pages(player);
                pages.forEach(SyncHandler::onSyncReceived);
                long base = SyncHandler.appliedGeneration();
                assertTrue(base > 0);
                SyncHandler.closeView();
                RSSidePanelNetworkHandler.closeSession(player);
                SyncHandler.onSyncReceived(pages.get(pages.size() - 1));
                var listener = f.listener();
                for (var stack : items) listener.onChanged(f.list.remove(stack, 1));
                SyncHandler.openView();
                var received = new AtomicInteger();
                f.delta.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any(), anyLong())).thenAnswer(inv -> {
                    List<RSSidePanelDeltaPacket.Entry> batch = inv.getArgument(1);
                    long generation = inv.getArgument(2);
                    SyncHandler.onWireDeltas(generation, batch);
                    received.addAndGet(batch.size());
                    assertFalse(RSSidePanelClient.dataModel.networkAvailable());
                    assertFalse(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), f.network, generation));
                    return null;
                });
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false, base));
                f.drain();
                assertEquals(items.size(), received.get());
                var ack = pages.get(pages.size() - 1);
                assertEquals(RSSidePanelSyncPacket.RESUMED, ack.totalChunks);
                SyncHandler.onSyncReceived(ack);
                assertEquals(ack.generation, SyncHandler.appliedGeneration());
                assertEquals(items.size(), RSSidePanelClient.dataModel.getTotalSlotCount());
                assertTrue(RSSidePanelClient.dataModel.entryValues().stream().allMatch(row -> row.getCount() == 9));
            } finally {
                RSSidePanelClient.clearOnLogout();
            }
        }

        @Test void pausedReaderExpiresOrLosesAccessWithoutPublishingAnOldCatalog() {
            try (var f = new Fixture()) {
                f.list.add(new ItemStack(Items.DIAMOND, 8));
                var player = f.open();
                f.drain();
                long first = f.pages(player).get(0).generation;
                RSSidePanelNetworkHandler.closeSession(player);
                RSSidePanelNetworkHandler.expirePaused(System.nanoTime() + RSSidePanelSyncPacket.CACHE_NANOS);
                verify(f.cache).removeListener(any());
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false, first));
                f.drain();
                var fresh = f.pages(player).get(2);
                assertEquals(1, fresh.items.size());
                RSSidePanelNetworkHandler.closeSession(player);
                f.access.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(null);
                assertFalse(RSSidePanelNetworkHandler.startRefresh(player, false, fresh.generation));
                assertFalse(f.pages(player).get(4).networkAvailable);
                assertFalse(RSSidePanelNetworkHandler.hasListener(player.getUUID()));
                verify(f.cache, times(2)).removeListener(any());
            }
        }

        @Test void changedStorageCacheAndInvalidationsCannotResumeAnOldGeneration() {
            try (var f = new Fixture()) {
                f.list.add(new ItemStack(Items.APPLE, 8));
                var player = f.open();
                f.drain();
                long first = f.pages(player).get(0).generation;
                RSSidePanelNetworkHandler.closeSession(player);
                var other = new ItemStackList();
                other.add(new ItemStack(Items.DIAMOND, 3));
                IStorageCache<ItemStack> replacement = mock(IStorageCache.class);
                when(replacement.getList()).thenReturn(other);
                when(f.network.getItemStorageCache()).thenReturn(replacement);
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false, first));
                f.drain();
                var fresh = f.pages(player).get(2);
                assertEquals(Items.DIAMOND, fresh.items.get(0).getItem());
                verify(f.cache).removeListener(any());
                RSSidePanelNetworkHandler.closeSession(player);
                var capture = ArgumentCaptor.forClass(IStorageCacheListener.class);
                verify(replacement).addListener(capture.capture());
                capture.getValue().onInvalidated();
                f.step();
                verify(replacement).removeListener(any());
                assertEquals(4, f.pages(player).size());
                assertFalse(RSSidePanelNetworkHandler.hasListener(player.getUUID()));
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false, fresh.generation));
                f.drain();
                assertEquals(1, f.pages(player).get(4).items.size());
            }
        }

        @Test void resumeFramesRoundTripAndRejectConflictingModes() {
            var wire = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new RSSidePanelRequestPacket(false, false, 135L).encode(wire);
                assertEquals(135, RSSidePanelRequestPacket.decode(wire).cachedGeneration);
                assertThrows(IllegalArgumentException.class, () -> new RSSidePanelRequestPacket(true, false, 1));
                RSSidePanelSyncPacket.resumed(6100, "test", 138, 135).encode(wire);
                var ack = RSSidePanelSyncPacket.decode(wire);
                assertEquals(135, ack.cachedGeneration);
                assertEquals(138, ack.generation);
                assertEquals(6100, ack.totalSlotCount);
                assertEquals(RSSidePanelSyncPacket.RESUMED, ack.totalChunks);
                assertEquals(0, wire.readableBytes());
            } finally { wire.release(); }
        }

        @Test void heavyweightFirstPageDoublesAsShelfWithoutRepeatingAnyTemplate() {
            RSSidePanelClient.clearOnLogout();
            try (var f = new Fixture()) {
                for (int i = 0; i < 160; i++) {
                    var stack = new ItemStack(Items.WRITTEN_BOOK, 3);
                    stack.getOrCreateTag().putString("content", "x".repeat(9000) + i);
                    f.list.add(stack);
                }
                var player = f.open();
                for (int i = 0; f.pages(player).isEmpty() && i < 500; i++) f.step();
                var first = f.pages(player).get(0);
                assertTrue(first.quickFirst);
                assertEquals(0, first.totalChunks);
                assertTrue(first.items.size() > RSSidePanelSyncPacket.SHELF_ROWS);
                SyncHandler.openView();
                var wire = new FriendlyByteBuf(Unpooled.buffer());
                try { first.encode(wire); SyncHandler.onSyncReceived(RSSidePanelSyncPacket.decode(wire)); }
                finally { wire.release(); }
                assertEquals(first.generation, SyncHandler.shelfGeneration());
                assertEquals(8, SyncHandler.previewRows().size());
                assertTrue(RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), f.network, first.generation, first.ids.get(7)));
                assertFalse(RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), f.network, first.generation, first.ids.get(8)));
                assertEquals(0L, SyncHandler.appliedGeneration());
                assertEquals(1, f.pages(player).size(), "首张大页可点击，但不应偷跑下一张大页");
                for (int i = 0; RSSidePanelNetworkHandler.hasPendingWork() && i < 500; i++) {
                    int before = f.pages(player).size();
                    f.step();
                    assertTrue(f.pages(player).size() - before <= 1, "单读者每刻至多一张重页");
                }
                assertFalse(RSSidePanelNetworkHandler.hasPendingWork(), "限速不能丢页或饿死读者");
                assertFalse(f.pages(player).stream().anyMatch(page -> page.totalChunks == RSSidePanelSyncPacket.EARLY_SHELF));
                assertEquals(160, f.pages(player).stream().mapToInt(page -> page.items.size()).sum(), "大模板只传一次");
                f.pages(player).stream().skip(1).forEach(SyncHandler::onSyncReceived);
                assertEquals(first.generation, SyncHandler.appliedGeneration());
                assertNotNull(RSSidePanelClient.dataModel.getById(first.ids.get(8)));
            } finally { RSSidePanelClient.clearOnLogout(); }
        }

        @Test void fragmentedFirstRowOnlyAuthorizesAfterAllBytesAreSentAndDecoded() {
            RSSidePanelClient.clearOnLogout();
            try (var f = new Fixture(); var fragments = mockStatic(RSSidePanelFragmentPacket.class, CALLS_REAL_METHODS)) {
                for (int i = 0; i < 2; i++) {
                    var stack = new ItemStack(Items.WRITTEN_BOOK, 3);
                    stack.getOrCreateTag().putByteArray("content", new byte[350_000]);
                    stack.getOrCreateTag().putInt("variant", i);
                    f.list.add(stack);
                }
                var packets = new ArrayList<RSSidePanelFragmentPacket>();
                var player = f.open();
                var first = f.list.getStacks().iterator().next().getId();
                fragments.when(() -> RSSidePanelFragmentPacket.send(eq(player), any())).thenAnswer(call -> {
                    var part = call.<RSSidePanelFragmentPacket>getArgument(1);
                    if (part.quickFirst) assertFalse(RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), f.network, part.generation, first));
                    var wire = new FriendlyByteBuf(Unpooled.buffer());
                    try { part.encode(wire); packets.add(RSSidePanelFragmentPacket.decode(wire)); }
                    finally { wire.release(); }
                    return null;
                });
                f.drain();
                SyncHandler.openView();
                var prefix = packets.stream().filter(part -> part.quickFirst).toList();
                assertTrue(prefix.size() > 1);
                for (int i = prefix.size()-1; i > 0; i--) {
                    SyncHandler.onFragmentReceived(prefix.get(i));
                    assertEquals(0, SyncHandler.shelfGeneration());
                }
                SyncHandler.onFragmentReceived(prefix.get(0));
                assertEquals(prefix.get(0).generation, SyncHandler.shelfGeneration());
                assertEquals(first, SyncHandler.previewRows().get(0).getId());
                assertEquals(0, SyncHandler.appliedGeneration());
                packets.stream().filter(part -> !part.quickFirst).forEach(SyncHandler::onFragmentReceived);
                assertEquals(prefix.get(0).generation, SyncHandler.appliedGeneration());
                assertEquals(3, RSSidePanelClient.dataModel.getById(first).getCount());
            } finally { RSSidePanelClient.clearOnLogout(); }
        }

        @Test void realForgePressTakesOnlyAnOfferedRowAndInstallsTheServerReceiptBeforeFinalPage() {
            RSSidePanelClient.clearOnLogout();
            boolean visible = SidePanelState.panelVisible, hidden = SidePanelState.panelHidden;
            int grid = SidePanelState.gridSize, rows = SidePanelState.visibleRows;
            String search = SidePanelState.searchText;
            int view = SidePanelState.viewType;
            try (var f = new Fixture(); var minecraft = mockStatic(Minecraft.class); var keys = mockStatic(Screen.class);
                    var transport = mockStatic(PacketRegistrar.class);
                    var endpoints = mockStatic(CraftStorageEndpoints.class);
                    var replies = mockStatic(RSSidePanelOperationResultPacket.class, CALLS_REAL_METHODS)) {
                for (int i = 0; i < 150; i++) {
                    var stock = new ItemStack(Items.IRON_INGOT, 40);
                    stock.getOrCreateTag().putInt("variant", i);
                    f.list.add(stock);
                }
                var player = f.open();
                var game = mock(Minecraft.class);
                var window = mock(Window.class);
                when(game.getWindow()).thenReturn(window);
                when(window.getGuiScaledWidth()).thenReturn(1200);
                when(window.getGuiScaledHeight()).thenReturn(800);
                var host = mock(AbstractContainerScreen.class);
                game.screen = host;
                game.player = mock(LocalPlayer.class);
                game.player.containerMenu = mock(AbstractContainerMenu.class);
                when(game.player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
                minecraft.when(Minecraft::getInstance).thenReturn(game);
                player.connection = mock(ServerGamePacketListenerImpl.class);
                player.containerMenu = mock(AbstractContainerMenu.class);
                var profile = new GameProfile(player.getUUID(), "shelf");
                when(player.getGameProfile()).thenReturn(profile);
                when(player.containerMenu.getCarried()).thenReturn(ItemStack.EMPTY);
                SyncHandler.openView();
                for (int i = 0; i < 20 && f.pages(player).isEmpty(); i++) f.step();
                var first = f.pages(player).get(0);
                assertEquals(RSSidePanelSyncPacket.EARLY_SHELF, first.totalChunks);
                var wire = new FriendlyByteBuf(Unpooled.buffer());
                try { first.encode(wire); SyncHandler.onSyncReceived(RSSidePanelSyncPacket.decode(wire)); }
                finally { wire.release(); }
                assertFalse(RSSidePanelClient.dataModel.networkAvailable());
                assertTrue(SyncHandler.appliedGeneration() == 0 && SyncHandler.shelfGeneration() == first.generation);
                var known = first.ids.get(0);
                var notOffered = f.list.getStacks().stream().map(StackListEntry::getId)
                        .filter(id -> !first.ids.contains(id)).findFirst().orElseThrow();
                assertFalse(RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), f.network, first.generation, notOffered));
                assertFalse(RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), f.network, first.generation+1, known));
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), f.network, first.generation));
                var outbound = new AtomicReference<RSSidePanelClickPacket>();
                transport.when(() -> PacketRegistrar.sendToServer(any())).thenAnswer(call -> {
                    var buf = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        call.<RSSidePanelClickPacket>getArgument(0).encode(buf);
                        outbound.set(RSSidePanelClickPacket.decode(buf));
                    } finally { buf.release(); }
                    return null;
                });
                SidePanelState.panelVisible = true; SidePanelState.panelHidden = false;
                SidePanelState.gridSize = 1; SidePanelState.visibleRows = 2;
                SidePanelState.viewType = 0; SidePanelState.searchText = "";
                var click = new ScreenEvent.MouseButtonPressed.Pre(host, SidePanelState.panelX + SidePanelLayout.GRID_ITEM_X + 3, SidePanelState.panelY + SidePanelLayout.HEADER_H + 3, 0) {
                    @Override public boolean isCancelable() { return true; }
                };
                SidePanelMouseHandler.onScreenMousePressed(click);
                assertTrue(click.isCanceled());
                var request = outbound.get();
                assertNotNull(request); assertEquals(known, request.panelId);
                assertEquals(40, SyncHandler.previewRows().get(0).getCount(), "发出点击后未预测扣数");
                var endpoint = mock(CraftStorageEndpoint.class);
                endpoints.when(() -> CraftStorageEndpoints.fromResolvedNetwork(f.network)).thenReturn(endpoint);
                var listener = f.listener();
                endpoints.when(() -> CraftStorageEndpoints.extractExact(eq(endpoint), eq(player), any(), anyInt(), anyBoolean()))
                        .thenAnswer(call -> {
                            ItemStack result = call.<ItemStack>getArgument(2).copyWithCount(call.getArgument(3));
                            if (!call.<Boolean>getArgument(4)) listener.onChanged(f.list.remove(result));
                            return result;
                        });
                var ctx = mock(NetworkEvent.Context.class);
                when(ctx.getSender()).thenReturn(player);
                when(ctx.enqueueWork(any(Runnable.class))).thenAnswer(call -> {
                    call.<Runnable>getArgument(0).run(); return CompletableFuture.completedFuture(null);
                });
                replies.when(() -> RSSidePanelOperationResultPacket.sendShelf(eq(player), eq(request.operationId),
                        eq(known), anyInt(), any())).thenAnswer(call -> {
                    var packet = new RSSidePanelOperationResultPacket(request.operationId, true, known, call.getArgument(3),
                            RSSidePanelOperationResultPacket.ErrorCode.NONE, call.getArgument(4));
                    var buf = new FriendlyByteBuf(Unpooled.buffer());
                    try { packet.encode(buf); SyncHandler.onOperationResult(RSSidePanelOperationResultPacket.decode(buf)); }
                    finally { buf.release(); }
                    return null;
                });
                RSSidePanelClickPacket.handle(request, () -> ctx);
                assertEquals(39, f.list.get(known).getCount());
                assertEquals(39, SyncHandler.previewRows().get(0).getCount(), "以服务端剩余量刷新快速栏");
                assertFalse(RSSidePanelClient.dataModel.networkAvailable());
                f.drain();
                for (var page : f.pages(player)) if (page.totalChunks >= 0) SyncHandler.onSyncReceived(page);
                for (var delta : f.deltas.get(player.getUUID())) SyncHandler.onWireDeltas(first.generation, List.of(delta));
                assertEquals(first.generation, SyncHandler.appliedGeneration());
                assertEquals(39, RSSidePanelClient.dataModel.getById(known).getCount());
                assertNotNull(RSSidePanelClient.dataModel.getById(notOffered));
                assertTrue(SyncHandler.previewRows().isEmpty());
            } finally {
                RSSidePanelClient.clearOnLogout();
                SidePanelState.panelVisible = visible; SidePanelState.panelHidden = hidden;
                SidePanelState.gridSize = grid; SidePanelState.visibleRows = rows;
                SidePanelState.searchText = search; SidePanelState.viewType = view;
            }
        }

        @Test void entireCatalogSharedWithIndependentReadersAndSilentHeartbeat() {
            try (var f = new Fixture()) {
                var expected = new LinkedHashMap<UUID, Integer>();
                for (int i = 0; i < 3357; i++) {
                    ItemStack stack = new ItemStack(Items.STONE, 129 + i);
                    stack.getOrCreateTag().putInt("kind", i);
                    expected.put(f.list.add(stack).getId(), 129 + i);
                }
                var viewers = List.of(f.open(), f.open(), f.open());
                f.listener();
                f.drain();
                for (var viewer : viewers) {
                    var pages = f.pages(viewer);
                    var received = new LinkedHashMap<UUID, Integer>();
                    long gen = pages.get(0).generation;
                    assertTrue(RSSidePanelNetworkHandler.matchesSubscription(viewer.getUUID(), f.network, gen));
                    var shelf = pages.get(0);
                    assertEquals(RSSidePanelSyncPacket.EARLY_SHELF, shelf.totalChunks);
                    assertTrue(!shelf.ids.isEmpty() && shelf.ids.size() <= RSSidePanelSyncPacket.SHELF_ROWS);
                    var full = pages.subList(1, pages.size());
                    for (int i = 0; i < full.size(); i++) {
                        var page = full.get(i);
                        assertEquals(gen, page.generation);
                        assertEquals(i, page.chunkIndex);
                        assertEquals(i + 1 == full.size() ? full.size() : 0, page.totalChunks);
                        assertEquals(expected.size(), page.totalSlotCount);
                        assertTrue(page.ids.size() <= 36);
                        for (int j = 0; j < page.ids.size(); j++)
                            received.put(page.ids.get(j), page.items.get(j).getCount());
                    }
                    assertEquals(expected, received);
                    pages.clear();
                    assertTrue(RSSidePanelNetworkHandler.startRefresh(viewer, false));
                }
                f.drain();
                assertTrue(f.packets.values().stream().allMatch(List::isEmpty));
                assertTrue(f.deltas.values().stream().allMatch(List::isEmpty));
            }
        }

        @Test void deletionAndReinsertDuringSnapshotReplayForBothReaders() {
            try (var f = new Fixture()) {
                for (int i = 0; i < 90; i++) {
                    var s = new ItemStack(Items.STONE, 3);
                    s.getOrCreateTag().putInt("kind", i);
                    f.list.add(s);
                }
                var first = f.open();
                var second = f.open();
                var listener = f.listener();
                for (int i = 0; i < 500 && (f.pages(first).stream().noneMatch(page -> page.totalChunks >= 0)
                        || f.pages(second).stream().noneMatch(page -> page.totalChunks >= 0)); i++) f.step();
                var p = f.pages(first).stream().filter(page -> page.totalChunks >= 0).findFirst().orElseThrow();
                UUID old = p.ids.get(0);
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(first.getUUID(), f.network, p.generation));
                ItemStack item = f.list.get(old).copy();
                listener.onChanged(f.list.remove(item, 3));
                var added = f.list.add(item.copyWithCount(55));
                listener.onChanged(added);
                f.drain();
                for (var viewer : List.of(first, second)) {
                    var seen = new LinkedHashMap<UUID, Integer>();
                    for (var page : f.pages(viewer)) {
                        if (page.totalChunks == RSSidePanelSyncPacket.EARLY_SHELF) continue;
                        for (int i = 0; i < page.ids.size(); i++) seen.put(page.ids.get(i), page.items.get(i).getCount());
                    }
                    for (var entry : f.deltas.get(viewer.getUUID())) {
                        if (entry.count() <= 0) seen.remove(entry.stackId);
                        else seen.put(entry.stackId, entry.count());
                    }
                    assertEquals(90, seen.size());
                    assertEquals(55, seen.get(added.getId()));
                    if (!old.equals(added.getId())) assertFalse(seen.containsKey(old));
                }
            }
        }

        @Test void revokedContextCannotAuthorizeOldChunksOrClicksAndClosingAlwaysReplies() {
            try (var f = new Fixture()) {
                f.list.add(new ItemStack(Items.DIAMOND, 12));
                var player = f.open();
                f.access.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(null);
                f.drain();
                var pages = f.pages(player);
                assertEquals(1, pages.size());
                assertFalse(pages.get(0).networkAvailable);
                assertEquals(0, pages.get(0).totalSlotCount);
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), f.network, pages.get(0).generation));
                f.flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(false);
                RSSidePanelNetworkHandler.closeSession(player);
                assertEquals(RSSidePanelSyncPacket.CLOSED_SESSION, pages.get(1).totalSlotCount);
                assertTrue(pages.get(1).generation > pages.get(0).generation);
                verify(f.cache).removeListener(any());
            }
        }

        @Test void dimensionChangeWithoutAccessRevokesTheInstalledCatalogImmediately() {
            try (var f = new Fixture()) {
                f.list.add(new ItemStack(Items.APPLE, 7));
                var player = f.open();
                f.drain();
                var before = f.pages(player).get(0);
                assertTrue(before.networkAvailable);
                f.access.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(null);

                RSOptionalBootstrap.onPlayerChangedDimension(player);

                assertFalse(RSSidePanelNetworkHandler.hasListener(player.getUUID()));
                assertEquals(2, f.pages(player).size());
                var offline = f.pages(player).get(1);
                assertFalse(offline.networkAvailable);
                assertTrue(offline.generation > before.generation);
                verify(f.cache).removeListener(any());
            }
        }

        @Test void forcedRecoveryReplacesAnUnfinishedSnapshotBeforeAnotherPageIsSent() {
            try (var f = new Fixture()) {
                for (int i = 0; i < 150; i++) {
                    var item = new ItemStack(Items.STONE, 3);
                    item.getOrCreateTag().putInt("kind", i);
                    f.list.add(item);
                }
                var player = f.open();
                var pages = f.pages(player);
                for (int i = 0; i < 500 && pages.stream().noneMatch(p -> p.totalChunks == 0); i++) f.step();
                var first = pages.stream().filter(p -> p.totalChunks == 0).findFirst().orElseThrow();
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), f.network, first.generation));
                pages.clear();

                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, true));
                f.drain();

                assertFalse(pages.isEmpty());
                assertTrue(pages.stream().allMatch(p -> p.generation > first.generation),
                        "强制恢复后客户端已丢弃旧代，不能继续发送旧页");
                var latest = pages.get(pages.size() - 1);
                assertTrue(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), f.network, latest.generation));
                assertEquals(150, pages.stream().filter(p -> p.totalChunks >= 0).mapToInt(p -> p.ids.size()).sum());
            }
        }

        @Test void changingBindingRevokesTheOldGenerationBeforeFirstNewChunk() {
            try (var f = new Fixture()) {
                f.list.add(new ItemStack(Items.APPLE, 7));
                var player = f.open();
                f.drain();
                var before = f.pages(player).get(0);
                var other = mock(INetwork.class);
                var otherCache = mock(IStorageCache.class);
                var otherList = new ItemStackList();
                otherList.add(new ItemStack(Items.DIAMOND, 33));
                when(other.canRun()).thenReturn(true);
                when(other.getItemStorageCache()).thenReturn(otherCache);
                when(otherCache.getList()).thenReturn(otherList);
                f.access.when(() -> RSIntegrationNetwork.resolveSidePanelAccess(player)).thenReturn(other);
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false));
                assertFalse(f.pages(player).get(1).networkAvailable);
                assertFalse(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), other, before.generation));
                f.drain();
                var after = f.pages(player).get(2);
                assertTrue(after.generation > before.generation);
                assertEquals(33, after.items.get(0).getCount());
                assertTrue(RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), other, after.generation));
            }
        }

        @Test void lateReaderAndReopenReceiveCurrentCountsFromFrozenSmallAndFragmentedRows() {
            try (var f = new Fixture(); var physical = mockStatic(RSSidePanelFragmentPacket.class, CALLS_REAL_METHODS)) {
                var small = new ItemStack(Items.IRON_INGOT, 10);
                var giant = new ItemStack(Items.WRITTEN_BOOK, 10);
                giant.getOrCreateTag().putByteArray("volume", new byte[300_000]);
                UUID idSmall = f.list.add(small).getId(), idBig = f.list.add(giant).getId();
                var raw = new LinkedHashMap<UUID, byte[]>();
                var bigObserved = new LinkedHashMap<UUID, List<Integer>>();
                physical.when(() -> RSSidePanelFragmentPacket.send(any(), any())).thenAnswer(inv -> {
                    ServerPlayer viewer = inv.getArgument(0);
                    RSSidePanelFragmentPacket packet = inv.getArgument(1);
                    assertTrue(packet.snapshot);
                    var body = raw.computeIfAbsent(viewer.getUUID(), ignored -> new byte[packet.size]);
                    packet.copyPart(body);
                    if (packet.offset + packet.length() == packet.size) {
                        var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(body));
                        try {
                            var row = RSSidePanelDeltaPacket.decodeRow(buf);
                            assertEquals(idBig, row.stackId);
                            bigObserved.computeIfAbsent(viewer.getUUID(), ignored -> new ArrayList<>()).add(row.count());
                        } finally { buf.release(); raw.remove(viewer.getUUID()); }
                    }
                    return null;
                });
                var viewer = f.open();
                var listener = f.listener();
                f.drain();
                var frozen = f.pages(viewer).get(0);
                assertEquals(List.of(10), bigObserved.get(viewer.getUUID()));
                listener.onChanged(f.list.remove(small, 3));
                listener.onChanged(f.list.remove(giant, 3));
                f.drain();
                assertTrue(f.deltas.get(viewer.getUUID()).stream().allMatch(x -> x.count() == 7 && x.quantityOnly()));
                assertEquals(2, f.deltas.get(viewer.getUUID()).size());
                // 已完全消费旧日志，后来者没有可用的修正增量可掩盖错误快照。
                f.step();
                var late = f.open();
                f.drain();
                assertTrue(f.deltas.get(late.getUUID()).isEmpty());
                assertEquals(List.of(7), bigObserved.get(late.getUUID()));
                RSSidePanelNetworkHandler.startRefresh(viewer, true);
                f.drain();
                assertEquals(List.of(10, 7), bigObserved.get(viewer.getUUID()));
                for (var check : List.of(frozen, f.pages(late).get(0), f.pages(viewer).get(f.pages(viewer).size()-1))) {
                    var buf = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        check.encode(buf);
                        var wire = RSSidePanelSyncPacket.decode(buf);
                        assertEquals(List.of(idSmall), wire.ids);
                        assertEquals(check == frozen ? 10 : 7, wire.items.get(0).getCount());
                    } finally { buf.release(); }
                }
            }
        }

        @Test void largeIdentityChangesAreSplitAndDecodeOnTheRealTransport() {
            try (var f = new Fixture()) {
                RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(256);
                var viewer = f.open();
                var listener = f.listener();
                f.drain();
                var expected = new LinkedHashMap<UUID, Integer>();
                var received = new LinkedHashMap<UUID, Integer>();
                var sizes = new ArrayList<Integer>();
                f.delta.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any(), anyLong())).thenAnswer(inv -> {
                    List<RSSidePanelDeltaPacket.Entry> batch = inv.getArgument(1);
                    var out = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        new RSSidePanelDeltaPacket(batch).encode(out);
                        new ClientboundCustomPayloadPacket(ResourceLocation.tryParse("rs_integration:test"), out);
                        sizes.add(out.readableBytes());
                        var decoded = RSSidePanelDeltaPacket.decode(out);
                        for (var row : decoded.entries) {
                            assertFalse(row.quantityOnly());
                            assertEquals(11400, row.stack.getTag().getString("content").length());
                            assertEquals(row.count(), row.stack.getTag().getInt("volume"));
                            received.put(row.stackId, row.count());
                        }
                    } finally { out.release(); }
                    return null;
                });
                for (int i = 1; i <= 120; i++) {
                    var s = new ItemStack(Items.WRITTEN_BOOK, i);
                    s.getOrCreateTag().putString("content", "r".repeat(11400));
                    s.getOrCreateTag().putInt("volume", i);
                    var added = f.list.add(s);
                    expected.put(added.getId(), i);
                    listener.onChanged(added);
                }
                f.drain();
                assertEquals(expected, received);
                assertTrue(sizes.size() > 1);
                assertTrue(sizes.stream().allMatch(n -> n <= SidePanelWireLimits.PAGE_BYTES + 2048));
                assertEquals(1, f.pages(viewer).size());
            }
        }

        @Test void unencodableItemDoesNotSuppressOtherRowsOrStartARefreshLoop() {
            try (var f = new Fixture(); var chat = mockStatic(RsiChatNotifier.class)) {
                var giant = new ItemStack(Items.WRITTEN_BOOK, 1);
                giant.getOrCreateTag().putByteArray("giant", new byte[SidePanelWireLimits.MAX_ROW_BYTES + 1]);
                var rejected = f.list.add(giant);
                var visible = f.list.add(new ItemStack(Items.IRON_INGOT, 12));
                var player = f.open();
                var listener = f.listener();
                f.drain();
                var pages = f.pages(player);
                assertEquals(1, pages.size());
                assertEquals(List.of(visible.getId()), pages.get(0).ids);
                assertEquals(1, pages.get(0).totalSlotCount);
                assertFalse(pages.get(0).ids.contains(rejected.getId()));
                assertTrue(RSSidePanelNetworkHandler.startRefresh(player, false));
                f.drain();
                assertEquals(1, pages.size());
                chat.verify(() -> RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE,
                        "rsi.sidepanel.oversized_rows", 1), times(1));
                listener.onChanged(f.list.remove(giant, 1));
                var shortBook = new ItemStack(Items.WRITTEN_BOOK, 3);
                shortBook.getOrCreateTag().putString("title", "short");
                var fixed = f.list.add(shortBook);
                listener.onChanged(fixed);
                f.drain();
                var rows = f.deltas.get(player.getUUID());
                assertEquals(1, rows.size());
                assertEquals(fixed.getId(), rows.get(0).stackId);
                assertEquals(3, rows.get(0).count());
            }
        }

        @Test void patternReattachmentUpdatesOnlyTheMatchingNbtVariant() {
            try (var f = new Fixture()) {
                var manager = mock(ICraftingManager.class);
                when(f.network.getCraftingManager()).thenReturn(manager);
                var red = new ItemStack(Items.POTION, 4);
                var blue = new ItemStack(Items.POTION, 4);
                red.getOrCreateTag().putString("Potion", "minecraft:healing");
                blue.getOrCreateTag().putString("Potion", "minecraft:water");
                var redRow = f.list.add(red);
                var blueRow = f.list.add(blue);
                var viewer = f.open();
                var listener = f.listener();
                f.drain();
                assertTrue(f.pages(viewer).get(0).craftableFlags.stream().noneMatch(Boolean::booleanValue));
                var pattern = mock(ICraftingPattern.class);
                when(manager.getPattern(any(ItemStack.class))).thenAnswer(inv -> {
                    ItemStack actual = inv.getArgument(0);
                    return ItemStack.isSameItemSameTags(actual, red) ? pattern : null;
                });
                listener.onAttached();
                f.drain();
                var deltas = f.deltas.get(viewer.getUUID());
                assertEquals(1, deltas.size());
                assertEquals(redRow.getId(), deltas.get(0).stackId);
                assertNotEquals(blueRow.getId(), deltas.get(0).stackId);
                assertEquals(4, deltas.get(0).count());
                assertTrue(deltas.get(0).quantityOnly());
                assertTrue(deltas.get(0).craftable);
            }
        }
    }
}
