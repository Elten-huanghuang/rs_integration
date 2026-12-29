package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.IItemHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExtractionLedgerEndpointTest extends BootstrapTest {
    private final StorageBackendId backend = new StorageBackendId("test");
    private final List<ItemStack> refunds = new ArrayList<>();
    private final Ingredient ingredient = Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT);
    private StorageSession session;
    private CraftStorageEndpoint endpoint;
    private ServerPlayer player;
    private ExtractionLedger ledger;

    @BeforeEach void setUp() {
        player = mock(ServerPlayer.class);
        RsiTestKit.setField(player, "server", mock(MinecraftServer.class));
        session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, "ledger-test"));
        snap(named("first", 20), named("second", 20), new ItemStack(Items.GOLD_INGOT, 20));
        doAnswer(c -> { ItemStack s = c.getArgument(1); refunds.add(s.copy()); return StorageOperationResult.inserted(StorageOperationMode.PERFORM, s, ItemStack.EMPTY); })
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        endpoint = () -> session; ledger = ExtractionLedger.external();
    }

    private void snap(ItemStack... stacks) {
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, Arrays.stream(stacks).map(this::stored).toList())));
    }
    private Inventory inv(ItemStack... stacks) {
        Inventory i = new Inventory(player);
        for (int s = 0; s < stacks.length; s++) i.setItem(s, stacks[s]);
        when(player.getInventory()).thenReturn(i); return i;
    }
    private static StorageOperationResult okExtract(int n, ItemStack... s) { return StorageOperationResult.extracted(StorageOperationMode.PERFORM, n, List.of(s)); }
    private void reserve(int n, StorageOperationResult r) { assertEquals(n, ledger.reserveFromEndpoint(ingredient, n, endpoint, player).getCount()); when(session.extractMatching(player, ingredient, n, false)).thenReturn(r); }
    private StoredItem stored(ItemStack s) { return new StoredItem(StorageItemKey.fromItemStack(backend, s), s.getCount()); }
    private static ItemStack named(String v, int n) { ItemStack s = new ItemStack(Items.IRON_INGOT, n); s.getOrCreateTag().putString("variant", v); return s; }
    private static void assertStacks(List<ItemStack> exp, List<ItemStack> act) {
        assertEquals(exp.size(), act.size());
        for (int i = 0; i < exp.size(); i++) { assertTrue(ItemStack.isSameItemSameTags(exp.get(i), act.get(i)), "fragment " + i); assertEquals(exp.get(i).getCount(), act.get(i).getCount()); }
    }
    private ItemStack commitFluid250() {
        ItemStack fluid = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        Ingredient ing = Ingredient.of(fluid.copyWithCount(1));
        snap(fluid); assertEquals(250, ledger.reserveFromEndpoint(ing, 250, endpoint, player).getCount());
        when(session.extractMatching(player, ing, 250, false)).thenReturn(okExtract(250, fluid));
        assertTrue(ledger.commitToEndpoint(null, player)); return fluid;
    }

    @Test void bulkPartialSettlementAndQueuedRefundKeepInFlightMaterialOwned() {
        int req = 50_000_000; inv(); snap(new ItemStack(Items.STONE, req));
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq((long) req), eq(false))).thenReturn(okExtract(req, new ItemStack(Items.STONE, req)));
        assertEquals(req, ledger.reserveExactAcrossNetworkAndInventory(new ItemStack(Items.STONE), req, endpoint, player).getCount());
        assertTrue(ledger.commitToEndpoint(endpoint, player));
        ledger.releaseCommittedEntries(List.of(new ItemStack(Items.STONE, 20_000_000)));
        ledger.refundCommittedMaterials(List.of(new ItemStack(Items.STONE, 20_000_000)), endpoint, player);
        assertTrue(ledger.isCommitted()); assertEquals(20_000_000, refunds.stream().mapToLong(ItemStack::getCount).sum());
        ledger.retainCommittedRefunds(List.of(new ItemStack(Items.STONE, 3_000_000)));
        ledger.refundCommittedToEndpoint(endpoint, player); ledger.refundCommittedToEndpoint(endpoint, player);
        assertEquals(23_000_000, refunds.stream().mapToLong(ItemStack::getCount).sum());
    }

    @Test void mixedNbtReservationNeverUsesAnUntaggedStrictAlternative() {
        ItemStack tagged = new ItemStack(Items.DIAMOND); tagged.getOrCreateTag().putInt("level", 1);
        ItemStack plain = new ItemStack(Items.DIAMOND), ord = new ItemStack(Items.EMERALD); ord.getOrCreateTag().putInt("arbitrary", 2);
        Ingredient mixed = CompoundIngredient.of(StrictNBTIngredient.of(tagged), Ingredient.of(Items.EMERALD));
        snap(plain); assertTrue(ledger.reserveFromEndpoint(mixed, 1, endpoint, player).isEmpty());
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
        for (ItemStack acc : List.of(tagged, ord)) {
            var il = ExtractionLedger.external(); snap(plain, acc);
            when(session.extractMatching(player, mixed, 1, false)).thenReturn(okExtract(1, acc));
            assertTrue(ItemStack.isSameItemSameTags(acc, il.reserveFromEndpoint(mixed, 1, endpoint, player)));
            assertTrue(il.commitToEndpoint(endpoint, player));
            assertEquals(List.of(MaterialKey.of(acc)), il.committedFragments().stream().map(MaterialKey::of).toList());
        }
    }

    @Test void fluidBackendCannotReserveTheSameStoredBucketTwice() {
        when(session.capabilities()).thenReturn(Set.of(StorageCapability.FLUID_STORAGE)); snap(new ItemStack(Items.WATER_BUCKET));
        Ingredient b = Ingredient.of(Items.WATER_BUCKET);
        assertEquals(1, ledger.reserveFromEndpoint(b, 1, endpoint, player).getCount());
        assertTrue(ledger.reserveFromEndpoint(b, 1, endpoint, player).isEmpty());
        verify(session, never()).extractContainerFluid(any(), any(), any(), anyLong(), anyBoolean());
    }

    @Test void selectedEndpointMayFallBackToPlayerInventory() {
        inv(new ItemStack(Items.IRON_INGOT, 2)); snap();
        assertEquals(2, ledger.reserve(Ingredient.of(Items.IRON_INGOT), 2, endpoint, player, null, null).getCount());
        assertTrue(ledger.describeEntries().get(0).contains("source=inventory"));
        assertEquals(ExtractionLedger.State.RESERVING, ledger.state());
    }

    @Test void taglessPlanningTemplateReservesAndExtractsEmptyTagFromMainInventory() {
        ItemStack variant = new ItemStack(Items.NETHER_STAR); variant.getOrCreateTag().putInt("state", 1);
        ItemStack emptyTag = new ItemStack(Items.NETHER_STAR); emptyTag.setTag(new CompoundTag());
        Inventory i = inv(variant, emptyTag);
        ItemStack tpl = MaterialKey.of(emptyTag).toStack(1); assertNull(tpl.getTag());
        assertEquals(1, ledger.countAvailableExactForBatch(tpl, player));
        assertEquals(1, ledger.reserveExactAcrossNetworkAndInventory(tpl, 1, null, player).getCount());
        assertTrue(ledger.reserveExactAcrossNetworkAndInventory(emptyTag, 1, null, player).isEmpty());
        try (var pu = mockStatic(PlayerUtils.class)) { assertTrue(ledger.commitToEndpoint(null, player)); }
        assertSame(variant, i.getItem(0)); assertEquals(1, variant.getCount()); assertTrue(i.getItem(1).isEmpty());
        assertEquals(new CompoundTag(), ledger.committedFragments().get(0).getTag());
    }

    @Test void logicalInitialPoolWithDefaultNbtStillExtractsTheExactTool() {
        ItemStack worn = new ItemStack(Items.IRON_PICKAXE); worn.setDamageValue(100); Inventory i = inv(worn);
        MaterialKey pk = new MaterialKey(Items.IRON_PICKAXE, null); assertNotEquals(pk, MaterialKey.of(pk.toStack(1)));
        var src = new MaterialSource.InitialPool(pk); var broker = new MaterialBroker(); broker.publish(src, pk, 1);
        broker.visitMonitorMaterials((k, h, p) -> { assertEquals(pk, k); assertEquals(0, h); assertEquals(1, p); });
        ItemStack tpl = broker.checkout(broker.reserve(new NodeId(0), List.of(new MaterialBroker.Request(src, pk, 1)))).initialStacks().get(0);
        assertTrue(ledger.reserveExactAcrossNetworkAndInventory(tpl, 1, null, player).isEmpty());
        i.setItem(1, new ItemStack(Items.IRON_PICKAXE));
        assertFalse(ledger.reserveExactAcrossNetworkAndInventory(tpl, 1, null, player).isEmpty());
        try (var pu = mockStatic(PlayerUtils.class)) { assertTrue(ledger.commitToEndpoint(null, player)); }
        assertTrue(i.getItem(1).isEmpty()); assertSame(worn, i.getItem(0)); assertEquals(100, worn.getDamageValue());
    }

    @Test void batchInspectionUsesStoredAggregateAmountInsteadOfDisplayCount() {
        inv(); snap(new ItemStack(Items.IRON_INGOT, 41)); ledger.setStorageEndpoint(endpoint);
        assertEquals(41, ledger.countAvailableExactForBatch(new ItemStack(Items.IRON_INGOT), player));
    }

    @Test void selectedEndpointAndPlayerInventoryShareOneReservation() {
        inv(new ItemStack(Items.IRON_INGOT, 5)); snap(new ItemStack(Items.IRON_INGOT, 5));
        assertEquals(10, ledger.reserve(Ingredient.of(Items.IRON_INGOT), 10, endpoint, player, null, null).getCount());
        assertTrue(ledger.describeEntries().stream().anyMatch(e -> e.contains("source=network")));
        assertTrue(ledger.describeEntries().stream().anyMatch(e -> e.contains("source=inventory")));
    }

    @Test void ownedNetworkAcquisitionKeepsActualPartialReceiptAndRefundsOnlyOnce() {
        inv(); snap(new ItemStack(Items.STONE, 4));
        ledger.setStorageEndpoint(endpoint);
        List<ItemStack> ownedRefunds = new ArrayList<>();
        List<ItemStack> takenRequests = new ArrayList<>();
        ledger.setOwnedNetworkTransfers((actor, requested) -> {
            assertSame(player, actor);
            takenRequests.add(requested.copy());
            return okExtract(requested.getCount(), new ItemStack(Items.STONE, 2));
        }, stack -> ownedRefunds.add(stack.copy()));
        assertTrue(ledger.reservePlannedMaterial(new ItemStack(Items.STONE), 4, Map.of(), null, player));
        assertFalse(ledger.commitToEndpoint(endpoint, player));
        assertStacks(List.of(new ItemStack(Items.STONE, 4)), takenRequests);
        assertStacks(List.of(new ItemStack(Items.STONE, 2)), ownedRefunds);
        assertFalse(ledger.hasUncertainTransfers());
        ledger.refundCommittedToEndpoint(endpoint, player);
        assertEquals(1, ownedRefunds.size());
        assertTrue(refunds.isEmpty());
        verify(session, never()).extractExact(any(), any(), anyLong(), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
    }

    @Test void ownedNetworkAcquisitionNeverFallsBackToInventoryOrAnotherEndpoint() {
        Inventory carried = inv(new ItemStack(Items.STONE, 4)); snap();
        ledger.setStorageEndpoint(endpoint);
        ledger.setOwnedNetworkTransfers((actor, requested) -> fail("不能真实领取其他来源"),
                stack -> fail("不能退款从未领取的材料"));
        assertEquals(4, ledger.reserveExactAcrossNetworkAndInventory(new ItemStack(Items.STONE),
                4, endpoint, player).getCount());
        assertFalse(ledger.commitToEndpoint(endpoint, player));
        assertEquals(4, carried.getItem(0).getCount());
        verify(session, never()).extractExact(any(), any(), anyLong(), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));

        try (ExtractionLedger other = ExtractionLedger.external()) {
            other.setStorageEndpoint(endpoint);
            other.setOwnedNetworkTransfers((actor, requested) -> fail("不能切换原网"),
                    stack -> fail("不能退款从未领取的材料"));
            CraftStorageEndpoint changedEndpoint = () -> session;
            snap(new ItemStack(Items.STONE, 4));
            assertEquals(4, other.reserveExactAcrossNetworkAndInventory(new ItemStack(Items.STONE),
                    4, changedEndpoint, player).getCount());
            assertFalse(other.commitToEndpoint(changedEndpoint, player));
        }
        assertTrue(refunds.isEmpty());
        assertEquals(4, carried.getItem(0).getCount());
    }

    @Test void exactTaglessReservationCommitsThroughExactExtraction() {
        int req = Integer.MAX_VALUE - 1; inv(); snap(new ItemStack(Items.STONE, req));
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq((long) req), eq(false))).thenReturn(okExtract(req, new ItemStack(Items.STONE, req)));
        assertEquals(req, ledger.reserveExactAcrossNetworkAndInventory(new ItemStack(Items.STONE), req, endpoint, player).getCount());
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session).extractExact(eq(player), any(StorageItemKey.class), eq((long) req), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
    }

    @Test void aBoundSlotNeverFallsBackToIngredientMatchingWhenExactStockDisappears() {
        inv(); when(session.extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false))).thenReturn(okExtract(4));
        assertEquals(4, ledger.reserveBoundSlotInput(named("first", 4), 4, endpoint, player).getCount());
        assertFalse(ledger.commitToEndpoint(endpoint, player));
        verify(session).extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false)); assertTrue(refunds.isEmpty());
    }

    @Test void aBoundSlotReturnsTheActualFragmentIfTheBackendExtractsTheWrongNbt() {
        inv(); ItemStack wrong = named("second", 4);
        when(session.extractExact(eq(player), any(StorageItemKey.class), eq(4L), eq(false))).thenReturn(okExtract(4, wrong));
        assertEquals(4, ledger.reserveBoundSlotInput(named("first", 4), 4, endpoint, player).getCount());
        assertFalse(ledger.commitToEndpoint(endpoint, player)); ledger.rollback(player); assertStacks(List.of(wrong), refunds);
    }

    @Test void unreadableBackpackTypeIsSkippedAfterFirstFailure() {
        IItemHandler broken = mock(IItemHandler.class);
        when(broken.getStackInSlot(anyInt())).thenThrow(new ClassCastException("Long cannot be cast to Integer"));
        assertTrue(ledger.readBackpackSlot(broken, 0).isEmpty()); assertTrue(ledger.readBackpackSlot(broken, 1).isEmpty());
        verify(broken, times(1)).getStackInSlot(anyInt());
    }

    @Test void failedInventoryTopUpRollsBackTheEndpointReservation() {
        inv(new ItemStack(Items.IRON_INGOT, 4)); snap(new ItemStack(Items.IRON_INGOT, 5));
        assertTrue(ledger.reserve(Ingredient.of(Items.IRON_INGOT), 10, endpoint, player, null, null).isEmpty());
        assertTrue(ledger.describeEntries().isEmpty());
    }

    @Test void filledBucketsAreRecheckedBeforeAnyExtraction() {
        snap(new ItemStack(Items.WATER_BUCKET));
        assertEquals(1, ledger.reserveFromEndpoint(Ingredient.of(Items.WATER_BUCKET), 1, endpoint, player).getCount());
        snap(); assertFalse(ledger.commitToEndpoint(null, player));
        verify(session, never()).extractMatching(any(), any(), anyLong(), eq(false));
    }

    @Test void committedRefundPreservesEveryItemAndNbtFragmentAndIsIdempotent() {
        var act = List.of(named("first", 2), named("second", 1), new ItemStack(Items.GOLD_INGOT, 2));
        reserve(5, StorageOperationResult.extracted(StorageOperationMode.PERFORM, 5, act));
        assertTrue(ledger.commitToEndpoint(null, player));
        ledger.refundCommittedToEndpoint(null, player); ledger.refundCommittedToEndpoint(null, player);
        assertStacks(act, refunds);
    }

    @Test void offlineNetworkRefundUsesTheOriginalEndpointAndCommitIdentity() {
        reserve(3, okExtract(3, named("first", 3))); assertTrue(ledger.commitToEndpoint(null, player));
        ledger.refundCommittedToEndpoint(null, null); ledger.refundCommittedToEndpoint(null, null);
        assertStacks(List.of(named("first", 3)), refunds);
        verify(session, times(1)).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test void offlinePartialNetworkRefundPersistsOnlyTheUnstoredRemainder() {
        UUID owner = UUID.randomUUID(); when(player.getUUID()).thenReturn(owner);
        reserve(3, okExtract(3, named("first", 3))); assertTrue(ledger.commitToEndpoint(null, player));
        doReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, named("first", 3), named("first", 1)))
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        var rec = mock(CraftItemRecovery.class);
        try (var d = mockStatic(CraftItemRecovery.class)) {
            d.when(() -> CraftItemRecovery.get(player.server)).thenReturn(rec);
            ledger.refundCommittedToEndpoint(null, null); ledger.refundCommittedToEndpoint(null, null);
        }
        verify(rec).retain(eq(owner), argThat(s -> ItemStack.isSameItemSameTags(s, named("first", 1)) && s.getCount() == 1));
        verify(session, times(1)).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test void offlineEndpointAccessDenialKeepsItemsInOwnerRecovery() {
        UUID owner = UUID.randomUUID(); when(player.getUUID()).thenReturn(owner);
        reserve(2, okExtract(2, named("first", 2))); assertTrue(ledger.commitToEndpoint(null, player));
        doReturn(StorageOperationResult.failedInsert(StorageOperationMode.PERFORM, named("first", 2), StorageOperationStatus.DENIED))
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        var rec = mock(CraftItemRecovery.class);
        try (var d = mockStatic(CraftItemRecovery.class)) { d.when(() -> CraftItemRecovery.get(player.server)).thenReturn(rec); ledger.refundCommittedToEndpoint(null, null); }
        verify(rec).retain(eq(owner), argThat(s -> s.getCount() == 2));
        verify(session).insert(eq(player), any(ItemStack.class), eq(false));
    }

    @Test void partialFluidRefundKeepsOnlyTheUnstoredAmountInRecovery() {
        when(player.getUUID()).thenReturn(UUID.randomUUID()); ItemStack fluid = commitFluid250();
        doReturn(StorageOperationResult.inserted(StorageOperationMode.PERFORM, fluid, fluid.copyWithCount(100)))
                .when(session).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
        var rec = mock(FluidRecoveryStore.class);
        try (var d = mockStatic(FluidRecoveryStore.class)) {
            d.when(() -> FluidRecoveryStore.get(player.server)).thenReturn(rec);
            ledger.refundCommittedToEndpoint(null, player); ledger.refundCommittedToEndpoint(null, player);
        }
        var cap = ArgumentCaptor.forClass(CompoundTag.class);
        verify(rec).retainRaw(eq(player.getUUID()), cap.capture(), isNull()); assertEquals(100, cap.getValue().getInt("Amount"));
        verify(session, times(1)).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
    }

    @Test void offlineFluidRefundUsesTheOriginalOwnerInsteadOfDroppingAToken() {
        UUID owner = UUID.randomUUID(); when(player.getUUID()).thenReturn(owner); commitFluid250();
        var rec = mock(FluidRecoveryStore.class);
        try (var d = mockStatic(FluidRecoveryStore.class)) { d.when(() -> FluidRecoveryStore.get(player.server)).thenReturn(rec); ledger.refundCommittedToEndpoint(null, null); }
        var cap = ArgumentCaptor.forClass(CompoundTag.class);
        verify(rec).retainRaw(eq(owner), cap.capture(), isNull()); assertEquals(250, cap.getValue().getInt("Amount"));
        verify(session, never()).insert(eq(player), argThat(FluidTokenItem::isToken), eq(false));
    }

    @Test void offlineInventoryRefundIsPersistedForTheOriginalOwner() {
        UUID owner = UUID.randomUUID(); when(player.getUUID()).thenReturn(owner); inv(new ItemStack(Items.IRON_INGOT, 3));
        assertEquals(3, ledger.reserveFromInventory(Ingredient.of(Items.IRON_INGOT), 3, player).getCount());
        try (var pu = mockStatic(PlayerUtils.class)) {
            pu.when(() -> PlayerUtils.broadcastInventoryChanges(player)).thenAnswer(i -> null);
            assertTrue(ledger.commitToEndpoint(null, player));
        }
        var rec = mock(CraftItemRecovery.class);
        try (var d = mockStatic(CraftItemRecovery.class)) { d.when(() -> CraftItemRecovery.get(player.server)).thenReturn(rec); ledger.refundCommittedToEndpoint(null, null); }
        verify(rec).retain(eq(owner), argThat(s -> s.is(Items.IRON_INGOT) && s.getCount() == 3));
    }

    @Test void fullCountFailureStillRollsBackIncludingRecoveryItems() {
        var act = List.of(named("first", 2), named("second", 3)); ItemStack rec = new ItemStack(Items.DIAMOND);
        reserve(5, StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, 5, StorageOperationStatus.INVALID_RESPONSE, act, List.of(rec), StorageDiagnosticCode.BACKEND_EXCEPTION));
        assertFalse(ledger.commitToEndpoint(null, player)); assertEquals(ExtractionLedger.State.ROLLED_BACK, ledger.state());
        assertStacks(List.of(act.get(0), act.get(1), rec), refunds);
    }

    @Test void indeterminateExtractionRefundsOnlyConfirmedAndRecoveryFragments() {
        ItemStack conf = named("second", 2), rec = new ItemStack(Items.DIAMOND);
        reserve(5, StorageOperationResult.indeterminateExtraction(5, List.of(conf), List.of(rec), StorageDiagnosticCode.BACKEND_EXCEPTION));
        assertFalse(ledger.commitToEndpoint(null, player)); assertStacks(List.of(conf, rec), refunds);
    }

    @Test void laterPartialFailureRollsBackEarlierEntriesWithoutMergingVariants() {
        ItemStack f = named("first", 2), s = named("second", 1);
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player); ledger.reserveFromEndpoint(ingredient, 2, endpoint, player);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(okExtract(2, f), okExtract(2, s));
        assertFalse(ledger.commitToEndpoint(null, player)); assertStacks(List.of(f, s), refunds);
    }

    @Test void recoveredRefundsRetainOnlyActualVariantQuantitiesAcrossRepeatedCleanup() {
        reserve(5, okExtract(5, named("first", 2), named("second", 3))); assertTrue(ledger.commitToEndpoint(null, player));
        ledger.retainCommittedRefunds(List.of(named("second", 2), named("unknown", 5)));
        ledger.retainCommittedRefunds(List.of(named("second", 3), named("first", 2)));
        ledger.refundCommittedToEndpoint(null, player); assertStacks(List.of(named("second", 2)), refunds);
    }

    @Test void releasingOneVariantDoesNotReleaseOtherVariantsInTheSameEntry() {
        reserve(5, okExtract(5, named("first", 2), named("second", 3))); assertTrue(ledger.commitToEndpoint(null, player));
        ledger.releaseCommittedEntries(List.of(named("second", 2))); ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 2), named("second", 1)), refunds);
    }

    @Test void tokenSettlementDoesNotRefundAnotherOperationsFragments() {
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player); var t1 = ledger.tokenSince(0);
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player); var t2 = ledger.tokenSince(1);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(okExtract(2, named("first", 1), named("second", 1)), okExtract(2, named("third", 2)));
        assertTrue(ledger.commitToEndpoint(null, player)); ledger.settleCommitted(t2);
        ledger.refundCommittedToEndpoint(t1, null, player); ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 1)), refunds);
    }

    @Test void precheckFiltersUnionOfTypesWithoutWeakeningStrictOrPartialNbt() {
        Ingredient strict = StrictNBTIngredient.of(named("first", 1)), partial = PartialNBTIngredient.of(Items.IRON_INGOT, named("second", 1).getTag()), gold = Ingredient.of(Items.GOLD_INGOT);
        assertEquals(1, ledger.reserveFromEndpoint(strict, 1, endpoint, player).getCount());
        assertEquals(1, ledger.reserveFromEndpoint(partial, 1, endpoint, player).getCount());
        assertEquals(1, ledger.reserveFromEndpoint(gold, 1, endpoint, player).getCount());
        when(session.extractMatching(player, strict, 1, false)).thenReturn(okExtract(1, named("first", 1)));
        when(session.extractMatching(player, partial, 1, false)).thenReturn(okExtract(1, named("second", 1)));
        when(session.extractMatching(player, gold, 1, false)).thenReturn(okExtract(1, new ItemStack(Items.GOLD_INGOT)));
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session).snapshotItems(player, Set.of(Items.IRON_INGOT, Items.GOLD_INGOT));
        ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 1), new ItemStack(Items.GOLD_INGOT)), refunds);
    }

    @Test void customPredicateForcesFullPrecheckEvenWhenItsDisplayItemIsDifferent() {
        Ingredient custom = new Ingredient(Stream.of(new Ingredient.ItemValue(new ItemStack(Items.DIAMOND)))) {
            @Override public boolean test(ItemStack s) { return s.is(Items.GOLD_INGOT); }
        };
        assertEquals(2, ledger.reserveFromEndpoint(custom, 2, endpoint, player).getCount());
        when(session.extractMatching(player, custom, 2, false)).thenReturn(okExtract(2, new ItemStack(Items.GOLD_INGOT, 2)));
        assertTrue(ledger.commitToEndpoint(null, player));
        verify(session, times(2)).snapshotItems(player); verify(session, never()).snapshotItems(eq(player), anySet());
    }

    @Test void precheckRejectsChangedNbtBeforeAnyPhysicalExtraction() {
        Ingredient strict = StrictNBTIngredient.of(named("first", 1));
        assertEquals(1, ledger.reserveFromEndpoint(strict, 1, endpoint, player).getCount());
        when(session.snapshotItems(player, Set.of(Items.IRON_INGOT))).thenReturn(StorageSnapshotResult.success(new StorageSnapshot(backend, List.of(stored(named("second", 20))))));
        assertFalse(ledger.commitToEndpoint(null, player)); verify(session, never()).extractMatching(any(), any(), anyLong(), anyBoolean());
    }

    @Test void cancelledCatalystReservationDoesNotConsumeItems() {
        Ingredient cat = StrictNBTIngredient.of(named("first", 1));
        assertEquals(1, ledger.reserveFromEndpoint(cat, 1, endpoint, player).getCount()); ledger.cancelLastReservation();
        assertEquals(1, ledger.reserveFromEndpoint(cat, 1, endpoint, player).getCount()); ledger.cancelLastReservation();
        reserve(2, okExtract(2, named("second", 2))); assertTrue(ledger.commitToEndpoint(null, player));
        verify(session, never()).extractMatching(player, cat, 1, false);
        ledger.refundCommittedToEndpoint(null, player); assertStacks(List.of(named("second", 2)), refunds);
    }

    @Test void changedResonanceCatalystIsCheckedAfterNetworkPrecheck() {
        ItemStack cs = new ItemStack(Items.STONE_SWORD); cs.getOrCreateTag().putString("owner", "first");
        Ingredient cat = StrictNBTIngredient.of(cs); var view = mock(ResonanceStorageView.class);
        when(view.backendId()).thenReturn("test"); when(view.storedStacks()).thenReturn(List.of(new ResonanceStorageView.StoredStack(0, cs)));
        when(view.extractExactView(anyInt(), any(), anyInt(), eq(true))).thenReturn(ItemStack.EMPTY);
        try (var src = mockStatic(ResonanceCraftingSource.class)) {
            src.when(() -> ResonanceCraftingSource.viewsFor(endpoint, player)).thenReturn(List.of(view));
            ledger.preferResonanceFor(cat);
            assertEquals(1, ledger.reserveFromEndpoint(cat, 1, endpoint, player).getCount());
            assertEquals(1, ledger.reserveFromEndpoint(ingredient, 1, endpoint, player).getCount());
            assertFalse(ledger.commitToEndpoint(null, player));
            verify(view).extractExactView(eq(0), any(), eq(1), eq(true));
            verify(view, never()).extractExactView(anyInt(), any(), anyInt(), eq(false));
            verify(session, never()).extractMatching(any(), any(), anyLong(), anyBoolean());
        }
    }

    @Test void rollbackExceptionDoesNotRepeatEarlierRefundsOrSkipLaterFragments() {
        reserve(5, StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, 5, StorageOperationStatus.INVALID_RESPONSE,
                List.of(named("first", 1), named("second", 2), named("third", 2)), List.of(), StorageDiagnosticCode.BACKEND_EXCEPTION));
        doAnswer(c -> {
            ItemStack s = c.getArgument(1); refunds.add(s.copy());
            if ("second".equals(s.getTag().getString("variant"))) throw new IllegalStateException("after insert");
            return StorageOperationResult.inserted(StorageOperationMode.PERFORM, s, ItemStack.EMPTY);
        }).when(session).insert(eq(player), any(ItemStack.class), eq(false));
        assertFalse(ledger.commitToEndpoint(null, player)); ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 2), named("third", 2)), refunds);
    }

    @Test void committedRefundExceptionDoesNotRetryOrSkipOtherFragments() {
        reserve(3, okExtract(3, named("first", 1), named("second", 2))); assertTrue(ledger.commitToEndpoint(null, player));
        doAnswer(c -> { ItemStack s = c.getArgument(1); refunds.add(s.copy()); throw new IllegalStateException("after insert"); })
                .when(session).insert(eq(player), any(ItemStack.class), eq(false));
        ledger.refundCommittedToEndpoint(null, player); ledger.refundCommittedToEndpoint(null, player);
        assertStacks(List.of(named("first", 1), named("second", 2)), refunds);
    }

    @Test void releasingLatestMatchingFragmentsPreservesEarlierTokenOwnership() {
        ledger.reserveFromEndpoint(ingredient, 2, endpoint, player); var t1 = ledger.tokenSince(0);
        ledger.reserveFromEndpoint(ingredient, 3, endpoint, player); var t2 = ledger.tokenSince(1);
        when(session.extractMatching(player, ingredient, 2, false)).thenReturn(okExtract(2, named("same", 2)));
        when(session.extractMatching(player, ingredient, 3, false)).thenReturn(okExtract(3, named("same", 3)));
        assertTrue(ledger.commitToEndpoint(null, player)); ledger.releaseCommittedEntries(List.of(named("same", 2)));
        ledger.refundCommittedToEndpoint(t2, null, player); assertStacks(List.of(named("same", 1)), refunds);
        ledger.refundCommittedToEndpoint(t1, null, player); assertStacks(List.of(named("same", 1), named("same", 2)), refunds);
    }
}
