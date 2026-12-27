package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageIdentityChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskAmountResolver;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.RegistryObject;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageRsConsolidatedTest {
    private static INetwork rsNet(IStackList<ItemStack> items) {
        INetwork net = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(net.canRun()).thenReturn(true);
        when(net.getItemStorageCache().getList()).thenReturn(items);
        return net;
    }

    @Nested class ConnectionRebuildScopeTest {
        @Test void separatesItemFluidNetworksAndConsecutiveRebuilds() {
            Object i = new Object(), f = new Object();
            ConnectionRebuildScope.execute(i, f, () -> {
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(i));
                ConnectionRebuildScope.record(i, true); assertTrue(ConnectionRebuildScope.alreadyRebuilt(i));
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(f)); assertFalse(ConnectionRebuildScope.alreadyRebuilt(new Object()));
                ConnectionRebuildScope.record(f, true); assertTrue(ConnectionRebuildScope.alreadyRebuilt(f));
                ConnectionRebuildScope.record(i, false); assertFalse(ConnectionRebuildScope.alreadyRebuilt(i));
            });
            assertFalse(ConnectionRebuildScope.alreadyRebuilt(f));
            ConnectionRebuildScope.execute(i, f, () -> assertFalse(ConnectionRebuildScope.alreadyRebuilt(f)));
        }

        @Test void nestedRebuildInvalidatesOuterCompletionAndRestoresContext() {
            Object i = new Object(), f = new Object();
            ConnectionRebuildScope.execute(i, f, () -> {
                ConnectionRebuildScope.record(i, true);
                assertThrows(IllegalStateException.class, () -> ConnectionRebuildScope.execute(new Object(), new Object(), () -> {
                    assertFalse(ConnectionRebuildScope.alreadyRebuilt(i)); throw new IllegalStateException("nested fail");
                }));
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(i));
                ConnectionRebuildScope.record(i, true); assertTrue(ConnectionRebuildScope.alreadyRebuilt(i));
            });
            assertThrows(IllegalStateException.class, () -> ConnectionRebuildScope.execute(i, f, () -> { ConnectionRebuildScope.record(i, true); throw new IllegalStateException("fail"); }));
            assertFalse(ConnectionRebuildScope.alreadyRebuilt(i));
        }

        @Test void sessionsDoNotLeakToAnotherThread() throws InterruptedException {
            Object i = new Object();
            ConnectionRebuildScope.execute(i, new Object(), () -> {
                ConnectionRebuildScope.record(i, true); AtomicBoolean obs = new AtomicBoolean(true);
                Thread t = new Thread(() -> obs.set(ConnectionRebuildScope.alreadyRebuilt(i))); t.start();
                try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
                assertFalse(obs.get()); assertTrue(ConnectionRebuildScope.alreadyRebuilt(i));
            });
        }
    }

    @Nested class GridTransferPolicyTest {
        @Test void onlyExpandsFullSnapshotsAndNeverReducesExistingLimits() {
            String p = "com.refinedmods.refinedstorage.network.grid.";
            for (String n : List.of("GridItemUpdateMessage", "GridFluidUpdateMessage", "PortableGridItemUpdateMessage", "PortableGridFluidUpdateMessage")) {
                assertEquals(100, GridTransferPolicy.limit(p + n, 10, true, 100));
                assertEquals(10, GridTransferPolicy.limit(p + n, 10, false, 100));
                assertEquals(300, GridTransferPolicy.limit(p + n, 300, true, 100));
                assertEquals(2000, GridTransferPolicy.limit(p + n, 10, true, Integer.MAX_VALUE));
                assertEquals(10, GridTransferPolicy.limit(p + n, 10, true, -1));
            }
            assertEquals(10, GridTransferPolicy.limit(p + "GridItemExtractMessage", 10, true, 100));
            assertEquals(10, GridTransferPolicy.limit(p + "GridItemDeltaMessage", 10, true, 100));
        }
    }

    @Nested class NativeRefinedStorageFluidTest extends BootstrapTest {
        @Test void fluidSnapshotCombinesNativeIdentitiesWithExactDiskAmounts() {
            INetwork net = rsNet(new ItemStackList());
            FluidStack w = new FluidStack(Fluids.WATER, Integer.MAX_VALUE);
            FrozenKey wk = FrozenKey.fluid(w), lk = FrozenKey.fluid(new FluidStack(Fluids.LAVA, 1));
            when(net.getFluidStorageCache().getList().getStacks()).thenReturn(List.of(new StackListEntry<>(w)));
            try (var amts = mockStatic(UnifiedDiskAmountResolver.class, CALLS_REAL_METHODS)) {
                amts.when(() -> UnifiedDiskAmountResolver.snapshot(net, FrozenKey.Kind.FLUID)).thenReturn(Map.of(wk, 99_845_381_177_416L, lk, Long.MAX_VALUE));
                amts.when(() -> UnifiedDiskAmountResolver.exactAmount(net, wk)).thenReturn(99_845_381_177_416L);
                amts.when(() -> UnifiedDiskAmountResolver.exactAmount(net, lk)).thenReturn(Long.MAX_VALUE);
                var d = new NativeRefinedStorageDriver(net); var snap = d.snapshotFluids();
                assertEquals(2, snap.size()); assertEquals(wk, FrozenKey.queryFluid(snap.get(0)));
                assertEquals(99_845_381_177_416L, d.exactStoredFluidAmount(snap.get(0), snap.get(0).getAmount()));
                assertEquals(lk, FrozenKey.queryFluid(snap.get(1)));
                assertEquals(Long.MAX_VALUE, d.exactStoredFluidAmount(snap.get(1), snap.get(1).getAmount()));
                assertEquals(Integer.MAX_VALUE, w.getAmount());
            }
        }

        @Test void nativeWaterAppearsInFullAndNarrowSnapshotsAndExtractsAsFluid() {
            Item tok = InkFluidTestFixtures.tokenItem(); Object orig = RsiTestKit.getField(ModItems.ALCHEMIST_INK_FLUID, "value");
            RsiTestKit.setField(ModItems.ALCHEMIST_INK_FLUID, "value", tok);
            try {
                INetwork net = rsNet(new ItemStackList());
                when(net.getFluidStorageCache().getList().getStacks()).thenReturn(List.of(new StackListEntry<>(new FluidStack(Fluids.WATER, 2000)), new StackListEntry<>(new FluidStack(Fluids.LAVA, 500))));
                var d = new NativeRefinedStorageDriver(net);
                ItemStack req = FluidTokenItem.token(new FluidStack(Fluids.WATER, 1)); var ing = StrictNBTIngredient.of(req);
                for (Set<Item> types : List.of(Set.<Item>of(), Set.of(tok))) {
                    var m = RefinedStorageSnapshotMapper.map(d.snapshotItems(types.isEmpty() ? null : types)).snapshot().orElseThrow().match(ing);
                    assertTrue(m.successful()); assertEquals(1, m.items().size()); assertEquals(2000, m.items().get(0).amount());
                }
                assertTrue(d.snapshotItems(Set.of(Items.WATER_BUCKET)).items().isEmpty());
                when(net.extractFluid(any(FluidStack.class), eq(750), eq(Action.PERFORM))).thenReturn(new FluidStack(Fluids.WATER, 750));
                assertEquals(750, d.extract(req, 750, false).getCount()); verify(net, never()).extractItem(any(), anyInt(), any());
            } finally { RsiTestKit.setField(ModItems.ALCHEMIST_INK_FLUID, "value", orig); }
        }

        @Test
        void legacyFluidTokenItemsDoNotAddToExtractableFluidAmounts() throws Exception {
            Item tokenItem = InkFluidTestFixtures.tokenItem();
            Field value = RegistryObject.class.getDeclaredField("value");
            value.setAccessible(true);
            Object original = value.get(ModItems.ALCHEMIST_INK_FLUID);
            value.set(ModItems.ALCHEMIST_INK_FLUID, tokenItem);
            try (MockedStatic<UnifiedDiskAmountResolver> amounts =
                         mockStatic(UnifiedDiskAmountResolver.class, CALLS_REAL_METHODS)) {
                INetwork network = rsNet(new ItemStackList());
                ItemStack token = FluidTokenItem.token(new FluidStack(Fluids.WATER, 17));
                var itemList = new ItemStackList();
                itemList.add(token, 17);
                when(network.getItemStorageCache().getList()).thenReturn(itemList);
                var water = new StackListEntry<>(new FluidStack(Fluids.WATER, 2500));
                var fluids = network.getFluidStorageCache().getList();
                when(fluids.getStacks()).thenReturn(List.of(water));
                when(fluids.getEntry(any(FluidStack.class), anyInt())).thenReturn(water);
                amounts.when(() -> UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.ITEM))
                        .thenReturn(Map.of(FrozenKey.item(token), 17L));
                var driver = new NativeRefinedStorageDriver(network);

                var full = RefinedStorageSnapshotMapper.map(driver.snapshotItems()).snapshot().orElseThrow();
                assertEquals(1, full.items().size());
                assertEquals(2500, full.items().get(0).amount());
                assertEquals(2500, driver.exactStoredAmount(token, token.getCount()));

                when(network.getItemStorageCache().getList()).thenReturn(new ItemStackList());
                var narrow = RefinedStorageSnapshotMapper.map(driver.snapshotItems(Set.of(tokenItem)))
                        .snapshot().orElseThrow();
                assertEquals(2500, narrow.items().get(0).amount());

                when(fluids.getStacks()).thenReturn(List.of());
                when(fluids.getEntry(any(FluidStack.class), anyInt())).thenReturn(null);
                when(network.getItemStorageCache().getList()).thenReturn(itemList);
                var missingFluid = RefinedStorageSnapshotMapper.map(driver.snapshotItems()).snapshot().orElseThrow();
                assertTrue(missingFluid.items().isEmpty());
                assertEquals(0, driver.exactStoredAmount(token, token.getCount()));
            } finally {
                value.set(ModItems.ALCHEMIST_INK_FLUID, original);
            }
        }

        @Test
        @SuppressWarnings("unchecked")
        void fluidChangesPublishAbsoluteCountsAndSubscriptionClosesBothListeners() {
            INetwork net = rsNet(new ItemStackList()); var l = mock(StorageItemChangeListener.class);
            var sub = new NativeRefinedStorageDriver(net).subscribeItemChanges(l).orElseThrow();
            var cap = ArgumentCaptor.forClass(IStorageCacheListener.class); verify(net.getFluidStorageCache()).addListener(cap.capture());
            when(net.getFluidStorageCache().getList().getEntry(any(), anyInt())).thenReturn(new StackListEntry<>(new FluidStack(Fluids.WATER, 1000)));
            StackListResult<FluidStack> ch = mock(StackListResult.class); when(ch.getStack()).thenReturn(new FluidStack(Fluids.WATER, 250));
            cap.getValue().onChanged(ch); verify(l).onFluidChanged(argThat(s -> s.getFluid() == Fluids.WATER && s.getAmount() == 1), eq(1000L));
            when(net.getFluidStorageCache().getList().getEntry(any(), anyInt())).thenReturn(null);
            cap.getValue().onChanged(ch); verify(l).onFluidChanged(any(), eq(0L)); verify(l, never()).onInvalidated();
            assertTrue(sub.isValid()); sub.close(); sub.close(); assertFalse(sub.isValid());
            verify(net.getFluidStorageCache()).removeListener(cap.getValue()); verify(net.getItemStorageCache()).removeListener(any());
        }
    }

    @Nested class NativeRefinedStorageMaterialWakeTest extends BootstrapTest {
        @Test
        void wakeupsSkipBalancesWithoutChangingTheOtherSubscribersOnTheSameNetwork() {
            INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
            when(network.canRun()).thenReturn(true);
            var items = network.getItemStorageCache();
            var fluids = network.getFluidStorageCache();
            var driver = new NativeRefinedStorageDriver(network);
            var wake = mock(StorageIdentityChangeListener.class);
            var counts = mock(StorageItemChangeListener.class);
            var subscription = driver.subscribeItemChanges(wake).orElseThrow();
            var counted = driver.subscribeItemChanges(counts).orElseThrow();
            var itemCallbacks = listeners(items);
            var fluidCallbacks = listeners(fluids);

            ItemStack iron = new ItemStack(Items.IRON_INGOT, 16);
            iron.getOrCreateTag().putString("grade", "A");
            FluidStack water = new FluidStack(Fluids.WATER, 250);
            water.getOrCreateTag().putString("grade", "B");
            var add = new StackListResult<>(iron, null, 16);
            var remove = new StackListResult<>(iron, null, -16);
            var legacyToken = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), water);
            var delta = new StackListResult<>(water, null, -250);
            when(items.getList().getEntry(same(iron), anyInt()))
                    .thenReturn(new StackListEntry<>(iron)).thenReturn(null);
            clearInvocations(items, fluids);

            try (var amounts = mockStatic(UnifiedDiskAmountResolver.class)) {
                long wide = 50_000_000_000L;
                amounts.when(() -> UnifiedDiskAmountResolver.itemAmount(network, iron, 16L)).thenReturn(wide);

                itemCallbacks.get(0).onChangedBulk(List.of(add, remove, new StackListResult<>(legacyToken, null, 1)));
                fluidCallbacks.get(0).onChanged(delta);
                itemCallbacks.get(0).onInvalidated();
                fluidCallbacks.get(0).onInvalidated();
                verify(wake, times(2)).onItemIdentityChanged(argThat(s ->
                        s != iron && s.getCount() == 1 && ItemStack.isSameItemSameTags(s, iron)));
                verify(wake).onFluidIdentityChanged(argThat(s ->
                        s != water && s.getAmount() == 1 && s.isFluidEqual(water)));
                verify(wake, times(2)).onInvalidated();
                verifyNoMoreInteractions(wake);
                verify(items, never()).getList();
                verify(fluids, never()).getList();
                amounts.verifyNoInteractions();

                // 同一网络里需要数量的订阅者仍能收到精确的 long，以及删空后的零。
                itemCallbacks.get(1).onChangedBulk(List.of(add, remove));
                verify(counts).onChanged(any(), eq(wide));
                verify(counts).onChanged(any(), eq(0L));
                verify(items, times(2)).getList();
            }

            assertTrue(subscription.isValid());
            subscription.close();
            subscription.close();
            assertFalse(subscription.isValid());
            verify(items).removeListener(itemCallbacks.get(0));
            verify(fluids).removeListener(fluidCallbacks.get(0));
            assertTrue(counted.isValid());
            counted.close();
        }

        private static <T> List<IStorageCacheListener<T>> listeners(IStorageCache<T> cache) {
            ArgumentCaptor<IStorageCacheListener<T>> captor = ArgumentCaptor.captor();
            verify(cache, times(2)).addListener(captor.capture());
            return captor.getAllValues();
        }
    }

    @Nested class NativeRefinedStorageIndexTest extends BootstrapTest {
        private static ItemStack named(String v, int c) { ItemStack s = new ItemStack(Items.IRON_INGOT, c); s.getOrCreateTag().putString("variant", v); return s; }

        @Test void singleTypeUsesLiveNativeBucketAndRetainsAllNbtVariantsInOrder() {
            ItemStackList list = spy(new ItemStackList()); ItemStack f = named("first", 2), s = named("second", 3);
            list.getStacks(f).add(new StackListEntry<>(f)); list.getStacks(f).add(new StackListEntry<>(s));
            list.getStacks(new ItemStack(Items.GOLD_INGOT)).add(new StackListEntry<>(new ItemStack(Items.GOLD_INGOT, 50)));
            var d = new NativeRefinedStorageDriver(rsNet(list)); clearInvocations(list);
            var snap = d.snapshotItems(Set.of(Items.IRON_INGOT));
            assertEquals(List.of("first", "second"), snap.items().stream().map(st -> st.getTag().getString("variant")).toList());
            verify(list, never()).getStacks(); verify(list).getStacks(any(ItemStack.class));
            f.setCount(1); s.getOrCreateTag().putInt("charge", 17);
            var fresh = d.snapshotItems(Set.of(Items.IRON_INGOT)).items();
            assertEquals(1, fresh.get(0).getCount()); assertEquals(17, fresh.get(1).getTag().getInt("charge")); assertEquals(2, snap.items().get(0).getCount());
            list.clear(); assertTrue(d.snapshotItems(Set.of(Items.IRON_INGOT)).items().isEmpty());
        }

        @Test void multiTypeQueryKeepsNativeGlobalOrder() {
            ItemStackList list = spy(new ItemStackList());
            list.getStacks(new ItemStack(Items.GOLD_INGOT)).add(new StackListEntry<>(new ItemStack(Items.GOLD_INGOT)));
            list.getStacks(named("first", 2)).add(new StackListEntry<>(named("first", 2)));
            list.getStacks(named("second", 3)).add(new StackListEntry<>(named("second", 3)));
            var exp = list.getStacks().stream().map(e -> e.getStack().save(new CompoundTag())).toList();
            clearInvocations(list);
            var act = new NativeRefinedStorageDriver(rsNet(list)).snapshotItems(Set.of(Items.GOLD_INGOT, Items.IRON_INGOT));
            assertEquals(exp, act.items().stream().map(st -> st.save(new CompoundTag())).toList());
            verify(list).getStacks(); verify(list, never()).getStacks(any(ItemStack.class));
        }

        @Test @SuppressWarnings("unchecked")
        void customStackListFallsBackToItsFullEnumeration() {
            IStackList<ItemStack> list = mock(IStackList.class);
            when(list.getStacks()).thenReturn(List.of(new StackListEntry<>(named("first", 2)), new StackListEntry<>(new ItemStack(Items.GOLD_INGOT, 10))));
            assertEquals(1, new NativeRefinedStorageDriver(rsNet(list)).snapshotItems(Set.of(Items.IRON_INGOT)).items().size());
            verify(list).getStacks(); verify(list, never()).getStacks(any(ItemStack.class));
        }
    }

    @Nested class RefinedStorageItemKeysTest extends BootstrapTest {
        @Test void identityMatchesRsItemAndTagSemantics() {
            ItemStack one = new ItemStack(Items.DIAMOND, 1), many = new ItemStack(Items.DIAMOND, 64);
            assertEquals(RefinedStorageItemKeys.fromStack(one), RefinedStorageItemKeys.fromStack(many));
            many.getOrCreateTag().putString("variant", "tagged");
            assertNotEquals(RefinedStorageItemKeys.fromStack(one), RefinedStorageItemKeys.fromStack(many));
            assertNotEquals(RefinedStorageItemKeys.fromStack(one), RefinedStorageItemKeys.fromStack(new ItemStack(Items.GOLD_INGOT)));
        }

        @Test void nullAndEmptyTagsFollowNativeStackTagEquality() {
            ItemStack a = new ItemStack(Items.DIAMOND), b = new ItemStack(Items.DIAMOND); b.setTag(new CompoundTag());
            assertEquals(ItemStack.isSameItemSameTags(a, b), RefinedStorageItemKeys.fromStack(a).equals(RefinedStorageItemKeys.fromStack(b)));
        }
    }

    @Nested class RefinedStoragePermissionRulesTest {
        @Test void viewRequiresAtLeastOneItemFacingPermission() {
            assertFalse(RefinedStoragePermissionRules.canView(() -> false, () -> false, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> true, () -> false, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> false, () -> true, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> false, () -> false, () -> true));
        }
    }

    @Nested class RefinedStorageSnapshotMapperTest extends BootstrapTest {
        @Test void nullAndUnavailableResponsesRemainDistinct() {
            var inv = RefinedStorageSnapshotMapper.map(null);
            assertEquals(StorageSnapshotStatus.INVALID_RESPONSE, inv.status());
            assertEquals(StorageDiagnosticCode.INVALID_NATIVE_RESPONSE, inv.diagnosticCode());
            assertEquals(StorageSnapshotStatus.UNAVAILABLE, RefinedStorageSnapshotMapper.map(RefinedStorageSnapshotRead.unavailable()).status());
        }

        @Test void nanFoodIdentityDoesNotHideOtherMaterials() {
            ItemStack bad = new ItemStack(Items.BREAD); CompoundTag d = new CompoundTag(); d.putFloat("nutrition", Float.NaN); bad.getOrCreateTag().put("dish_attribute", d);
            List<ItemStack> skipped = new ArrayList<>();
            var r = RefinedStorageSnapshotMapper.map(RefinedStorageSnapshotRead.available(List.of(new ItemStack(Items.IRON_INGOT, 4), bad, new ItemStack(Items.GOLD_INGOT, 2))),
                    (s, f) -> { assertTrue(f.getMessage().contains("NaN")); skipped.add(s); });
            assertEquals(StorageSnapshotStatus.SUCCESS, r.status());
            assertEquals(List.of(Items.IRON_INGOT, Items.GOLD_INGOT), r.snapshot().orElseThrow().items().stream().map(i -> i.stack().getItem()).toList());
            assertEquals(List.of(4L, 2L), r.snapshot().orElseThrow().items().stream().map(i -> i.amount()).toList());
            assertEquals(1, skipped.size()); assertTrue(Float.isNaN(bad.getTag().getCompound("dish_attribute").getFloat("nutrition")));
        }

        @Test void validResponsesProduceAnImmutableSnapshot() {
            ItemStack s = new ItemStack(Items.DIAMOND, 3); var read = RefinedStorageSnapshotRead.available(List.of(s));
            s.setCount(1); read.items().get(0).setCount(2);
            var r = RefinedStorageSnapshotMapper.map(read);
            assertEquals(StorageSnapshotStatus.SUCCESS, r.status()); assertEquals(3, r.snapshot().orElseThrow().items().get(0).amount());
        }

        @Test void wideBackendAmountReplacesTheNativeIntCacheValue() {
            long exact = Integer.MAX_VALUE + 5_000_000_000L;
            var r = RefinedStorageSnapshotMapper.map(RefinedStorageSnapshotRead.available(List.of(new ItemStack(Items.DIAMOND, Integer.MAX_VALUE))), s -> exact, (s, f) -> {});
            assertEquals(exact, r.snapshot().orElseThrow().items().get(0).amount());
        }
    }

    @Nested class StorageCacheChangeBatchTest {
        @Test void nestedPickupFlushesEachTouchedCacheOnce() {
            Cache c1 = new Cache(), c2 = new Cache();
            int n = StorageCacheChangeBatch.call(() -> {
                assertTrue(StorageCacheChangeBatch.defer(c1)); assertTrue(StorageCacheChangeBatch.defer(c1));
                return StorageCacheChangeBatch.call(() -> { assertTrue(StorageCacheChangeBatch.defer(c2)); assertFalse(StorageCacheChangeBatch.defer(null)); return 3; });
            });
            assertEquals(3, n); assertEquals(1, c1.flushes); assertEquals(1, c2.flushes); assertFalse(StorageCacheChangeBatch.defer(c1));
        }

        private static final class Cache implements IStorageCache<Object> {
            int flushes;
            @Override public void flush() { flushes++; }
            @Override public void invalidate(InvalidateCause c) {}
            @Override public void add(Object s, int n, boolean r, boolean b) {}
            @Override public void remove(Object s, int n, boolean b) {}
            @Override public void addListener(IStorageCacheListener<Object> l) {}
            @Override public void removeListener(IStorageCacheListener<Object> l) {}
            @Override public void reAttachListeners() {}
            @Override public void sort() {}
            @Override public IStackList<Object> getList() { return null; }
            @Override public IStackList<Object> getCraftablesList() { return null; }
            @Override public List<IStorage<Object>> getStorages() { return List.of(); }
        }
    }

    @Nested class VerifiedDataWriterTest extends BootstrapTest {
        @TempDir Path directory;
        private static final class Fixture extends SavedData {
            int calls;
            @Override public CompoundTag save(CompoundTag t) { calls++; t.putInt("amount", Integer.MAX_VALUE); return t; }
        }

        @Test void cleanDataSkipsSerializationAndDirtyDataRoundTrips() throws IOException {
            Fixture d = new Fixture(); Path f = directory.resolve("storage.dat");
            VerifiedDataWriter.save(d, f.toFile()); assertEquals(0, d.calls); assertFalse(Files.exists(f));
            d.setDirty(); VerifiedDataWriter.save(d, f.toFile()); assertFalse(d.isDirty());
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(f.toFile()).getCompound("data").getInt("amount"));
            assertFalse(Files.exists(directory.resolve("storage.dat.temp")));
        }

        @Test void failedReplacementRetainsOldDataDirtyFlagAndRetryableTemporaryFile() throws IOException {
            Path f = directory.resolve("storage.dat"); Files.writeString(f, "上一版文件"); Fixture d = new Fixture(); d.setDirty();
            VerifiedDataWriter.save(d, f.toFile(), (src, tgt, atomic) -> { throw new IOException("busy"); });
            assertTrue(d.isDirty()); assertEquals("上一版文件", Files.readString(f));
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(directory.resolve("storage.dat.temp").toFile()).getCompound("data").getInt("amount"));
            VerifiedDataWriter.save(d, f.toFile()); assertFalse(d.isDirty());
        }

        @Test void unsupportedAtomicMoveCreatesBackupBeforeReplacement() throws IOException {
            Path f = directory.resolve("storage.dat"); Files.writeString(f, "上一版文件"); Fixture d = new Fixture(); d.setDirty();
            AtomicInteger tries = new AtomicInteger();
            VerifiedDataWriter.save(d, f.toFile(), (src, tgt, atomic) -> {
                tries.incrementAndGet();
                if (atomic) throw new AtomicMoveNotSupportedException(src.toString(), tgt.toString(), "fs");
                assertEquals("上一版文件", Files.readString(directory.resolve("storage.dat.bak")));
                Files.move(src, tgt, StandardCopyOption.REPLACE_EXISTING);
            });
            assertEquals(2, tries.get()); assertFalse(d.isDirty());
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(f.toFile()).getCompound("data").getInt("amount"));
        }

        @Test
        void serializationFailureDoesNotReplaceOldFile() throws IOException {
            Path file = directory.resolve("storage.dat");
            Files.writeString(file, "上一版文件");
            SavedData data = new SavedData() {
                @Override public CompoundTag save(CompoundTag tag) {
                    throw new IllegalStateException("模拟序列化失败");
                }
            };
            data.setDirty();
            VerifiedDataWriter.save(data, file.toFile());
            assertTrue(data.isDirty());
            assertEquals("上一版文件", Files.readString(file));
        }

        @Test
        void unreadableNbtKeepsLastReadableSaveAndCanRetry() throws IOException {
            Path file = directory.resolve("refinedstorage_disks.dat");
            Fixture original = new Fixture();
            original.setDirty();
            VerifiedDataWriter.save(original, file.toFile());
            byte[] lastGoodSave = Files.readAllBytes(file);

            AtomicBoolean tooDeep = new AtomicBoolean(true);
            SavedData data = new SavedData() {
                @Override public CompoundTag save(CompoundTag tag) {
                    tag.putInt("amount", 23);
                    if (tooDeep.get()) {
                        CompoundTag entry = tag;
                        // 写入器能编码这棵树，但 Minecraft 读盘时会拒绝超过 512 层的 NBT。
                        for (int i = 0; i < 520; i++) {
                            CompoundTag child = new CompoundTag();
                            entry.put("child", child);
                            entry = child;
                        }
                    }
                    return tag;
                }
            };
            data.setDirty();
            VerifiedDataWriter.save(data, file.toFile());
            assertTrue(data.isDirty());
            assertArrayEquals(lastGoodSave, Files.readAllBytes(file));

            tooDeep.set(false);
            VerifiedDataWriter.save(data, file.toFile());
            assertFalse(data.isDirty());
            assertEquals(23, NbtIo.readCompressed(file.toFile()).getCompound("data").getInt("amount"));
        }
    }
}
