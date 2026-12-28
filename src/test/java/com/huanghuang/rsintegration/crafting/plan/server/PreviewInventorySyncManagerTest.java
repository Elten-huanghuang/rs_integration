package com.huanghuang.rsintegration.crafting.plan.server;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryWatchPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PreviewInventoryModel;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.REFERENCE;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.initial;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.plan;
import static com.huanghuang.rsintegration.crafting.plan.PreviewInventoryTestFixtures.questWithEnoughVariants;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreviewInventorySyncManagerTest extends BootstrapTest {
    private static PreviewInventorySyncManager.Session offer(UUID player, PlanResponse plan, long requestId, int tick) {
        return PreviewInventorySyncManager.offer(player, new PlanCache.PublishedPlan(plan, 77L,
                MaterialSourceSelection.ALL), requestId, tick);
    }

    @Test
    void questWithVariantAllocationsDoesNotOpenAnInventoryWatch() {
        var preview = questWithEnoughVariants();

        // 实际分配了两种木板，但 FTB 材料表只按任务需求显示一行。
        assertThrows(IllegalArgumentException.class, () -> new PreviewInventoryModel(preview));
        assertFalse(preview.supportsLiveInventory());
        assertNull(offer(UUID.randomUUID(), preview, 0, 0));
    }

    @Test
    void idleSubscriptionRestoresFromRetainedPlanWithoutConsumingOrReplanning() {
        UUID playerId = UUID.randomUUID();
        List<PlanInventoryUpdatePacket> sent = new ArrayList<>();
        var plan = plan(List.of(initial(new ItemStack(Items.IRON_INGOT), 100)), List.of(), Map.of());
        assertTrue(plan.supportsLiveInventory());
        var key = new PlanCache.Key(playerId, new ResourceLocation(plan.recipeId()), Map.of(), 1, "");
        var snapshot = new PlanningSnapshot(playerId, 1, key.recipeRevision(), key.recipeId(),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "", "", false);
        PlanCache cache = new PlanCache(10);
        cache.put(key, plan, snapshot, 0);
        cache.retainForRequest(playerId, 10, snapshot, 77L);
        var entry = cache.peekForRequest(key, 10);
        try {
            var expired = offer(playerId, plan, 10, 0);
            PreviewInventorySyncManager.prune(1200, 1200, 64, 131072);
            assertNull(cache.get(key, 20), "去重缓存到期不能使确认计划失效");
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(10, 11, true),
                    1201, sent::add, () -> cache.publishedPlan(playerId, 10));
            var restored = offer(playerId, plan, 10, 1201);
            assertNotSame(expired, restored);
            assertEquals(77L, restored.previewGeneration);
            assertEquals(11, restored.watchId);
            assertTrue(restored.full);
            assertTrue(restored.invalidated, "恢复后必须重新读取现货，不能把旧库存当作当前库存");
            assertSame(entry, cache.peekForRequest(key, 10));
            assertTrue(sent.isEmpty(), "订阅清理不能被提示为需要重新规划");
            assertNull(cache.publishedPlan(UUID.randomUUID(), 10));
            CraftPlanningRevision.bump();
            assertNull(cache.publishedPlan(playerId, 10), "配方重载后不能恢复旧计划");
        } finally { PreviewInventorySyncManager.removePlayer(playerId); }
    }

    @Test
    void olderBackgroundResultCanBeOpenedAfterNewerResultWithoutLosingEitherPlan() {
        UUID playerId = UUID.randomUUID();
        List<PlanInventoryUpdatePacket> sent = new ArrayList<>();
        var plan = plan(List.of(initial(new ItemStack(Items.IRON_INGOT), 100)), List.of(), Map.of());
        try {
            var newer = offer(playerId, plan, 20, 0);
            var older = offer(playerId, plan, 10, 1);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(20, 21, true), 2, sent::add);
            StorageItemSubscription subscription = mock(StorageItemSubscription.class);
            newer.subscription = subscription;
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(10, 22, true), 3, sent::add);
            assertTrue(sent.isEmpty(), "独立任务乱序完成也不应被判过期");
            assertEquals(22, older.watchId);
            assertEquals(0, newer.watchId);
            verify(subscription).close();
            // 旧窗口迟到的关闭/打开不能停止或抢回新窗口。
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(20, 21, false), 4, sent::add);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(20, 21, true), 4, sent::add);
            assertEquals(22, older.watchId);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(20, 23, true), 5, sent::add);
            assertEquals(23, newer.watchId);
            assertEquals(0, older.watchId);
            assertTrue(sent.isEmpty());
        } finally { PreviewInventorySyncManager.removePlayer(playerId); }
    }

    @Test
    void pendingExpiryAndCapacityKeepTheVisiblePlanAndReportRealExpiry() {
        UUID playerId = UUID.randomUUID();
        List<PlanInventoryUpdatePacket> sent = new ArrayList<>();
        var plan = plan(List.of(initial(new ItemStack(Items.IRON_INGOT), 100)), List.of(), Map.of());
        try {
            var visible = offer(playerId, plan, 10, 0);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(10, 11, true), 0, sent::add);
            offer(playerId, plan, 20, 1);
            var recent = offer(playerId, plan, 30, 2);
            PreviewInventorySyncManager.prune(3, 100, 2, 100);
            assertEquals(11, visible.watchId);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(20, 31, true), 4, sent::add);
            assertEquals(PreviewInventoryModel.Status.EXPIRED, sent.get(0).status());
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(30, 32, true), 5, sent::add);
            assertEquals(32, recent.watchId);
            PreviewInventorySyncManager.prune(200, 100, 2, 100);
            assertEquals(32, recent.watchId);
            PreviewInventorySyncManager.watch(playerId, new PlanInventoryWatchPacket(10, 33, true), 201, sent::add);
            assertEquals(PreviewInventoryModel.Status.EXPIRED, sent.get(1).status());
        } finally { PreviewInventorySyncManager.removePlayer(playerId); }
    }

    @Test
    void requestIdsAreIsolatedByPlayerAndGraphBudgetEvictsOnlyInactivePlans() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<PlanInventoryUpdatePacket> sent = new ArrayList<>();
        var plan = plan(List.of(initial(new ItemStack(Items.IRON_INGOT), 100)), List.of(), Map.of());
        try {
            var visible = offer(first, plan, 10, 0);
            PreviewInventorySyncManager.watch(first, new PlanInventoryWatchPacket(10, 11, true), 0, sent::add);
            offer(second, plan, 10, 1);
            PreviewInventorySyncManager.prune(2, 100, 10, 1);
            assertEquals(11, visible.watchId);
            PreviewInventorySyncManager.watch(second, new PlanInventoryWatchPacket(10, 12, true), 2, sent::add);
            assertEquals(PreviewInventoryModel.Status.EXPIRED, sent.get(0).status());
            assertEquals(11, visible.watchId);
        } finally {
            PreviewInventorySyncManager.removePlayer(first);
            PreviewInventorySyncManager.removePlayer(second);
        }
    }

    @Test
    void fluidPipesUpdateTheTrackedFluidWithoutInvalidatingItemSnapshots() {
        ItemStack token = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1));
        var fixture = new Fixture(true, token, 1000, 1200);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(token.getItem()))).thenReturn(Map.of());
            fixture.start();
            fixture.sent.clear();
            fixture.listener().onFluidChanged(new FluidStack(Fluids.WATER, 1), 900);
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertEquals(100, fixture.sent.get(0).entries().get(0).missing());
            fixture.sent.clear();
            fixture.listener().onFluidChanged(new FluidStack(Fluids.WATER, 1), 50_000_000_000L);
            fixture.state.tick(fixture.player, 3, 20, fixture.sent::add);
            assertEquals(50_000_000_000L, fixture.sent.get(0).entries().get(0).available());
            verify(fixture.endpoint, times(1)).snapshot(any(), any());
            verify(fixture.subscription, never()).close();
        }
    }

    @Test
    void derivedContainersDoNotCertifySharedBucketAndFluidSupplies() {
        var fixture = new Fixture(true, new ItemStack(Items.WATER_BUCKET), 2, 1);
        when(fixture.storage.countDerivedContainer(eq(fixture.player), any())).thenReturn(1L);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.WATER_BUCKET))).thenReturn(Map.of());
            fixture.start();
            assertEquals(0, fixture.sent.get(0).entries().get(0).missing());
            assertEquals(PreviewInventoryModel.Status.REPLAN, fixture.sent.get(0).status());
        }
    }

    @Test
    void sameAvailableTotalInvalidatesTheQuoteAndPollsWithThePublishedGeneration() {
        var iron = new ItemStack(Items.IRON_INGOT);
        var source = ResourceLocation.parse("test:emc");
        var exact = StackKey.of(iron, true);
        var fixture = new Fixture(true, iron, 8, 0);
        var plan = plan(List.of(new PlanGraphView.EdgeView(0, 0,
                new PlanGraphView.SourceView(true, -1, -1, source), iron, 8)), List.of(), Map.of());
        var state = new PreviewInventorySyncManager.Session(plan, 10, 0, 77, MaterialSourceSelection.ALL);
        var quoted = new RegisteredMaterialSources.Share(source, exact, 8);
        var offers = mock(RegisteredMaterialSources.StockSnapshot.class);
        when(offers.matchesAllocation(Map.of(exact, 8L), Map.of(exact, 0L), List.of(quoted))).thenReturn(true);
        var budget = mock(RegisteredMaterialSources.Budget.class);
        when(offers.budget()).thenReturn(budget);
        when(budget.take(exact, 5L)).thenReturn(List.of(new RegisteredMaterialSources.Share(source, exact, 5)));
        try (var local = mockStatic(MaterialSources.class); var sources = mockStatic(RegisteredMaterialSources.class)) {
            sources.when(() -> RegisteredMaterialSources.capture(eq(fixture.player), eq(fixture.endpoint),
                    eq(MaterialSourceSelection.ALL), anySet(), eq(RSICraftingMaterialSources.Phase.PLAN),
                    eq(new RSICraftingMaterialSources.Plan(ResourceLocation.parse(plan.recipeId()), 77)), isNull()))
                    .thenReturn(offers);
            state.watchId = 11;
            state.bind(fixture.player, fixture.endpoint);
            state.tick(fixture.player, 1, 20, fixture.sent::add);
            assertEquals(8L, fixture.sent.get(0).entries().get(0).available());
            assertEquals(PreviewInventoryModel.Status.READY, fixture.sent.get(0).status());
            fixture.listener().onChanged(iron, 3);
            state.tick(fixture.player, 2, 20, fixture.sent::add);
            var update = fixture.sent.get(1);
            assertTrue(update.entries().isEmpty());
            assertEquals(PreviewInventoryModel.Status.QUOTE_CHANGED, update.status());
            assertEquals(5L, state.external.get(IngredientKey.of(iron)));
        }
    }

    @Test
    void nativePreviewStartsQuotingOnlyWhenAnInventoryEventShowsAShortage() {
        var iron = new ItemStack(Items.IRON_INGOT);
        var exact = StackKey.of(iron, true);
        var fixture = new Fixture(true, iron, 8, 8);
        var recipe = new RSICraftingMaterialSources.Plan(ResourceLocation.parse(fixture.state.plan.recipeId()), 0);
        var offer = new RegisteredMaterialSources.Share(ResourceLocation.parse("test:emc"), exact, 3);
        var stock = mock(RegisteredMaterialSources.StockSnapshot.class);
        var budget = mock(RegisteredMaterialSources.Budget.class);
        when(stock.budget()).thenReturn(budget);
        when(budget.take(exact, 3)).thenReturn(List.of(offer));
        try (var local = mockStatic(MaterialSources.class);
             var sources = mockStatic(RegisteredMaterialSources.class);
             var endpoints = mockStatic(CraftStorageEndpoints.class)) {
            endpoints.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player))
                    .thenReturn(Optional.of(fixture.endpoint));
            sources.when(() -> RegisteredMaterialSources.capture(fixture.player, fixture.endpoint,
                    MaterialSourceSelection.ALL, Set.of(Items.IRON_INGOT), RSICraftingMaterialSources.Phase.PLAN,
                    recipe, null)).thenReturn(stock);
            fixture.start();
            fixture.state.tick(fixture.player, 20, 20, fixture.sent::add);
            sources.verifyNoInteractions();
            assertEquals(PreviewInventoryModel.Status.READY, fixture.state.lastStatus);

            var listener = fixture.listener();
            listener.onChanged(iron, 5);
            fixture.state.tick(fixture.player, 21, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.QUOTE_CHANGED, fixture.state.lastStatus);
            assertEquals(3L, fixture.state.external.get(IngredientKey.of(iron)));

            listener.onChanged(iron, 8);
            fixture.state.tick(fixture.player, 22, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.READY, fixture.state.lastStatus);
            assertTrue(fixture.state.external.isEmpty());
            sources.verify(() -> RegisteredMaterialSources.capture(fixture.player, fixture.endpoint,
                    MaterialSourceSelection.ALL, Set.of(Items.IRON_INGOT), RSICraftingMaterialSources.Phase.PLAN,
                    recipe, null));
        }
    }

    @Test
    void nativeChurnCoalescesAndDoesNotScanNetworkAgain() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            assertEquals(PreviewInventoryModel.Status.READY, fixture.sent.get(0).status());
            fixture.sent.clear();
            for (int i = 0; i < 1_000; i++) fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), i);
            fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), 90);
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertEquals(1, fixture.sent.size());
            assertEquals(10, fixture.sent.get(0).entries().get(0).missing());
            fixture.sent.clear();
            fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), 130);
            fixture.state.tick(fixture.player, 3, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.READY, fixture.sent.get(0).status());
            verify(fixture.endpoint, times(1)).snapshot(fixture.player, Set.of(Items.IRON_INGOT));
            verify(fixture.storage, never()).extractExact(any(), any(), anyLong(), anyBoolean());
        }
    }

    @Test
    void unrelatedItemAndFluidEventsSendNothingAndDoNotReadLocalInventory() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            fixture.sent.clear();
            fixture.listener().onChanged(new ItemStack(Items.DIAMOND), 30);
            fixture.listener().onFluidChanged(new FluidStack(Fluids.WATER, 1), 1000);
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertTrue(fixture.sent.isEmpty());
            local.verify(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT)), times(1));
            verify(fixture.endpoint, times(1)).snapshot(any(), any());
        }
    }

    @Test
    void movingStockFromNetworkToInventoryDoesNotLoseOrDuplicateIt() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            fixture.sent.clear();
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of(new StackKey(Items.IRON_INGOT, null), 30L));
            fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), 90);
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertTrue(fixture.sent.isEmpty(), "合并后的数量仍为 120，不应该发送假缺料");
        }
    }

    @Test
    void cacheInvalidationDefersDetachUntilTickAndIgnoresOldCallbacks() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class); var resolver = mockStatic(CraftStorageEndpoints.class)) {
            resolver.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player)).thenReturn(Optional.of(fixture.endpoint));
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            StorageItemChangeListener old = fixture.listener();
            old.onInvalidated();
            verify(fixture.subscription, never()).close();
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            verify(fixture.subscription).close();
            old.onChanged(new ItemStack(Items.IRON_INGOT), 0);
            assertTrue(fixture.state.pending.isEmpty());
            assertEquals(PreviewInventoryModel.Status.READY, fixture.state.model.status());
        }
    }

    @Test
    void fallbackPollsOnlyAtConfiguredIntervalAndFailedSnapshotIsUnknownNotEmpty() {
        var fixture = new Fixture(false);
        try (var local = mockStatic(MaterialSources.class); var resolver = mockStatic(CraftStorageEndpoints.class)) {
            resolver.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player)).thenReturn(Optional.of(fixture.endpoint));
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            for (int tick = 2; tick < 20; tick++) fixture.state.tick(fixture.player, tick, 20, fixture.sent::add);
            verify(fixture.endpoint, times(1)).snapshot(any(), any());
            when(fixture.endpoint.snapshot(any(), any())).thenReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE));
            fixture.state.tick(fixture.player, 20, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.UNAVAILABLE, fixture.sent.get(fixture.sent.size() - 1).status());
            assertTrue(fixture.sent.get(fixture.sent.size() - 1).entries().isEmpty());
        }
    }

    @Test
    void revokedPermissionStopsUpdatesAndRecoverySendsNewBaseline() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class); var resolver = mockStatic(CraftStorageEndpoints.class)) {
            resolver.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player)).thenReturn(Optional.of(fixture.endpoint));
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            when(fixture.storage.hasPermission(fixture.player, StoragePermission.VIEW)).thenReturn(false);
            fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), 500);
            fixture.state.tick(fixture.player, 20, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.UNAVAILABLE, fixture.sent.get(fixture.sent.size() - 1).status());
            assertTrue(fixture.state.pending.isEmpty());
            when(fixture.storage.hasPermission(fixture.player, StoragePermission.VIEW)).thenReturn(true);
            fixture.state.tick(fixture.player, 40, 20, fixture.sent::add);
            assertTrue(fixture.sent.get(fixture.sent.size() - 1).full());
            assertEquals(120, fixture.sent.get(fixture.sent.size() - 1).entries().get(0).available());
        }
    }

    @Test
    void recipeReloadInvalidatesTheRouteWithoutStartingAnotherSearch() {
        var fixture = new Fixture(true);
        try (var local = mockStatic(MaterialSources.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            fixture.start();
            CraftPlanningRevision.bump();
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertEquals(PreviewInventoryModel.Status.EXPIRED, fixture.sent.get(fixture.sent.size() - 1).status());
            verify(fixture.subscription).close();
        }
    }

    @Test
    void lateCloseCannotStopANewerWindowAndCloseIsIdempotent() {
        var fixture = new Fixture(true);
        fixture.state.watch(new PlanInventoryWatchPacket(10, 11, true), 0);
        fixture.state.watch(new PlanInventoryWatchPacket(10, 12, true), 0);
        fixture.state.watch(new PlanInventoryWatchPacket(10, 11, false), 0);
        assertEquals(12, fixture.state.watchId);
        try (var local = mockStatic(MaterialSources.class); var resolver = mockStatic(CraftStorageEndpoints.class)) {
            local.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT))).thenReturn(Map.of());
            resolver.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player)).thenReturn(Optional.of(fixture.endpoint));
            fixture.start();
            var old = fixture.listener();
            fixture.state.watch(new PlanInventoryWatchPacket(10, 11, true), 2);
            fixture.state.watch(new PlanInventoryWatchPacket(9, 20, false), 2);
            assertEquals(12, fixture.state.watchId);
            verify(fixture.subscription, never()).close();
            fixture.state.close();
            fixture.state.close();
            old.onChanged(new ItemStack(Items.IRON_INGOT), 0);
            assertTrue(fixture.state.pending.isEmpty());
            verify(fixture.subscription).close();
        }
    }

    @Test
    void guardedWindowRejectsPendingChangesAfterViewIsRevokedBetweenPolls() {
        var fixture = new Fixture(true);
        var guarded = mock(StorageItemSubscription.GuardedView.class);
        when(guarded.isValid()).thenReturn(true);
        when(fixture.storage.subscribeItemChanges(any())).thenReturn(Optional.of(guarded));
        try (var sources = mockStatic(MaterialSources.class); var access = mockStatic(CraftStorageEndpoints.class)) {
            sources.when(() -> MaterialSources.countInventoryForTypes(fixture.player, Set.of(Items.IRON_INGOT)))
                    .thenReturn(Map.of());
            access.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player))
                    .thenReturn(Optional.of(fixture.endpoint));
            fixture.start();
            assertInstanceOf(StorageItemChangeListener.ReadOnlyView.class, fixture.listener());
            fixture.sent.clear();
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            access.verifyNoInteractions();
            fixture.listener().onChanged(new ItemStack(Items.IRON_INGOT), 7);
            when(fixture.storage.hasPermission(fixture.player, StoragePermission.VIEW)).thenReturn(false);
            fixture.state.tick(fixture.player, 3, 20, fixture.sent::add);
            assertEquals(1, fixture.sent.size());
            assertEquals(PreviewInventoryModel.Status.UNAVAILABLE, fixture.sent.get(0).status());
            assertTrue(fixture.sent.get(0).entries().isEmpty());
            verify(guarded).close();
        }
    }

    @Test
    void reentrantInvalidationDuringBindingDoesNotPublishAnIntermediateSnapshot() {
        var fixture = new Fixture(true);
        var guarded = mock(StorageItemSubscription.GuardedView.class);
        when(guarded.isValid()).thenReturn(true);
        when(fixture.storage.subscribeItemChanges(any())).thenReturn(Optional.of(guarded));
        var materials = Set.of(Items.IRON_INGOT);
        var stable = fixture.endpoint.snapshot(fixture.player, materials);
        when(fixture.endpoint.snapshot(fixture.player, materials)).thenAnswer(call -> {
            fixture.listener().onInvalidated();
            return StorageSnapshotResult.success(new StorageSnapshot(REFERENCE.backendId(), List.of()));
        }).thenReturn(stable);
        try (var sources = mockStatic(MaterialSources.class); var access = mockStatic(CraftStorageEndpoints.class)) {
            sources.when(() -> MaterialSources.countInventoryForTypes(fixture.player, materials)).thenReturn(Map.of());
            access.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player))
                    .thenReturn(Optional.of(fixture.endpoint));
            fixture.state.invalidated = true;
            fixture.state.tick(fixture.player, 1, 20, fixture.sent::add);
            assertTrue(fixture.sent.isEmpty());
            assertTrue(fixture.state.invalidated);
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertEquals(1, fixture.sent.size());
            assertEquals(120, fixture.sent.get(0).entries().get(0).available());
        }
    }

    @Test
    void guardedViewChecksAccessWhenOnlyPlayerInventoryChanges() {
        var fixture = new Fixture(true);
        var guarded = mock(StorageItemSubscription.GuardedView.class);
        when(guarded.isValid()).thenReturn(true);
        when(fixture.storage.subscribeItemChanges(any())).thenReturn(Optional.of(guarded));
        var inventory = mock(Inventory.class);
        when(fixture.player.getInventory()).thenReturn(inventory);
        when(inventory.getTimesChanged()).thenReturn(1);
        var materials = Set.of(Items.IRON_INGOT);
        try (var sources = mockStatic(MaterialSources.class); var access = mockStatic(CraftStorageEndpoints.class)) {
            sources.when(() -> MaterialSources.countInventoryForTypes(fixture.player, materials)).thenReturn(Map.of());
            access.when(() -> CraftStorageEndpoints.resolve(REFERENCE, fixture.player)).thenReturn(Optional.of(fixture.endpoint));
            fixture.start();
            assertEquals(120, fixture.sent.get(0).entries().get(0).available());
            fixture.sent.clear();
            // 移除绑定终端后只有背包发生变化，网络没有库存通知。
            when(inventory.getTimesChanged()).thenReturn(2);
            when(fixture.storage.hasPermission(fixture.player, StoragePermission.VIEW)).thenReturn(false);
            sources.when(() -> MaterialSources.countInventoryForTypes(fixture.player, materials))
                    .thenReturn(Map.of(new StackKey(Items.IRON_INGOT, null), 30L));
            fixture.state.tick(fixture.player, 2, 20, fixture.sent::add);
            assertEquals(1, fixture.sent.size());
            assertEquals(PreviewInventoryModel.Status.UNAVAILABLE, fixture.sent.get(0).status(),
                    () -> "实际发出的可用量为 " + fixture.sent.get(0).entries().stream().map(e -> e.available()).toList());
            assertTrue(fixture.sent.get(0).entries().isEmpty());
            verify(guarded).close();
        }
    }

    private static final class Fixture {
        final ServerPlayer player = mock(ServerPlayer.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final StorageSession storage = mock(StorageSession.class);
        final StorageItemSubscription subscription = mock(StorageItemSubscription.class);
        final PreviewInventorySyncManager.Session state;
        final List<PlanInventoryUpdatePacket> sent = new ArrayList<>();

        Fixture(boolean subscribed) {
            this(subscribed, new ItemStack(Items.IRON_INGOT), 100, 120);
        }

        Fixture(boolean subscribed, ItemStack input, long required, long available) {
            when(endpoint.session()).thenReturn(storage);
            when(endpoint.isAvailable()).thenReturn(true);
            when(storage.reference()).thenReturn(REFERENCE);
            when(storage.hasPermission(player, StoragePermission.VIEW)).thenReturn(true);
            when(subscription.isValid()).thenReturn(true);
            when(storage.subscribeItemChanges(any())).thenReturn(subscribed ? Optional.of(subscription) : Optional.empty());
            List<StoredItem> items = available == 0 ? List.of() : List.of(
                    new StoredItem(StorageItemKey.fromItemStack(REFERENCE.backendId(), input), available));
            when(endpoint.snapshot(player, Set.of(input.getItem()))).thenReturn(
                    StorageSnapshotResult.success(new StorageSnapshot(REFERENCE.backendId(), items)));
            state = new PreviewInventorySyncManager.Session(plan(List.of(initial(input, required)), List.of(), Map.of()), 10, 0);
            state.watchId = 11;
        }

        void start() {
            state.bind(player, endpoint);
            state.tick(player, 1, 20, sent::add);
        }

        StorageItemChangeListener listener() {
            var capture = ArgumentCaptor.forClass(StorageItemChangeListener.class);
            verify(storage, atLeastOnce()).subscribeItemChanges(capture.capture());
            return capture.getValue();
        }
    }
}
