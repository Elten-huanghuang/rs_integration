package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.util.PlayerUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.items.IItemHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExtractionLedgerEndpointTest extends BootstrapTest {
    @Test
    void bulkPartialSettlementAndQueuedRefundKeepInFlightMaterialOwned() {
        int requested = 50_000_000;
        when(player.getInventory()).thenReturn(new Inventory(player));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(new ItemStack(Items.STONE, requested))))));
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq((long) requested), eq(false)))
                .thenReturn(StorageOperationResult.extracted(StorageOperationMode.PERFORM, requested,
                        List.of(new ItemStack(Items.STONE, requested))));
        assertEquals(requested, ledger.reserveExactAcrossNetworkAndInventory(
                new ItemStack(Items.STONE), requested, endpoint, player).getCount());
        assertTrue(ledger.commitToEndpoint(endpoint, player));
        // 20M 已完成，10M 在途，20M 从未派发。
        ledger.releaseCommittedEntries(List.of(new ItemStack(Items.STONE, 20_000_000)));
        ledger.refundCommittedMaterials(List.of(new ItemStack(Items.STONE, 20_000_000)), endpoint, player);
        assertTrue(ledger.isCommitted());
        assertEquals(20_000_000, refunds.stream().mapToLong(ItemStack::getCount).sum());
        // 在途实物清理只找回 3M，其余已经消耗，不能按预留数退款。
        ledger.retainCommittedRefunds(List.of(new ItemStack(Items.STONE, 3_000_000)));
        ledger.refundCommittedToEndpoint(endpoint, player);
        ledger.refundCommittedToEndpoint(endpoint, player);
        assertEquals(23_000_000, refunds.stream().mapToLong(ItemStack::getCount).sum());
    }

    private final StorageBackendId backend = new StorageBackendId("test");
    private final List<ItemStack> refunds = new ArrayList<>();
    private StorageSession session;
    private CraftStorageEndpoint endpoint;
    private ServerPlayer player;
    private ExtractionLedger ledger;
    private final Ingredient ingredient = Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT);

    @BeforeEach
    void setUp() throws Exception {
        player = mock(ServerPlayer.class);
        var field = ServerPlayer.class.getField("server");
        field.setAccessible(true);
        field.set(player, mock(MinecraftServer.class));
        session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, "ledger-test"));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(named("first", 20)),
                        stored(named("second", 20)), stored(new ItemStack(Items.GOLD_INGOT, 20))))));
        doAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            refunds.add(stack.copy());
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        }).when(session).insert(eq(player), any(ItemStack.class), eq(false));
        endpoint = () -> session;
        ledger = ExtractionLedger.external();
    }

    @Test
    void mixedNbtReservationNeverUsesAnUntaggedStrictAlternative() {
        ItemStack tagged = new ItemStack(Items.DIAMOND);
        tagged.getOrCreateTag().putInt("level", 1);
        ItemStack plain = new ItemStack(Items.DIAMOND);
        ItemStack ordinary = new ItemStack(Items.EMERALD);
        ordinary.getOrCreateTag().putInt("arbitrary", 2);
        Ingredient mixed = CompoundIngredient.of(StrictNBTIngredient.of(tagged), Ingredient.of(Items.EMERALD));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(plain)))));
        assertTrue(ledger.reserveFromEndpoint(mixed, 1, endpoint, player).isEmpty());
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));

        for (ItemStack accepted : List.of(tagged, ordinary)) {
            var inputLedger = ExtractionLedger.external();
            when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                    new StorageSnapshot(backend, List.of(stored(plain), stored(accepted)))));
            when(session.extractMatching(player, mixed, 1, false))
                    .thenReturn(StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, List.of(accepted)));
            assertTrue(ItemStack.isSameItemSameTags(accepted, inputLedger.reserveFromEndpoint(mixed, 1, endpoint, player)));
            assertTrue(inputLedger.commitToEndpoint(endpoint, player));
            assertEquals(List.of(MaterialKey.of(accepted)),
                    inputLedger.committedFragments().stream().map(MaterialKey::of).toList());
        }
    }

    @Test
    void fluidBackendCannotReserveTheSameStoredBucketTwice() {
        when(session.capabilities()).thenReturn(Set.of(StorageCapability.FLUID_STORAGE));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(new ItemStack(Items.WATER_BUCKET))))));
        Ingredient bucket = Ingredient.of(Items.WATER_BUCKET);
        assertEquals(1, ledger.reserveFromEndpoint(bucket, 1, endpoint, player).getCount());
        assertTrue(ledger.reserveFromEndpoint(bucket, 1, endpoint, player).isEmpty());
        verify(session, never()).extractContainerFluid(any(), any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void selectedEndpointMayFallBackToPlayerInventory() {
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 2));
        when(player.getInventory()).thenReturn(inventory);
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of())));

        ItemStack reserved = ledger.reserve(
                Ingredient.of(Items.IRON_INGOT), 2, endpoint, player, null, null);

        assertEquals(2, reserved.getCount());
        assertTrue(ledger.describeEntries().get(0).contains("source=inventory"));
        assertEquals(ExtractionLedger.State.RESERVING, ledger.state());
    }

    @Test
    void taglessPlanningTemplateReservesAndExtractsEmptyTagFromMainInventory() {
        Inventory inventory = new Inventory(player);
        ItemStack variant = new ItemStack(Items.NETHER_STAR);
        variant.getOrCreateTag().putInt("state", 1);
        ItemStack emptyTag = new ItemStack(Items.NETHER_STAR);
        emptyTag.setTag(new CompoundTag());
        inventory.setItem(0, variant);
        inventory.setItem(1, emptyTag);
        when(player.getInventory()).thenReturn(inventory);

        ItemStack template = MaterialKey.of(emptyTag).toStack(1);
        assertNull(template.getTag());
        assertEquals(1, ledger.countAvailableExactForBatch(template, player));
        assertEquals(1, ledger.reserveExactAcrossNetworkAndInventory(template, 1, null, player).getCount());
        assertTrue(ledger.reserveExactAcrossNetworkAndInventory(emptyTag, 1, null, player).isEmpty());

        try (MockedStatic<PlayerUtils> ignored = mockStatic(PlayerUtils.class)) {
            assertTrue(ledger.commitToEndpoint(null, player));
        }

        assertSame(variant, inventory.getItem(0));
        assertEquals(1, variant.getCount());
        assertTrue(inventory.getItem(1).isEmpty());
        assertEquals(new CompoundTag(), ledger.committedFragments().get(0).getTag());
    }

    @Test
    void logicalInitialPoolWithDefaultNbtStillExtractsTheExactTool() {
        Inventory inventory = new Inventory(player);
        ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
        worn.setDamageValue(100);
        inventory.setItem(0, worn);
        when(player.getInventory()).thenReturn(inventory);

        MaterialKey planKey = new MaterialKey(Items.IRON_PICKAXE, null);
        assertNotEquals(planKey, MaterialKey.of(planKey.toStack(1)));
        var source = new MaterialSource.InitialPool(planKey);
        var broker = new MaterialBroker();
        broker.publish(source, planKey, 1);
        broker.visitMonitorMaterials((key, held, planned) -> {
            assertEquals(planKey, key);
            assertEquals(0, held);
            assertEquals(1, planned);
        });
        var token = broker.reserve(new NodeId(0), List.of(new MaterialBroker.Request(source, planKey, 1)));
        ItemStack template = broker.checkout(token).initialStacks().get(0);
        assertTrue(ledger.reserveExactAcrossNetworkAndInventory(template, 1, null, player).isEmpty());

        inventory.setItem(1, new ItemStack(Items.IRON_PICKAXE));
        assertFalse(ledger.reserveExactAcrossNetworkAndInventory(template, 1, null, player).isEmpty());
        try (MockedStatic<PlayerUtils> ignored = mockStatic(PlayerUtils.class)) {
            assertTrue(ledger.commitToEndpoint(null, player));
        }
        assertTrue(inventory.getItem(1).isEmpty());
        assertSame(worn, inventory.getItem(0));
        assertEquals(100, worn.getDamageValue());
    }

    @Test
    void batchInspectionUsesStoredAggregateAmountInsteadOfDisplayCount() {
        when(player.getInventory()).thenReturn(new Inventory(player));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(
                        stored(new ItemStack(Items.IRON_INGOT, 41))))));
        ledger.setStorageEndpoint(endpoint);

        ExtractionLedger.BatchMatch match = ledger.inspectBatchMatching(
                Ingredient.of(Items.IRON_INGOT), player);

        assertTrue(match.snapshotReadable());
        assertEquals(41, match.available());
    }

    @Test
    void selectedEndpointAndPlayerInventoryShareOneReservation() {
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        when(player.getInventory()).thenReturn(inventory);
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(
                        stored(new ItemStack(Items.IRON_INGOT, 5))))));

        ItemStack reserved = ledger.reserve(
                Ingredient.of(Items.IRON_INGOT), 10, endpoint, player, null, null);

        assertEquals(10, reserved.getCount());
        assertTrue(ledger.describeEntries().stream()
                .anyMatch(entry -> entry.contains("source=network")));
        assertTrue(ledger.describeEntries().stream()
                .anyMatch(entry -> entry.contains("source=inventory")));
    }

    @Test
    void exactTaglessReservationCommitsThroughExactExtraction() {
        ItemStack stone = new ItemStack(Items.STONE);
        int requested = Integer.MAX_VALUE - 1;
        when(player.getInventory()).thenReturn(new Inventory(player));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(new ItemStack(Items.STONE, requested))))));
        when(session.extractExact(eq(player), any(StorageItemKey.class),
                eq((long) requested), eq(false)))
                .thenReturn(StorageOperationResult.extracted(
                        StorageOperationMode.PERFORM, requested,
                        List.of(new ItemStack(Items.STONE, requested))));

        assertEquals(requested, ledger.reserveExactAcrossNetworkAndInventory(
                stone, requested, endpoint, player).getCount());
        assertTrue(ledger.commitToEndpoint(null, player));

        verify(session).extractExact(
                eq(player), any(StorageItemKey.class), eq((long) requested), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
    }

    @Test
    void aBoundSlotNeverFallsBackToIngredientMatchingWhenExactStockDisappears() {
        when(player.getInventory()).thenReturn(new Inventory(player));
        ItemStack wanted = named("first", 4);
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false)))
                .thenReturn(StorageOperationResult.extracted(StorageOperationMode.PERFORM, 4, List.of()));
        assertEquals(4, ledger.reserveBoundSlotInput(wanted, 4, endpoint, player).getCount());

        assertFalse(ledger.commitToEndpoint(endpoint, player));
        verify(session).extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
        assertTrue(refunds.isEmpty());
    }

    @Test
    void aBoundSlotReturnsTheActualFragmentIfTheBackendExtractsTheWrongNbt() {
        when(player.getInventory()).thenReturn(new Inventory(player));
        ItemStack wanted = named("first", 4);
        ItemStack wrong = named("second", 4);
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false)))
                .thenReturn(StorageOperationResult.extracted(StorageOperationMode.PERFORM, 4, List.of(wrong)));
        assertEquals(4, ledger.reserveBoundSlotInput(wanted, 4, endpoint, player).getCount());

        assertFalse(ledger.commitToEndpoint(endpoint, player));
        ledger.rollback(player);
        assertStacks(List.of(wrong), refunds);
    }

    @Test
    void unreadableBackpackTypeIsSkippedAfterFirstFailure() {
        IItemHandler broken = mock(IItemHandler.class);
        when(broken.getStackInSlot(anyInt()))
                .thenThrow(new ClassCastException("Long cannot be cast to Integer"));

        assertTrue(ledger.readBackpackSlot(broken, 0).isEmpty());
        assertTrue(ledger.readBackpackSlot(broken, 1).isEmpty());

        verify(broken, times(1)).getStackInSlot(anyInt());
    }

    @Test
    void failedInventoryTopUpRollsBackTheEndpointReservation() {
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        when(player.getInventory()).thenReturn(inventory);
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(
                        stored(new ItemStack(Items.IRON_INGOT, 5))))));

        ItemStack reserved = ledger.reserve(
                Ingredient.of(Items.IRON_INGOT), 10, endpoint, player, null, null);

        assertTrue(reserved.isEmpty());
        assertTrue(ledger.describeEntries().isEmpty());
    }

    @Test
    void filledBucketsAreRecheckedBeforeAnyExtraction() {
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(new ItemStack(Items.WATER_BUCKET))))));
        assertEquals(1, ledger.reserveFromEndpoint(Ingredient.of(Items.WATER_BUCKET), 1, endpoint, player).getCount());
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(backend, List.of())));
        assertFalse(ledger.commitToEndpoint(null, player));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
    }

    @Test
    void committedRefundPreservesEveryItemAndNbtFragmentAndIsIdempotent() {
        List<ItemStack> actual = List.of(named("first", 2), named("second", 1),
                new ItemStack(Items.GOLD_INGOT, 2));
        reserve(5, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 5, actual));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.refundCommittedToEndpoint(null, player);
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(actual, refunds);
    }

    @Test
    void offlineNetworkRefundUsesTheOriginalEndpointAndCommitIdentity() {
        reserve(3, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 3,
                List.of(named("first", 3))));
        assertTrue(ledger.commitToEndpoint(null, player));

        ledger.refundCommittedToEndpoint(null, null);
        ledger.refundCommittedToEndpoint(null, null);

        assertStacks(List.of(named("first", 3)), refunds);
        verify(session, times(1)).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test
    void offlinePartialNetworkRefundPersistsOnlyTheUnstoredRemainder() {
        UUID owner = UUID.randomUUID();
        when(player.getUUID()).thenReturn(owner);
        reserve(3, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 3,
                List.of(named("first", 3))));
        assertTrue(ledger.commitToEndpoint(null, player));
        doReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM,
                named("first", 3), named("first", 1)))
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        CraftItemRecovery recovery = mock(CraftItemRecovery.class);
        try (MockedStatic<CraftItemRecovery> data = mockStatic(CraftItemRecovery.class)) {
            data.when(() -> CraftItemRecovery.get(player.server)).thenReturn(recovery);
            ledger.refundCommittedToEndpoint(null, null);
            ledger.refundCommittedToEndpoint(null, null);
        }
        verify(recovery).retain(eq(owner), argThat(stack ->
                ItemStack.isSameItemSameTags(stack, named("first", 1)) && stack.getCount() == 1));
        verify(session, times(1)).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test
    void offlineEndpointAccessDenialKeepsItemsInOwnerRecovery() {
        UUID owner = UUID.randomUUID();
        when(player.getUUID()).thenReturn(owner);
        reserve(2, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2,
                List.of(named("first", 2))));
        assertTrue(ledger.commitToEndpoint(null, player));
        doReturn(StorageOperationResult.failedInsert(StorageOperationMode.PERFORM,
                named("first", 2), StorageOperationStatus.DENIED))
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        CraftItemRecovery recovery = mock(CraftItemRecovery.class);
        try (MockedStatic<CraftItemRecovery> data = mockStatic(CraftItemRecovery.class)) {
            data.when(() -> CraftItemRecovery.get(player.server)).thenReturn(recovery);
            ledger.refundCommittedToEndpoint(null, null);
        }
        verify(recovery).retain(eq(owner), argThat(stack -> stack.getCount() == 2));
        verify(session).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test
    void partialFluidRefundKeepsOnlyTheUnstoredAmountInRecovery() {
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        ItemStack fluid = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 250));
        Ingredient fluidIngredient = Ingredient.of(fluid.copyWithCount(1));
        StorageSnapshot fluidSnapshot = new StorageSnapshot(backend, List.of(stored(fluid)));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(fluidSnapshot));
        assertEquals(250, ledger.reserveFromEndpoint(fluidIngredient, 250, endpoint, player).getCount());
        when(session.extractMatching(player, fluidIngredient, 250, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 250, List.of(fluid)));
        assertTrue(ledger.commitToEndpoint(null, player));

        ItemStack remainder = fluid.copyWithCount(100);
        doReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, fluid, remainder))
                .when(session).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
        FluidRecoveryStore recovery = mock(FluidRecoveryStore.class);
        try (MockedStatic<FluidRecoveryStore> savedData = mockStatic(FluidRecoveryStore.class)) {
            savedData.when(() -> FluidRecoveryStore.get(player.server)).thenReturn(recovery);
            ledger.refundCommittedToEndpoint(null, player);
            ledger.refundCommittedToEndpoint(null, player);
        }
        ArgumentCaptor<CompoundTag> captured = ArgumentCaptor.forClass(CompoundTag.class);
        verify(recovery).retainRaw(eq(player.getUUID()), captured.capture(), isNull());
        assertEquals(100, captured.getValue().getInt("Amount"));
        verify(session, times(1)).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
    }

    @Test
    void offlineFluidRefundUsesTheOriginalOwnerInsteadOfDroppingAToken() {
        UUID owner = UUID.randomUUID();
        when(player.getUUID()).thenReturn(owner);
        ItemStack fluid = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 250));
        Ingredient fluidIngredient = Ingredient.of(fluid.copyWithCount(1));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(stored(fluid)))));
        assertEquals(250, ledger.reserveFromEndpoint(fluidIngredient, 250, endpoint, player).getCount());
        when(session.extractMatching(player, fluidIngredient, 250, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 250, List.of(fluid)));
        assertTrue(ledger.commitToEndpoint(null, player));

        FluidRecoveryStore recovery = mock(FluidRecoveryStore.class);
        try (MockedStatic<FluidRecoveryStore> savedData = mockStatic(FluidRecoveryStore.class)) {
            savedData.when(() -> FluidRecoveryStore.get(player.server)).thenReturn(recovery);
            ledger.refundCommittedToEndpoint(null, null);
        }
        ArgumentCaptor<CompoundTag> captured = ArgumentCaptor.forClass(CompoundTag.class);
        verify(recovery).retainRaw(eq(owner), captured.capture(), isNull());
        assertEquals(250, captured.getValue().getInt("Amount"));
        verify(session, never()).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
    }

    @Test
    void offlineInventoryRefundIsPersistedForTheOriginalOwner() {
        UUID owner = UUID.randomUUID();
        when(player.getUUID()).thenReturn(owner);
        Inventory inventory = new Inventory(player);
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 3));
        when(player.getInventory()).thenReturn(inventory);
        Ingredient iron = Ingredient.of(Items.IRON_INGOT);
        assertEquals(3, ledger.reserveFromInventory(iron, 3, player).getCount());
        try (MockedStatic<PlayerUtils> playerUtils = mockStatic(PlayerUtils.class)) {
            playerUtils.when(() -> PlayerUtils.broadcastInventoryChanges(player))
                    .thenAnswer(ignored -> null);
            assertTrue(ledger.commitToEndpoint(null, player));
        }

        CraftItemRecovery recovery = mock(CraftItemRecovery.class);
        try (MockedStatic<CraftItemRecovery> recoveryData =
                     mockStatic(CraftItemRecovery.class)) {
            recoveryData.when(() -> CraftItemRecovery.get(player.server)).thenReturn(recovery);
            ledger.refundCommittedToEndpoint(null, null);
        }

        verify(recovery).retain(eq(owner), argThat(stack ->
                stack.is(Items.IRON_INGOT) && stack.getCount() == 3));
    }

    @Test
    void fullCountFailureStillRollsBackIncludingRecoveryItems() {
        List<ItemStack> actual = List.of(named("first", 2), named("second", 3));
        ItemStack recovery = new ItemStack(Items.DIAMOND);
        reserve(5, StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, 5,
                StorageOperationStatus.INVALID_RESPONSE, actual, List.of(recovery),
                StorageDiagnosticCode.BACKEND_EXCEPTION));
        assertFalse(ledger.commitToEndpoint(null, player));
        assertEquals(ExtractionLedger.State.ROLLED_BACK, ledger.state());
        assertStacks(List.of(actual.get(0), actual.get(1), recovery), refunds);
    }

    @Test
    void indeterminateExtractionRefundsOnlyConfirmedAndRecoveryFragments() {
        ItemStack confirmed = named("second", 2);
        ItemStack recovery = new ItemStack(Items.DIAMOND);
        reserve(5, StorageOperationResult.indeterminateExtraction(5,
                List.of(confirmed), List.of(recovery), StorageDiagnosticCode.BACKEND_EXCEPTION));
        assertFalse(ledger.commitToEndpoint(null, player));
        assertStacks(List.of(confirmed, recovery), refunds);
    }

    @Test
    void laterPartialFailureRollsBackEarlierEntriesWithoutMergingVariants() {
        ItemStack first = named("first", 2);
        ItemStack second = named("second", 1);
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(first)),
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(second)));
        assertFalse(ledger.commitToEndpoint(null, player));
        assertStacks(List.of(first, second), refunds);
    }

    @Test
    void recoveredRefundsRetainOnlyActualVariantQuantitiesAcrossRepeatedCleanup() {
        reserve(5, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 5,
                List.of(named("first", 2), named("second", 3))));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.retainCommittedRefunds(List.of(named("second", 2), named("unknown", 5)));
        ledger.retainCommittedRefunds(List.of(named("second", 3), named("first", 2)));
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("second", 2)), refunds);
    }

    @Test
    void releasingOneVariantDoesNotReleaseOtherVariantsInTheSameEntry() {
        reserve(5, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 5,
                List.of(named("first", 2), named("second", 3))));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.releaseCommittedEntries(List.of(named("second", 2)));
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 2), named("second", 1)), refunds);
    }

    @Test
    void tokenSettlementDoesNotRefundAnotherOperationsFragments() {
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        var firstToken = ledger.tokenSince(0);
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        var secondToken = ledger.tokenSince(1);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2,
                        List.of(named("first", 1), named("second", 1))),
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2,
                        List.of(named("third", 2))));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.settleCommitted(secondToken);
        ledger.refundCommittedToEndpoint(firstToken, null, player);
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 1)), refunds);
    }

    private void reserve(int count, StorageOperationResult result) {
        assertEquals(count, ledger.reserveFromEndpoint(ingredient, count, endpoint, player).getCount());
        when(session.extractMatching(player, ingredient, count, false)).thenReturn(result);
    }

    @Test
    void precheckFiltersUnionOfTypesWithoutWeakeningStrictOrPartialNbt() {
        Ingredient strict = net.minecraftforge.common.crafting.StrictNBTIngredient.of(named("first", 1));
        Ingredient partial = net.minecraftforge.common.crafting.PartialNBTIngredient.of(Items.IRON_INGOT,
                named("second", 1).getTag());
        Ingredient gold = Ingredient.of(Items.GOLD_INGOT);
        assertEquals(1, ledger.reserveFromEndpoint(strict, 1, endpoint, player).getCount());
        assertEquals(1, ledger.reserveFromEndpoint(partial, 1, endpoint, player).getCount());
        assertEquals(1, ledger.reserveFromEndpoint(gold, 1, endpoint, player).getCount());
        when(session.extractMatching(player, strict, 1, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, List.of(named("first", 1))));
        when(session.extractMatching(player, partial, 1, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, List.of(named("second", 1))));
        when(session.extractMatching(player, gold, 1, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, List.of(new ItemStack(Items.GOLD_INGOT))));
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session).snapshotItems(player, java.util.Set.of(Items.IRON_INGOT, Items.GOLD_INGOT));
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 1), new ItemStack(Items.GOLD_INGOT)), refunds);
    }

    @Test
    void customPredicateForcesFullPrecheckEvenWhenItsDisplayItemIsDifferent() {
        Ingredient custom = new Ingredient(java.util.stream.Stream.of(
                new Ingredient.ItemValue(new ItemStack(Items.DIAMOND)))) {
            @Override public boolean test(ItemStack stack) { return stack.is(Items.GOLD_INGOT); }
        };
        assertEquals(2, ledger.reserveFromEndpoint(custom, 2, endpoint, player).getCount());
        when(session.extractMatching(player, custom, 2, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2,
                        List.of(new ItemStack(Items.GOLD_INGOT, 2))));
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session, times(2)).snapshotItems(player);
        verify(session, never()).snapshotItems(eq(player), anySet());
    }

    @Test
    void precheckRejectsChangedNbtBeforeAnyPhysicalExtraction() {
        Ingredient strict = net.minecraftforge.common.crafting.StrictNBTIngredient.of(named("first", 1));
        assertEquals(1, ledger.reserveFromEndpoint(strict, 1, endpoint, player).getCount());
        when(session.snapshotItems(player, java.util.Set.of(Items.IRON_INGOT))).thenReturn(
                StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(stored(named("second", 20))))));
        assertFalse(ledger.commitToEndpoint(null, player));
        verify(session, never()).extractMatching(any(), any(), anyLong(), anyBoolean());
    }

    @Test
    void cancelledCatalystReservationDoesNotConsumeItems() {
        Ingredient catalyst = net.minecraftforge.common.crafting.StrictNBTIngredient.of(named("first", 1));
        assertEquals(1, ledger.reserveFromEndpoint(catalyst, 1, endpoint, player).getCount());
        ledger.cancelLastReservation();
        assertEquals(1, ledger.reserveFromEndpoint(catalyst, 1, endpoint, player).getCount());
        ledger.cancelLastReservation();
        reserve(2, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(named("second", 2))));
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session, never()).extractMatching(player, catalyst, 1, false);
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("second", 2)), refunds);
    }

    @Test
    void changedResonanceCatalystIsCheckedAfterNetworkPrecheck() {
        ItemStack catalystStack = new ItemStack(Items.STONE_SWORD);
        catalystStack.getOrCreateTag().putString("owner", "first");
        Ingredient catalyst = net.minecraftforge.common.crafting.StrictNBTIngredient.of(catalystStack);
        var view = mock(com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView.class);
        when(view.backendId()).thenReturn("test");
        when(view.storedStacks()).thenReturn(List.of(
                new com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView.StoredStack(0, catalystStack)));
        when(view.extractExactView(anyInt(), any(), anyInt(), eq(true))).thenReturn(ItemStack.EMPTY);
        try (var sources = mockStatic(ResonanceCraftingSource.class)) {
            sources.when(() -> ResonanceCraftingSource.viewsFor(endpoint, player)).thenReturn(List.of(view));
            ledger.preferResonanceFor(catalyst);
            assertEquals(1, ledger.reserveFromEndpoint(catalyst, 1, endpoint, player).getCount());
            assertEquals(1, ledger.reserveFromEndpoint(ingredient, 1, endpoint, player).getCount());
            assertFalse(ledger.commitToEndpoint(null, player));
            verify(view).extractExactView(eq(0), any(), eq(1), eq(true));
            verify(view, never()).extractExactView(anyInt(), any(), anyInt(), eq(false));
            verify(session, never()).extractMatching(any(), any(), anyLong(), anyBoolean());
        }
    }

    @Test
    void rollbackExceptionDoesNotRepeatEarlierRefundsOrSkipLaterFragments() {
        reserve(5, StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, 5,
                StorageOperationStatus.INVALID_RESPONSE,
                List.of(named("first", 1), named("second", 2), named("third", 2)), List.of(),
                StorageDiagnosticCode.BACKEND_EXCEPTION));
        doAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            refunds.add(stack.copy());
            if (stack.getTag().getString("variant").equals("second")) throw new IllegalStateException("after insert");
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, stack, ItemStack.EMPTY);
        }).when(session).insert(eq(player), any(ItemStack.class), eq(false));
        assertFalse(ledger.commitToEndpoint(null, player));
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 2), named("third", 2)), refunds);
    }

    @Test
    void committedRefundExceptionDoesNotRetryOrSkipOtherFragments() {
        reserve(3, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 3,
                List.of(named("first", 1), named("second", 2))));
        assertTrue(ledger.commitToEndpoint(null, player));
        doAnswer(call -> {
            ItemStack stack = call.getArgument(1);
            refunds.add(stack.copy());
            throw new IllegalStateException("after insert");
        }).when(session).insert(eq(player), any(ItemStack.class), eq(false));
        ledger.refundCommittedToEndpoint(null, player);
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 2)), refunds);
    }

    @Test
    void releasingLatestMatchingFragmentsPreservesEarlierTokenOwnership() {
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        var firstToken = ledger.tokenSince(0);
        ledger.reserveFromEndpoint(ingredient, 3, endpoint, player);
        var secondToken = ledger.tokenSince(1);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(named("same", 2))));
        when(session.extractMatching(player, ingredient, 3, false)).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 3, List.of(named("same", 3))));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.releaseCommittedEntries(List.of(named("same", 2)));
        ledger.refundCommittedToEndpoint(secondToken, null, player);
        assertStacks(List.of(named("same", 1)), refunds);
        ledger.refundCommittedToEndpoint(firstToken, null, player);
        assertStacks(List.of(named("same", 1), named("same", 2)), refunds);
    }

    private StoredItem stored(ItemStack stack) {
        return new StoredItem(StorageItemKey.fromItemStack(backend, stack), stack.getCount());
    }

    private static ItemStack named(String variant, int count) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
        stack.getOrCreateTag().putString("variant", variant);
        return stack;
    }

    private static void assertStacks(List<ItemStack> expected, List<ItemStack> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertTrue(ItemStack.isSameItemSameTags(expected.get(i), actual.get(i)), "fragment " + i);
            assertEquals(expected.get(i).getCount(), actual.get(i).getCount());
        }
    }
}
