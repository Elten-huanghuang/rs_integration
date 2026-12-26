package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Allocation;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Context;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Extraction;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Phase;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Plan;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Reservation;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.InitialMaterialPlan;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.recovery.delivery.FluidRecoveryDelivery;
import com.huanghuang.rsintegration.crafting.runtime.GlobalMaterialCoordinator;
import com.huanghuang.rsintegration.crafting.runtime.RuntimeMaterialAccount;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RuntimeMaterialAccountTest extends BootstrapTest {
    private static final StorageBackendId BACKEND = new StorageBackendId("test");
    private static final MaterialKey IRON = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
    private static final MaterialKey GOLD = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
    private final Map<MaterialKey, Long> stock = new LinkedHashMap<>();
    private final AtomicInteger extractions = new AtomicInteger();
    private MinecraftServer server;
    private ServerPlayer player;
    private StorageSession session;
    private CraftStorageEndpoint endpoint;
    private MockedStatic<ModList> mods;

    @BeforeAll
    static void configure() {
        RsiTestKit.initModConfigs();
    }

    @AfterEach
    void cleanup() {
        mods.close();
    }

    @BeforeEach
    void prepare() {
        mods = mockStatic(ModList.class);
        mods.when(ModList::get).thenReturn(mock(ModList.class));
        var env = RsiTestKit.mockEnv().withOverworld();
        server = env.server();
        player = env.player();
        var players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(player.getUUID())).thenReturn(player);

        session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(BACKEND, "shared-network"));
        when(session.snapshotItems(any())).thenAnswer(c -> StorageSnapshotResult.success(new StorageSnapshot(BACKEND,
                stock.entrySet().stream().filter(e -> e.getValue() > 0)
                        .map(e -> new StoredItem(itemKey(e.getKey()), e.getValue())).toList())));
        when(session.extractExact(any(), any(), anyLong(), eq(false))).thenAnswer(c -> {
            extractions.incrementAndGet();
            StorageItemKey key = c.getArgument(1);
            long requested = c.getArgument(2);
            MaterialKey mat = stock.keySet().stream().filter(k -> itemKey(k).equals(key)).findFirst().orElseThrow();
            int taken = (int) Math.min(requested, stock.get(mat));
            stock.put(mat, stock.get(mat) - taken);
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, requested,
                    taken == 0 ? List.of() : List.of(mat.toStack(taken)));
        });
        when(session.insert(any(), any(), eq(false))).thenAnswer(c -> {
            ItemStack stack = c.getArgument(1);
            stock.merge(MaterialKey.of(stack), (long) stack.getCount(), Long::sum);
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        });
        endpoint = () -> session;
    }

    @Test
    void frozenAccountStillRecordsIndependentTransfersAndDeduplicatesStableIds() {
        var account = account();
        UUID transferId = UUID.randomUUID(), batchId = UUID.randomUUID();
        var ledger = withAudit(() -> {
            account.markTransferUncertain(new FluidStack(Fluids.WATER, 1), 1000L, "第一次转移");
            account.markTransferUncertain(new FluidStack(Fluids.LAVA, 1), 500L, "另一笔转移");
            account.markTransferUncertain(transferId, new FluidStack(Fluids.WATER, 1), 1000L, "独立同量转移");
            account.markTransferUncertain(transferId, new FluidStack(Fluids.WATER, 1), 1000L, "重复通知");
            var batch = List.of(new FluidStack(Fluids.WATER, 300), new FluidStack(Fluids.LAVA, 200));
            account.markTransfersUncertain(batchId, batch, "一批未知转移");
            account.markTransfersUncertain(batchId, batch, "再次通知这一批");
        });
        assertTrue(account.uncertain());
        assertFalse(account.usable());
        assertEquals(5, ledger.pendingAttempts().size());
        assertEquals(List.of(1000L, 500L, 1000L, 300L, 200L),
                ledger.pendingAttempts().stream().map(MaterialTransferAuditLedger.Pending::amount).toList());
    }

    @Test
    void nestedFailureRefundsOnlyItsOwnAccountAndEndpointStaysExternal() {
        stock.put(IRON, 8L);
        var outer = account();
        var inner = account();
        assertTrue(acquire(outer, IRON, 3));
        assertTrue(acquire(inner, IRON, 2));
        try (var outerNode = outer.access.newLedger()) {
            assertEquals(2, outerNode.reserveFromEndpoint(Ingredient.of(Items.IRON_INGOT), 2, endpoint, player).getCount());
            assertThrows(IllegalStateException.class, () -> {
                try (var innerNode = inner.access.newLedger()) {
                    assertEquals(1, innerNode.reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 1, player).getCount());
                    assertEquals(3L, endpoint.snapshot(player).snapshot().orElseThrow().countExact(session.itemKey(IRON.toStack(1))));
                    assertEquals(1L, endpoint.extractExact(player, IRON.toStack(1), 1, false).transferredAmount().orElseThrow());
                    throw new IllegalStateException("模拟节点准备失败");
                }
            });
            assertEquals(2L, inner.count(IRON));
            assertEquals(1L, outer.count(IRON));
        }
        assertEquals(3L, outer.count(IRON));
        assertEquals(2L, stock.get(IRON));
    }

    @Test
    void nativeAdmissionAboveStackLimitConservesStockAndRefundsOnlyOnce() {
        long required = (long) Integer.MAX_VALUE + 17L;
        stock.put(IRON, required + 2L);
        stock.put(GOLD, 3L);
        var account = account();

        assertTrue(acquire(account, IRON, required));
        assertEquals(required, account.count(IRON));
        assertEquals(2L, stock.get(IRON));
        assertEquals(3L, stock.get(GOLD));
        var key = itemKey(IRON);
        var order = inOrder(session);
        order.verify(session).extractExact(player, key, Integer.MAX_VALUE, false);
        order.verify(session).extractExact(player, key, 17L, false);

        account.close();
        account.close();
        assertEquals(required + 2L, stock.get(IRON));
        assertEquals(3L, stock.get(GOLD));
        assertEquals(0L, account.count(IRON));
    }

    @Test
    void partialLastChunkRestoresAllConfirmedStock() {
        long required = (long) Integer.MAX_VALUE + 17L;
        stock.put(IRON, required + 2L);
        stock.put(GOLD, 3L);
        doAnswer(c -> {
            stock.compute(IRON, (k, v) -> v - 5L);
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 17L, List.of(IRON.toStack(5)));
        }).when(session).extractExact(eq(player), eq(itemKey(IRON)), eq(17L), eq(false));
        var account = account();

        assertFalse(acquire(account, IRON, required));
        assertFalse(account.uncertain());
        assertEquals(0L, account.count(IRON));
        account.close();
        account.close();
        assertEquals(required + 2L, stock.get(IRON));
        assertEquals(3L, stock.get(GOLD));
    }

    @Test
    void changedSnapshotMustCoverTheSumOfPlannedNetworkChunksBeforeExtraction() {
        long required = (long) Integer.MAX_VALUE + 17L;
        stock.put(IRON, required);
        stock.put(GOLD, 100L);
        try (var ledger = ExtractionLedger.forAcquisition(Set.of(Items.IRON_INGOT))) {
            ledger.setStorageEndpoint(endpoint);
            assertTrue(ledger.reservePlannedMaterial(IRON.toStack(1), required, Map.of(), null, player));
            stock.put(IRON, (long) Integer.MAX_VALUE);
            assertFalse(ledger.commitToEndpoint(endpoint, player));
            assertEquals(0, extractions.get());
            assertEquals((long) Integer.MAX_VALUE, stock.get(IRON));
            assertEquals(100L, stock.get(GOLD));
        }
    }

    @Test
    void nativeInventoryFulfillsPlanWhenSelectedNetworkIsUnavailable() {
        player.getInventory().items.set(0, IRON.toStack(3));
        when(session.snapshotItems(player, Set.of(Items.IRON_INGOT)))
                .thenReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE));
        var account = account();
        try (var ignored = mockStatic(PlayerUtils.class)) {
            assertTrue(acquire(account, IRON, 3));
            assertEquals(3L, account.count(IRON));
            assertTrue(player.getInventory().items.get(0).isEmpty());
            assertNull(account.admissionFailure());
        }
        verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void unreadableNetworkIsNotTreatedAsShortageForUnquotedMaterial() {
        player.getInventory().items.set(0, IRON.toStack(2));
        when(session.snapshotItems(player, Set.of(Items.IRON_INGOT)))
                .thenReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE));
        var account = account();
        var ctx = mock(Context.class);
        try (var sources = mockSources(ctx, null, null)) {
            assertFalse(acquire(account, IRON, 3));
            assertEquals("UNAVAILABLE/NONE", failure(account).getArgs()[0]);
            assertEquals(2, player.getInventory().items.get(0).getCount());
            sources.verify(() -> RegisteredMaterialSources.capture(ctx), never());
            sources.verify(() -> RegisteredMaterialSources.reserve(any(), any(), any(), any()), never());
        }
        verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void admissionReservesOnlyTheConfirmedSourceEvenWhenAnEarlierOfferCanCoverEverything() {
        var earlier = id("a_emc");
        var quoted = id("z_free");
        var iron = StackKey.of(IRON.toStack(1), true);
        var free = new RegisteredMaterialSources.Pool(quoted, quoted);
        var paid = new RegisteredMaterialSources.Pool(earlier, earlier);
        var offers = new RegisteredMaterialSources.StockSnapshot(Map.of(paid, BigInteger.TEN), Map.of(iron, List.of(
                new RegisteredMaterialSources.Stock(earlier, iron, paid, BigInteger.ONE, 8),
                new RegisteredMaterialSources.Stock(quoted, iron, free, BigInteger.ZERO, 8))));
        var hold = validHold(IRON.toStack(5));
        stock.put(IRON, 3L);
        var ctx = mock(Context.class);
        try (var sources = mockSources(ctx, null, offers)) {
            sources.when(() -> RegisteredMaterialSources.reserve(eq(quoted), any(), any(), eq(List.of())))
                    .thenReturn(Optional.of(hold));
            var account = account();
            assertTrue(account.ensure(Map.of(IRON, 8L), List.of(), Map.of(IRON, Map.of(quoted, 5L)), player));
            assertEquals(8L, account.count(IRON));
            sources.verify(() -> RegisteredMaterialSources.reserve(eq(earlier), any(), any(), any()), never());
            verify(hold).commit();
            verify(hold).release();
        }
    }

    @Test
    void registeredHistoryKeepsSameSourceOrderAndDoesNotChangeAfterCancellation() {
        var first = id("first_history");
        var second = id("second_history");
        var iron = StackKey.of(IRON.toStack(1), true);
        var gold = StackKey.of(GOLD.toStack(1), true);
        var offers = new RegisteredMaterialSources.StockSnapshot(Map.of(), Map.of(
                iron, List.of(new RegisteredMaterialSources.Stock(first, iron, new RegisteredMaterialSources.Pool(first, first), BigInteger.ZERO, 20)),
                gold, List.of(new RegisteredMaterialSources.Stock(second, gold, new RegisteredMaterialSources.Pool(second, second), BigInteger.ZERO, 20))));
        var ctx = mock(Context.class);
        var firstHistories = new ArrayList<List<Allocation>>();
        var secondHistories = new ArrayList<List<Allocation>>();
        var holds = new ArrayList<Reservation>();
        try (var registry = mockSources(ctx, null, offers);
             var ledger = ExtractionLedger.forAcquisition(Set.of(Items.IRON_INGOT, Items.GOLD_INGOT))) {
            registry.when(() -> RegisteredMaterialSources.reserve(any(), eq(ctx), any(), any())).thenAnswer(c -> {
                (first.equals(c.getArgument(0)) ? firstHistories : secondHistories).add(c.getArgument(3));
                var hold = mock(Reservation.class);
                holds.add(hold);
                return Optional.of(hold);
            });
            ledger.setStorageEndpoint(endpoint);
            ledger.useRegisteredSources(player, endpoint, Set.of(Items.IRON_INGOT, Items.GOLD_INGOT), UUID.randomUUID(), null);
            assertTrue(ledger.reservePlannedMaterial(IRON.toStack(1), 2, Map.of(first, 2L), offers, player));
            assertTrue(ledger.reservePlannedMaterial(GOLD.toStack(1), 4, Map.of(second, 4L), offers, player));
            assertTrue(ledger.reservePlannedMaterial(IRON.toStack(1), 3, Map.of(first, 3L), offers, player));
            assertTrue(ledger.reservePlannedMaterial(IRON.toStack(1), 5, Map.of(first, 5L), offers, player));
            ledger.releaseReservations(List.of(IRON.toStack(3)));
            assertTrue(ledger.reservePlannedMaterial(IRON.toStack(1), 1, Map.of(first, 1L), offers, player));
            ledger.cancelUncommittedReservations();
        }
        assertEquals(List.of(List.of(), List.of(2L), List.of(2L, 3L), List.of(2L, 5L)),
                firstHistories.stream().map(h -> h.stream().map(Allocation::count).toList()).toList());
        assertEquals(List.of(List.of()), secondHistories);
        assertTrue(firstHistories.get(2).stream().allMatch(a -> a.target().is(Items.IRON_INGOT)));
        assertThrows(UnsupportedOperationException.class, () -> firstHistories.get(2).clear());
        for (var hold : holds) {
            verify(hold).release();
            verify(hold, never()).commit();
        }
    }

    @Test
    void aChangedButAffordableQuoteDoesNotDebitPhysicalOrExternalStock() {
        var source = id("reported_price");
        var expected = DeepPlanningFixture.sharedOffers(source, 10, 1, Items.IRON_INGOT);
        var changed = DeepPlanningFixture.sharedOffers(source, 10, 2, Items.IRON_INGOT);
        stock.put(IRON, 3L);
        try (var sources = mockSources(mock(Context.class), null, changed)) {
            var account = account();
            assertFalse(account.ensure(Map.of(IRON, 8L), List.of(), Map.of(IRON, Map.of(source, 5L)), expected, player));
            assertEquals(RegisteredMaterialSources.QUOTE_CHANGED, failure(account).getKey());
            sources.verify(() -> RegisteredMaterialSources.reserve(any(), any(), any(), any()), never());
            assertEquals(3L, stock.get(IRON));
            assertEquals(0L, account.count(IRON));
        }
    }

    @Test
    void supplementalReservationUsesTheSameRecipeAndRevisionAsTheQuote() {
        var source = id("supplement_source");
        var quote = DeepPlanningFixture.paidOffer(source, Items.IRON_INGOT, 1);
        var plan = new Plan(id("retry"), 7);
        var ctx = mock(Context.class);
        var hold = validHold(IRON.toStack(1));
        try (var sources = mockSources(ctx, plan, quote)) {
            sources.when(() -> RegisteredMaterialSources.reserve(eq(source), eq(ctx), any(), eq(List.of())))
                    .thenReturn(Optional.of(hold));
            var account = account();
            assertTrue(account.ensureSupplement(Map.of(IRON, 1L), List.of(), Map.of(IRON, Map.of(source, 1L)), quote, player, () -> true, plan));
            assertEquals(1L, account.count(IRON));
            assertFalse(account.ensureSupplement(Map.of(IRON, 1L), List.of(), Map.of(IRON, Map.of(source, 1L)), quote, player, () -> true, plan));
            assertEquals(RegisteredMaterialSources.QUOTE_CHANGED, failure(account).getKey());
            verify(hold).commit();
            verify(hold).release();
        }
    }

    @Test
    void secondShareReservationFailureReleasesTheFirstWithoutChargingOrRemovingStock() {
        var source = id("shared_failure");
        var quote = DeepPlanningFixture.sharedOffers(source, 10, 1, Items.IRON_INGOT, Items.GOLD_INGOT);
        var ctx = mock(Context.class);
        var firstHold = mock(Reservation.class);
        stock.put(IRON, 2L);
        try (var sources = mockSources(ctx, null, quote)) {
            sources.when(() -> RegisteredMaterialSources.reserve(eq(source), eq(ctx), any(), eq(List.of())))
                    .thenReturn(Optional.of(firstHold), Optional.empty());
            var account = account();
            assertFalse(account.ensure(ordered(IRON, 8L, GOLD, 4L), List.of(),
                    Map.of(IRON, Map.of(source, 6L), GOLD, Map.of(source, 4L)), quote, player));
            account.close();
            account.close();
            verify(firstHold).release();
            verify(firstHold, never()).commit();
            assertEquals(2L, stock.get(IRON));
            assertEquals(0L, account.count(IRON));
            assertEquals(0L, account.count(GOLD));
        }
    }

    @Test
    void deniedSelectedNetworkDoesNotAuthorizeAnExternalReservation() {
        when(session.snapshotItems(player, Set.of(Items.IRON_INGOT)))
                .thenReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.DENIED));
        var account = account();
        try (var sources = mockSources(mock(Context.class), null, null)) {
            assertFalse(account.ensure(Map.of(IRON, 8L), List.of(), Map.of(IRON, Map.of(id("emc"), 8L)), player));
            assertNotNull(account.admissionFailure());
            assertEquals("DENIED/NONE", failure(account).getArgs()[0]);
            sources.verify(() -> RegisteredMaterialSources.reserve(any(), any(), any(), any()), never());
            assertEquals(0L, account.count(IRON));
        }
    }

    @Test
    void failingNetworkRecheckReleasesTheHoldBeforeAnyCharge() {
        var source = id("emc");
        var ctx = mock(Context.class);
        var offers = mock(RegisteredMaterialSources.StockSnapshot.class);
        var budget = mock(RegisteredMaterialSources.Budget.class);
        var hold = mock(Reservation.class);
        when(offers.budget()).thenReturn(budget);
        when(budget.retain(any())).thenReturn(true);
        when(hold.validate()).thenReturn(true);
        when(session.snapshotItems(player, Set.of(Items.IRON_INGOT))).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(BACKEND, List.of())),
                StorageSnapshotResult.failure(StorageSnapshotStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION));
        try (var sources = mockSources(ctx, null, offers)) {
            sources.when(() -> RegisteredMaterialSources.reserve(eq(source), eq(ctx), any(), eq(List.of())))
                    .thenReturn(Optional.of(hold));
            var account = account();
            assertFalse(account.ensure(Map.of(IRON, 8L), List.of(), Map.of(IRON, Map.of(source, 8L)), player));
            assertEquals("FAILED/BACKEND_EXCEPTION", failure(account).getArgs()[0]);
            verify(hold).release();
            verify(hold, never()).commit();
            assertEquals(0L, account.count(IRON));
        }
    }

    @Test
    void admissionReadsOnlyMissingItemTypesForReservationAndPrecheck() {
        stock.put(IRON, 8L);
        stock.put(GOLD, 5L);
        var required = Set.of(Items.IRON_INGOT);
        var ironKey = session.itemKey(IRON.toStack(1));
        when(session.snapshotItems(player, required)).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(BACKEND, List.of(new StoredItem(ironKey, 8)))));
        clearInvocations(session);

        var account = account();
        assertTrue(acquire(account, IRON, 3));
        verify(session, times(2)).snapshotItems(player, required);
        verify(session, never()).snapshotItems(player);
        assertEquals(3L, account.count(IRON));
        assertEquals(5L, stock.get(IRON));
        assertEquals(5L, stock.get(GOLD));
    }

    @Test
    void laterAdmissionKeepsTheSourceSelectionCapturedAtTaskCreation() {
        stock.put(IRON, 100L);
        player.getInventory().items.set(0, IRON.toStack(7));
        RuntimeMaterialAccount account;
        try (var ignored = new MaterialSourceSelection(true, false, false).enter()) {
            account = account();
        }
        assertEquals(MaterialSourceSelection.ALL, MaterialSourceSelection.current());
        assertEquals(7L, account.available(player).get(StackKey.of(IRON.toStack(1), true)));
        try (var ignored = mockStatic(PlayerUtils.class)) {
            assertFalse(acquire(account, IRON, 10), "后续 tick 不能回退到已禁用的网络取料");
            assertTrue(acquire(account, IRON, 3));
            assertEquals(4, player.getInventory().items.get(0).getCount());
            assertEquals(100L, stock.get(IRON));
            assertTrue(account.take(IRON.toStack(3), 3).complete());
            account.close();
        }
        verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void mixedItemAndFluidPartialAcquisitionRollsBackBothAndDoesNotHoldHalfAdmission() {
        var water = waterKey();
        stock.put(IRON, 2L);
        stock.put(water, 1000L);
        doAnswer(c -> {
            stock.put(water, 600L);
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1000, List.of(water.toStack(400)));
        }).when(session).extractExact(eq(player), eq(itemKey(water)), eq(1000L), eq(false));
        var account = account();
        assertFalse(account.ensure(ordered(IRON, 2L, water, 1000L), List.of(), player));
        assertEquals(2L, stock.get(IRON));
        assertEquals(1000L, stock.get(water));
        assertEquals(0, account.count(IRON));
        assertEquals(0, account.count(water));
        assertFalse(account.uncertain());
    }

    @Test
    void sameNetworkAllowsBothFundedTasksButNeverPromisesOneItemTwice() {
        stock.put(IRON, 10L);
        var first = account();
        var second = account();
        assertTrue(acquire(first, IRON, 6));
        assertFalse(acquire(second, IRON, 5));
        assertTrue(acquire(second, IRON, 4));
        assertEquals(0L, stock.get(IRON));
        assertEquals(6L, first.count(IRON));
        assertEquals(4L, second.count(IRON));
        assertTrue(acquire(first, IRON, 6));
        assertEquals(2, extractions.get());
    }

    @Test
    void differentMaterialsAreAdmittedIndependently() {
        stock.put(IRON, 1L);
        stock.put(GOLD, 1L);
        assertTrue(acquire(account(), IRON, 1));
        assertTrue(acquire(account(), GOLD, 1));
        assertEquals(2, extractions.get());
    }

    @Test
    void admissionShortageDoesNotHoldEarlierMaterials() {
        stock.put(IRON, 1L);
        stock.put(GOLD, 0L);
        var required = ordered(IRON, 1L, GOLD, 1L);
        var account = account();
        assertFalse(account.ensure(required, List.of(), player));
        assertEquals(1L, stock.get(IRON));
        assertEquals(0L, account.count(IRON));
        assertEquals(0, extractions.get());
        assertEquals(new ExtractionLedger.PlannedMaterialShortage(GOLD, 1L, 0L, 0L), account.admissionShortage());

        stock.put(GOLD, 1L);
        assertTrue(account.ensure(required, List.of(), player));
        assertNull(account.admissionShortage());
    }

    @Test
    void readOnlyInitialCheckCountsReusableToolsInResonanceButMatchesTheirExactIdentity() {
        var tool = new ItemStack(Items.IRON_AXE);
        tool.setDamageValue(3);
        var worn = tool.copy();
        worn.setDamageValue(4);
        var graph = initialPlan(tool, InputConsumption.durability(1), null);
        var view = mock(ResonanceStorageView.class);
        when(view.backendId()).thenReturn(BACKEND.value());
        when(view.storedStacks()).thenReturn(
                List.of(new ResonanceStorageView.StoredStack(0, tool)),
                List.of(new ResonanceStorageView.StoredStack(0, worn)));
        try (var resonance = mockStatic(ResonanceCraftingSource.class)) {
            resonance.when(() -> ResonanceCraftingSource.viewsFor(endpoint, player)).thenReturn(List.of(view));
            assertTrue(InitialMaterialPlan.describeKnownInitialShortage(player, endpoint, graph, MaterialSourceSelection.ALL).isEmpty());
            assertTrue(InitialMaterialPlan.describeKnownInitialShortage(player, endpoint, graph, MaterialSourceSelection.ALL).isPresent());
        }
        verify(view, never()).extractExactView(anyInt(), any(), anyInt(), anyBoolean());
        assertEquals(0, extractions.get());
    }

    @Test
    void readOnlyInitialCheckLeavesUnreadableStockAndExternalQuotesToAdmission() {
        var material = GOLD.toStack(1);
        var nativePlan = initialPlan(material, InputConsumption.consumed(), null);
        var quotedPlan = initialPlan(material, InputConsumption.consumed(), id("quote"));
        assertTrue(InitialMaterialPlan.describeKnownInitialShortage(player, endpoint, nativePlan, MaterialSourceSelection.ALL).isPresent());
        assertTrue(InitialMaterialPlan.describeKnownInitialShortage(player, endpoint, quotedPlan, MaterialSourceSelection.ALL).isEmpty());

        doReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION))
                .when(session).snapshotItems(eq(player), eq(Set.of(material.getItem())));
        assertTrue(InitialMaterialPlan.describeKnownInitialShortage(player, endpoint, nativePlan, MaterialSourceSelection.ALL).isEmpty());
    }

    @Test
    void nodeReservationsAreExclusiveAndNeverExtractPublicStockAgain() {
        stock.put(IRON, 2L);
        var account = account();
        assertTrue(acquire(account, IRON, 2));
        var first = account.access.newLedger();
        var second = account.access.newLedger();
        assertEquals(2, first.reserveFromEndpoint(Ingredient.of(Items.IRON_INGOT), 2, endpoint, player).getCount());
        assertTrue(second.reserveFromEndpoint(Ingredient.of(Items.IRON_INGOT), 1, endpoint, player).isEmpty());
        assertTrue(first.commitToEndpoint(endpoint, player));
        first.refundCommittedToEndpoint(endpoint, player);
        first.refundCommittedToEndpoint(endpoint, player);
        assertEquals(2L, account.count(IRON));
        assertEquals(0L, stock.get(IRON));
        account.close();
        account.close();
        assertEquals(2L, stock.get(IRON));
        assertEquals(1, extractions.get());
    }

    @Test
    void cancellingUncommittedNodeReturnsItsClaimToTask() {
        stock.put(IRON, 2L);
        var account = account();
        assertTrue(acquire(account, IRON, 2));
        var node = account.access.newLedger();
        assertEquals(1, node.reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 1, player).getCount());
        node.cancelLastReservation();
        assertEquals(2L, account.count(IRON));
        node.reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 1, player);
        node.close();
        assertEquals(2L, account.count(IRON));
        node.reset();
        assertEquals(2L, account.count(IRON));
    }

    @Test
    void completingOneNodeOnlyRefundsUnusedTaskStock() {
        stock.put(IRON, 5L);
        var account = account();
        assertTrue(acquire(account, IRON, 5));
        var node = account.access.newLedger();
        node.reserveExactAcrossNetworkAndInventory(IRON.toStack(1), 3, endpoint, player);
        assertTrue(node.commitToEndpoint(endpoint, player));
        node.settleAllCommitted();
        node.reset();
        account.close();
        assertEquals(2L, stock.get(IRON));
    }

    @Test
    void supplementalAcquisitionUsesSameTaskAccount() {
        stock.put(IRON, 2L);
        var account = account();
        assertTrue(acquire(account, IRON, 1));
        var node = account.access.newLedger();
        node.reserveExactAcrossNetworkAndInventory(IRON.toStack(1), 2, endpoint, player);
        assertTrue(node.commitToEndpoint(endpoint, player));
        node.refundCommittedToEndpoint(endpoint, player);
        account.close();
        assertEquals(2L, stock.get(IRON));
        assertEquals(2, extractions.get());
    }

    @Test
    void exactNbtIsNeverReplacedWithAnotherVariant() {
        var named = new ItemStack(Items.IRON_INGOT);
        named.getOrCreateTag().putString("variant", "specific");
        var specific = MaterialKey.of(named);
        stock.put(IRON, 1L);
        stock.put(specific, 1L);
        var account = account();
        assertTrue(acquire(account, specific, 1));
        assertEquals(1L, stock.get(IRON));
        assertEquals(0L, stock.get(specific));
        assertEquals(0L, account.count(IRON));
    }

    @Test
    void indeterminateExtractionIsNeverRetried() {
        stock.put(IRON, 2L);
        doAnswer(c -> {
            extractions.incrementAndGet();
            stock.put(IRON, stock.get(IRON) - 1);
            return StorageOperationResult.indeterminateExtraction(1, List.of(), List.of(), StorageDiagnosticCode.BACKEND_EXCEPTION);
        }).when(session).extractExact(any(), any(), anyLong(), eq(false));
        var account = account();
        assertFalse(acquire(account, IRON, 1));
        assertTrue(account.uncertain());
        assertFalse(acquire(account, IRON, 1));
        account.close();
        assertEquals(1, extractions.get());
        assertEquals(1L, stock.get(IRON));
    }

    @Test
    void auditExcludesConfirmedRollbackAndConfirmedExtractionFragments() {
        stock.put(IRON, 2L);
        stock.put(GOLD, 2L);
        var goldKey = session.itemKey(GOLD.toStack(1));
        doAnswer(c -> {
            stock.put(GOLD, 0L);
            return StorageOperationResult.indeterminateExtraction(2, List.of(GOLD.toStack(1)),
                    List.of(), StorageDiagnosticCode.BACKEND_EXCEPTION);
        }).when(session).extractExact(eq(player), eq(goldKey), eq(2L), eq(false));
        var audit = withAudit(() -> assertFalse(account().ensure(ordered(IRON, 2L, GOLD, 2L), List.of(), player)));
        assertEquals(2L, stock.get(IRON));
        assertEquals(1L, stock.get(GOLD));
        assertEquals(1, audit.pendingAttempts().size());
        assertEquals("minecraft:gold_ingot", audit.pendingAttempts().get(0).resourceId().toString());
        assertEquals(1L, audit.pendingAttempts().get(0).amount());
    }

    @Test
    void simulatedExtractionCannotBeCountedAsConfirmedMaterial() {
        stock.put(IRON, 2L);
        doReturn(StorageOperationResult.extracted(StorageOperationMode.SIMULATE, 2, List.of(IRON.toStack(2))))
                .when(session).extractExact(any(), any(), anyLong(), eq(false));
        var audit = withAudit(() -> {
            var account = account();
            assertFalse(acquire(account, IRON, 2));
            assertTrue(account.uncertain());
            verify(session, never()).insert(any(), any(), anyBoolean());
        });
        assertEquals(2L, audit.pendingAttempts().get(0).amount());
    }

    @Test
    void simulatedRollbackCannotBeCountedAsConfirmedRefund() {
        stock.put(IRON, 2L);
        doReturn(StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(IRON.toStack(1))))
                .when(session).extractExact(any(), any(), anyLong(), eq(false));
        doAnswer(c -> StorageOperationResult.inserted(StorageOperationMode.SIMULATE, c.getArgument(1), ItemStack.EMPTY))
                .when(session).insert(any(), any(), eq(false));
        var audit = withAudit(() -> {
            var account = account();
            assertFalse(acquire(account, IRON, 2));
            assertTrue(account.uncertain());
        });
        assertEquals(1, audit.pendingAttempts().size());
        assertEquals(1L, audit.pendingAttempts().get(0).amount());
    }

    @Test
    void closingAnAccountRefundsHeldFluidEvenAfterAccountIsClosedForDelivery() {
        var water = waterKey();
        stock.put(water, 1000L);
        var account = account();
        assertTrue(acquire(account, water, 1000));
        assertEquals(1000L, account.count(water));
        account.close();
        account.close();
        assertEquals(1000L, stock.get(water));
        assertEquals(0L, account.count(water));
        assertFalse(account.uncertain());
    }

    @Test
    void invalidFluidRefundReceiptsFreezeAndNeverGenerateAnAutomaticRefund() {
        var input = new FluidStack(Fluids.WATER, 1000);
        var wrongTag = new FluidStack(Fluids.WATER, 1000);
        wrongTag.getOrCreateTag().putString("grade", "other");
        var invalid = List.of(
                StorageFluidOperationResult.inserted(StorageOperationMode.SIMULATE, input, FluidStack.EMPTY),
                StorageFluidOperationResult.extracted(StorageOperationMode.PERFORM, 1000, List.of(input)),
                StorageFluidOperationResult.inserted(StorageOperationMode.PERFORM, input, wrongTag),
                new StorageFluidOperationResult(StorageOperationResult.Kind.INSERT, StorageOperationMode.PERFORM,
                        StorageOperationStatus.SUCCESS, 1000, 800, true, List.of(), List.of(),
                        FluidStack.EMPTY, StorageDiagnosticCode.NONE));
        var recovery = mock(FluidRecoveryStore.class);
        var audit = withAudit(() -> {
            try (var recoveries = mockStatic(FluidRecoveryStore.class)) {
                recoveries.when(() -> FluidRecoveryStore.get(server)).thenReturn(recovery);
                for (var receipt : invalid) {
                    doReturn(receipt).when(session).insertFluid(eq(player), any(), eq(false));
                    var account = account();
                    account.addFluid(input);
                    account.close();
                    account.close();
                    assertTrue(account.uncertain());
                }
                verifyNoInteractions(recovery);
            }
        });
        assertEquals(invalid.size(), audit.pendingAttempts().size());
        assertTrue(audit.pendingAttempts().stream().allMatch(a -> a.amount() == 1000L));
    }

    @Test
    void confirmedPartialFluidRefundQueuesOnlyTheExactRemainder() {
        var input = new FluidStack(Fluids.WATER, 1000);
        input.getOrCreateTag().putString("grade", "pure");
        var remainder = input.copy();
        remainder.setAmount(300);
        doReturn(StorageFluidOperationResult.inserted(StorageOperationMode.PERFORM, input, remainder))
                .when(session).insertFluid(eq(player), any(), eq(false));
        var recovery = mock(FluidRecoveryStore.class);
        try (var recoveries = mockStatic(FluidRecoveryStore.class);
             var deliveries = mockStatic(FluidRecoveryDelivery.class)) {
            recoveries.when(() -> FluidRecoveryStore.get(server)).thenReturn(recovery);
            var account = account();
            account.addFluid(input);
            account.close();
            account.close();
            assertFalse(account.uncertain());
            var saved = ArgumentCaptor.forClass(CompoundTag.class);
            verify(recovery).retainRaw(eq(player.getUUID()), saved.capture(), isNull());
            assertEquals(300, saved.getValue().getInt("Amount"));
            assertEquals(input.getTag(), saved.getValue().getCompound("Tag"));
            deliveries.verify(() -> FluidRecoveryDelivery.claim(player));
        }
    }

    @Test
    void simulatedItemRefundIsAuditedRatherThanTreatedAsDelivered() {
        doAnswer(c -> StorageOperationResult.inserted(StorageOperationMode.SIMULATE, c.getArgument(1), ItemStack.EMPTY))
                .when(session).insert(eq(player), any(), eq(false));
        var audit = withAudit(() -> {
            var account = account();
            account.add(IRON.toStack(2));
            account.close();
            assertTrue(account.uncertain());
        });
        assertEquals(1, audit.pendingAttempts().size());
        assertEquals(2L, audit.pendingAttempts().get(0).amount());
    }

    @Test
    void wrongPlayerCannotReadOrSpendTaskStock() {
        var account = account();
        account.add(IRON.toStack(2));
        var other = mock(ServerPlayer.class);
        when(other.getUUID()).thenReturn(UUID.randomUUID());
        assertTrue(account.access.available(other, endpoint).isEmpty());
        assertFalse(account.access.snapshot(other, endpoint).successful());
        assertTrue(account.access.newLedger().reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 1, other).isEmpty());
        assertEquals(2L, account.count(IRON));
    }

    @Test
    void secondPlayerCannotAcquireItemsHeldByFirstPlayer() {
        stock.put(IRON, 1L);
        var first = account();
        assertTrue(acquire(first, IRON, 1));
        var other = mock(ServerPlayer.class);
        when(other.getUUID()).thenReturn(UUID.randomUUID());
        when(other.getInventory()).thenReturn(new Inventory(other));
        RsiTestKit.setField(other, "server", server);
        var second = new RuntimeMaterialAccount(UUID.randomUUID(), other.getUUID(), server, () -> session);
        assertFalse(second.ensure(Map.of(IRON, 1L), List.of(), other));
        assertEquals(1, extractions.get());
        first.close();
        assertTrue(second.ensure(Map.of(IRON, 1L), List.of(), other));
    }

    @Test
    void partialExtractionRestoresEarlierConfirmedInputsBeforeRetry() {
        stock.put(IRON, 2L);
        stock.put(GOLD, 2L);
        doAnswer(c -> {
            stock.put(GOLD, 1L);
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(GOLD.toStack(1)));
        }).when(session).extractExact(any(), eq(itemKey(GOLD)), eq(2L), eq(false));
        var account = account();
        assertFalse(account.ensure(ordered(IRON, 2L, GOLD, 2L), List.of(), player));
        assertFalse(account.uncertain());
        assertEquals(2L, stock.get(IRON));
        assertEquals(2L, stock.get(GOLD));
        assertEquals(0L, account.count(IRON));
    }

    @Test
    void unknownRollbackFreezesTheAcquisition() {
        stock.put(IRON, 2L);
        doAnswer(c -> StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(IRON.toStack(1))))
                .when(session).extractExact(any(), any(), anyLong(), eq(false));
        doAnswer(c -> StorageOperationResult.indeterminateInsert(c.getArgument(1), StorageDiagnosticCode.BACKEND_EXCEPTION))
                .when(session).insert(any(), any(), eq(false));
        var account = account();
        assertFalse(acquire(account, IRON, 2));
        assertTrue(account.uncertain());
        clearInvocations(session);
        assertFalse(acquire(account, IRON, 2));
        verify(session, never()).extractExact(any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void inventoryOnlyTasksShareTheSamePhysicalInventory() {
        player.getInventory().items.set(0, IRON.toStack(1));
        var first = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), server, null);
        var second = new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), server, null);
        try (var ignored = mockStatic(PlayerUtils.class)) {
            assertTrue(acquire(first, IRON, 1));
            assertFalse(acquire(second, IRON, 1));
            assertTrue(player.getInventory().items.get(0).isEmpty());
        }
    }

    @Test
    void directDelegateExtractionAlsoConsumesHeldInputs() {
        stock.put(IRON, 3L);
        var account = account();
        assertTrue(acquire(account, IRON, 3));
        assertEquals(2L, account.access.extractExact(player, endpoint, IRON.toStack(1), 2, true).transferredAmount().orElseThrow());
        assertEquals(3L, account.count(IRON));
        assertEquals(2L, account.access.extractExact(player, endpoint, IRON.toStack(1), 2, false).transferredAmount().orElseThrow());
        account.close();
        assertEquals(1L, stock.get(IRON));
        assertEquals(1, extractions.get());
    }

    @Test
    void taskSnapshotIncludesOnlyItsOwnMaterialsAndExternalSnapshotStaysPublic() {
        stock.put(IRON, 5L);
        stock.put(GOLD, 2L);
        var first = account();
        var second = account();
        assertTrue(acquire(first, IRON, 2));
        assertTrue(acquire(second, IRON, 1));
        var ironKey = session.itemKey(IRON.toStack(1));
        assertEquals(4L, first.access.snapshot(player, endpoint).snapshot().orElseThrow().countExact(ironKey));
        assertEquals(2L, endpoint.snapshot(player, Set.of(Items.IRON_INGOT)).snapshot().orElseThrow().countExact(ironKey));
        assertEquals(4L, first.access.available(player, endpoint).get(StackKey.of(IRON.toStack(1), true)));
        CraftStorageEndpoint sameNetwork = () -> session;
        assertEquals(4L, first.access.snapshot(player, sameNetwork).snapshot().orElseThrow().countExact(ironKey));
        assertEquals(3L, second.access.snapshot(player, sameNetwork).snapshot().orElseThrow().countExact(ironKey));
        assertEquals(2L, endpoint.snapshot(player).snapshot().orElseThrow().countExact(session.itemKey(IRON.toStack(1))));
    }

    @Test
    void taskExactAndMatchingExtractionPreserveSimulation() {
        stock.put(IRON, 3L);
        var account = account();
        assertTrue(acquire(account, IRON, 3));
        assertEquals(2L, account.access.extractExact(player, endpoint, IRON.toStack(1), 2, true).transferredAmount().orElseThrow());
        assertEquals(3L, account.count(IRON));
        assertEquals(2L, account.access.extractExact(player, endpoint, IRON.toStack(1), 2, false).transferredAmount().orElseThrow());
        assertEquals(1L, account.access.extractMatching(player, endpoint, Ingredient.of(Items.IRON_INGOT), 2, false)
                .transferredAmount().orElseThrow());
        assertEquals(0L, account.count(IRON));
        assertEquals(1, extractions.get());
    }

    @Test
    void otherNetworkDoesNotSeeOrConsumeCurrentTasksMaterials() {
        stock.put(IRON, 2L);
        var account = account();
        assertTrue(acquire(account, IRON, 2));
        var otherSession = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(otherSession.reference()).thenReturn(new StorageReference(BACKEND, "other-network"));
        when(otherSession.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(BACKEND, List.of())));
        var empty = StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, List.of());
        when(otherSession.extractExact(eq(player), any(), eq(1L), eq(false))).thenReturn(empty);
        CraftStorageEndpoint other = () -> otherSession;
        assertFalse(account.access.snapshot(player, other).successful());
        assertTrue(account.access.extractExact(player, other, IRON.toStack(1), 1, false).extractedStacks().isEmpty());
        assertTrue(account.access.newLedger().reserveFromEndpoint(Ingredient.of(Items.IRON_INGOT), 1, other, player).isEmpty());
        verify(otherSession, never()).extractExact(any(), any(), anyLong(), anyBoolean());
        assertTrue(other.snapshot(player).snapshot().orElseThrow().items().isEmpty());
        assertTrue(MaterialSources.listAllAvailableFresh(player, other).isEmpty());
        assertSame(empty, other.extractExact(player, IRON.toStack(1), 1, false));
        assertEquals(2L, account.count(IRON));
    }

    @Test
    void refundLinkageFailureDoesNotStopReturningOtherMaterialsOrRetry() {
        stock.put(IRON, 1L);
        stock.put(GOLD, 1L);
        var account = account();
        assertTrue(acquire(account, IRON, 1));
        assertTrue(acquire(account, GOLD, 1));
        doThrow(new NoClassDefFoundError("backend disappeared"))
                .when(session).insert(eq(player), argThat(s -> s.is(Items.IRON_INGOT)), eq(false));
        account.close();
        assertTrue(account.uncertain());
        assertEquals(1L, stock.get(GOLD));
        clearInvocations(session);
        account.close();
        verify(session, never()).insert(any(), any(), anyBoolean());
    }

    @Test
    void coordinatorRejectsDuplicateCraftAndReleasesUnusedStock() {
        stock.put(IRON, 1L);
        var coordinator = new GlobalMaterialCoordinator();
        UUID id = UUID.randomUUID();
        var account = coordinator.open(id, player.getUUID(), server, endpoint);
        assertTrue(acquire(account, IRON, 1));
        assertThrows(IllegalStateException.class, () -> coordinator.open(id, player.getUUID(), server, endpoint));
        assertEquals(1, coordinator.size());
        coordinator.release(id);
        coordinator.release(id);
        assertEquals(0, coordinator.size());
        assertEquals(1L, stock.get(IRON));
    }

    // ── Local Builders & Fixtures ──

    private RuntimeMaterialAccount account() {
        return new RuntimeMaterialAccount(UUID.randomUUID(), player.getUUID(), server, endpoint);
    }

    private boolean acquire(RuntimeMaterialAccount account, MaterialKey material, long count) {
        return account.ensure(Map.of(material, count), List.of(), player);
    }

    private static StorageItemKey itemKey(MaterialKey mat) {
        return StorageItemKey.fromItemStack(BACKEND, mat.toStack(1));
    }

    private static MaterialKey waterKey() {
        return MaterialKey.of(FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1)));
    }

    private static Map<MaterialKey, Long> ordered(MaterialKey k1, long v1, MaterialKey k2, long v2) {
        var map = new LinkedHashMap<MaterialKey, Long>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }

    private static TranslatableContents failure(RuntimeMaterialAccount account) {
        return (TranslatableContents) account.admissionFailure().getContents();
    }

    private static Reservation validHold(ItemStack... extracted) {
        var hold = mock(Reservation.class);
        when(hold.validate()).thenReturn(true);
        when(hold.commit()).thenReturn(new Extraction(List.of(extracted), false));
        return hold;
    }

    private MockedStatic<RegisteredMaterialSources> mockSources(
            Context ctx, Plan plan, RegisteredMaterialSources.StockSnapshot offers) {
        // 只替换外部材料源交互，报价上限与共享额度仍按真实逻辑计算。
        var sources = mockStatic(RegisteredMaterialSources.class, CALLS_REAL_METHODS);
        sources.when(() -> RegisteredMaterialSources.hasEnabled(any())).thenReturn(true);
        sources.when(() -> RegisteredMaterialSources.context(eq(player), eq(endpoint), any(), anySet(),
                eq(Phase.TASK), plan == null ? isNull() : eq(plan), any())).thenReturn(ctx);
        if (offers != null) sources.when(() -> RegisteredMaterialSources.capture(ctx)).thenReturn(offers);
        return sources;
    }

    private MaterialTransferAuditLedger withAudit(Runnable body) {
        var audit = new MaterialTransferAuditLedger();
        try (var ledgers = mockStatic(MaterialTransferAuditLedger.class)) {
            ledgers.when(() -> MaterialTransferAuditLedger.get(server)).thenReturn(audit);
            body.run();
        }
        return audit;
    }

    private static CraftPlanGraph initialPlan(ItemStack stack, InputConsumption consumption, ResourceLocation source) {
        var node = new NodeId(0);
        var port = new InputPortId(node, 0);
        var input = new InputDemand(port, Ingredient.of(stack), 1, consumption, stack);
        var terminal = new CraftNode(node, id("prepare"), "generic", null, 1,
                List.of(), List.of(), false, null, null, List.of(input), List.of());
        var material = MaterialKey.of(stack);
        var allocation = new MaterialAllocation(new AllocationId(0), port,
                new MaterialSource.InitialPool(material, source), material, 1);
        return new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(terminal), List.of(allocation),
                List.of(), List.of(), List.of(node));
    }
}
