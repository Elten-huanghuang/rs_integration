package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskAmountResolver;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class StorageRsConsolidatedTest {
    @Nested
    class ConnectionRebuildScopeTest {
        @Test
        void separatesItemFluidNetworksAndConsecutiveRebuilds() {
            Object items = new Object();
            Object fluids = new Object();
            ConnectionRebuildScope.execute(items, fluids, () -> {
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(items));
                ConnectionRebuildScope.record(items, true);
                assertTrue(ConnectionRebuildScope.alreadyRebuilt(items));
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(fluids));
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(new Object()));
                ConnectionRebuildScope.record(fluids, true);
                assertTrue(ConnectionRebuildScope.alreadyRebuilt(fluids));
                ConnectionRebuildScope.record(items, false);
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(items));
            });
            assertFalse(ConnectionRebuildScope.alreadyRebuilt(fluids));
            ConnectionRebuildScope.execute(items, fluids, () -> assertFalse(ConnectionRebuildScope.alreadyRebuilt(fluids)));
        }

        @Test
        void nestedRebuildInvalidatesOuterCompletionAndRestoresContext() {
            Object items = new Object();
            Object fluids = new Object();
            ConnectionRebuildScope.execute(items, fluids, () -> {
                ConnectionRebuildScope.record(items, true);
                assertThrows(IllegalStateException.class, () ->
                        ConnectionRebuildScope.execute(new Object(), new Object(), () -> {
                            assertFalse(ConnectionRebuildScope.alreadyRebuilt(items));
                            throw new IllegalStateException("模拟嵌套重建失败");
                        }));
                assertFalse(ConnectionRebuildScope.alreadyRebuilt(items));
                ConnectionRebuildScope.record(items, true);
                assertTrue(ConnectionRebuildScope.alreadyRebuilt(items));
            });
            assertThrows(IllegalStateException.class, () -> ConnectionRebuildScope.execute(items, fluids, () -> {
                ConnectionRebuildScope.record(items, true);
                throw new IllegalStateException("模拟重建失败");
            }));
            assertFalse(ConnectionRebuildScope.alreadyRebuilt(items));
        }

        @Test
        void sessionsDoNotLeakToAnotherThread() {
            Object items = new Object();
            ConnectionRebuildScope.execute(items, new Object(), () -> {
                ConnectionRebuildScope.record(items, true);
                AtomicBoolean observed = new AtomicBoolean(true);
                Thread worker = new Thread(() -> observed.set(ConnectionRebuildScope.alreadyRebuilt(items)));
                worker.start();
                try {
                    worker.join();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                assertFalse(observed.get());
                assertTrue(ConnectionRebuildScope.alreadyRebuilt(items));
            });
        }
    }

    @Nested
    class GridTransferPolicyTest {
        @Test
        void onlyExpandsFullSnapshotsAndNeverReducesExistingLimits() {
            String prefix = "com.refinedmods.refinedstorage.network.grid.";
            for (String name : new String[]{"GridItemUpdateMessage", "GridFluidUpdateMessage",
                    "PortableGridItemUpdateMessage", "PortableGridFluidUpdateMessage"}) {
                assertEquals(100, GridTransferPolicy.limit(prefix + name, 10, true, 100));
                assertEquals(10, GridTransferPolicy.limit(prefix + name, 10, false, 100));
                assertEquals(300, GridTransferPolicy.limit(prefix + name, 300, true, 100));
                assertEquals(2000, GridTransferPolicy.limit(prefix + name, 10, true, Integer.MAX_VALUE));
                assertEquals(10, GridTransferPolicy.limit(prefix + name, 10, true, -1));
            }
            assertEquals(10, GridTransferPolicy.limit(prefix + "GridItemExtractMessage", 10, true, 100));
            assertEquals(10, GridTransferPolicy.limit(prefix + "GridItemDeltaMessage", 10, true, 100));
        }
    }

    @Nested
    class NativeRefinedStorageFluidTest extends BootstrapTest {
        @Test
        void fluidSnapshotCombinesNativeIdentitiesWithExactDiskAmounts() {
            INetwork network = network();
            FluidStack water = new FluidStack(Fluids.WATER, Integer.MAX_VALUE);
            FrozenKey waterKey = FrozenKey.fluid(water);
            FrozenKey lavaKey = FrozenKey.fluid(new FluidStack(Fluids.LAVA, 1));
            when(network.getFluidStorageCache().getList().getStacks())
                    .thenReturn(List.of(new StackListEntry<>(water)));
            try (MockedStatic<UnifiedDiskAmountResolver> amounts =
                         mockStatic(UnifiedDiskAmountResolver.class, CALLS_REAL_METHODS)) {
                amounts.when(() -> UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.FLUID))
                        .thenReturn(Map.of(waterKey, 99_845_381_177_416L, lavaKey, Long.MAX_VALUE));
                amounts.when(() -> UnifiedDiskAmountResolver.exactAmount(network, waterKey))
                        .thenReturn(99_845_381_177_416L);
                amounts.when(() -> UnifiedDiskAmountResolver.exactAmount(network, lavaKey))
                        .thenReturn(Long.MAX_VALUE);
                NativeRefinedStorageDriver driver = new NativeRefinedStorageDriver(network);

                List<FluidStack> snapshot = driver.snapshotFluids();

                assertEquals(2, snapshot.size());
                assertEquals(waterKey, FrozenKey.queryFluid(snapshot.get(0)));
                assertEquals(99_845_381_177_416L,
                        driver.exactStoredFluidAmount(snapshot.get(0), snapshot.get(0).getAmount()));
                assertEquals(lavaKey, FrozenKey.queryFluid(snapshot.get(1)));
                assertEquals(Long.MAX_VALUE,
                        driver.exactStoredFluidAmount(snapshot.get(1), snapshot.get(1).getAmount()));
                assertEquals(Integer.MAX_VALUE, water.getAmount());
            }
        }

        @Test
        void nativeWaterAppearsInFullAndNarrowSnapshotsAndExtractsAsFluid() throws Exception {
            Item tokenItem = InkFluidTestFixtures.tokenItem();
            Field value = RegistryObject.class.getDeclaredField("value");
            value.setAccessible(true);
            Object original = value.get(ModItems.ALCHEMIST_INK_FLUID);
            value.set(ModItems.ALCHEMIST_INK_FLUID, tokenItem);
            try {
                INetwork network = network();
                FluidStack water = new FluidStack(Fluids.WATER, 2000);
                FluidStack lava = new FluidStack(Fluids.LAVA, 500);
                when(network.getFluidStorageCache().getList().getStacks()).thenReturn(List.of(
                        new StackListEntry<>(water), new StackListEntry<>(lava)));
                var driver = new NativeRefinedStorageDriver(network);
                ItemStack requested = FluidTokenItem.token(new FluidStack(Fluids.WATER, 1));
                var ingredient = StrictNBTIngredient.of(requested);
                for (Set<Item> types : List.of(Set.<Item>of(), Set.of(tokenItem))) {
                    var read = driver.snapshotItems(types.isEmpty() ? null : types);
                    var snapshot = RefinedStorageSnapshotMapper.map(read).snapshot().orElseThrow();
                    var match = snapshot.match(ingredient);
                    assertTrue(match.successful());
                    assertEquals(1, match.items().size());
                    assertEquals(2000, match.items().get(0).amount());
                }
                assertTrue(driver.snapshotItems(Set.of(Items.WATER_BUCKET)).items().isEmpty());
                when(network.extractFluid(any(FluidStack.class), eq(750), eq(Action.PERFORM)))
                        .thenReturn(new FluidStack(Fluids.WATER, 750));
                assertEquals(750, driver.extract(requested, 750, false).getCount());
                verify(network, never()).extractItem(any(), anyInt(), any());
            } finally {
                value.set(ModItems.ALCHEMIST_INK_FLUID, original);
            }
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
                INetwork network = network();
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
            INetwork network = network();
            StorageItemChangeListener listener = mock(StorageItemChangeListener.class);
            var subscription = new NativeRefinedStorageDriver(network).subscribeItemChanges(listener).orElseThrow();
            ArgumentCaptor<IStorageCacheListener<FluidStack>> fluidListener = ArgumentCaptor.forClass(IStorageCacheListener.class);
            verify(network.getFluidStorageCache()).addListener(fluidListener.capture());
            FluidStack water = new FluidStack(Fluids.WATER, 1000);
            when(network.getFluidStorageCache().getList().getEntry(any(), anyInt()))
                    .thenReturn(new StackListEntry<>(water));
            StackListResult<FluidStack> changed = mock(StackListResult.class);
            when(changed.getStack()).thenReturn(new FluidStack(Fluids.WATER, 250));
            fluidListener.getValue().onChanged(changed);
            verify(listener).onFluidChanged(argThat(stack -> stack.getFluid() == Fluids.WATER
                    && stack.getAmount() == 1), eq(1000L));
            when(network.getFluidStorageCache().getList().getEntry(any(), anyInt())).thenReturn(null);
            fluidListener.getValue().onChanged(changed);
            verify(listener).onFluidChanged(any(), eq(0L));
            verify(listener, never()).onInvalidated();
            assertTrue(subscription.isValid());
            subscription.close();
            subscription.close();
            assertFalse(subscription.isValid());
            verify(network.getFluidStorageCache()).removeListener(fluidListener.getValue());
            verify(network.getItemStorageCache()).removeListener(any());
        }

        private static INetwork network() {
            INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
            when(network.canRun()).thenReturn(true);
            when(network.getItemStorageCache().getList()).thenReturn(new ItemStackList());
            return network;
        }
    }

    @Nested
    class NativeRefinedStorageIndexTest extends BootstrapTest {
        @Test
        void singleTypeUsesLiveNativeBucketAndRetainsAllNbtVariantsInOrder() {
            ItemStackList list = spy(new ItemStackList());
            ItemStack first = named("first", 2);
            ItemStack second = named("second", 3);
            list.getStacks(first).add(new StackListEntry<>(first));
            list.getStacks(first).add(new StackListEntry<>(second));
            list.getStacks(new ItemStack(Items.GOLD_INGOT)).add(new StackListEntry<>(new ItemStack(Items.GOLD_INGOT, 50)));
            var driver = driver(list);
            clearInvocations(list);
            var snapshot = driver.snapshotItems(Set.of(Items.IRON_INGOT));
            assertEquals(List.of("first", "second"), snapshot.items().stream()
                    .map(stack -> stack.getTag().getString("variant")).toList());
            verify(list, never()).getStacks();
            verify(list).getStacks(any(ItemStack.class));
            first.setCount(1);
            second.getOrCreateTag().putInt("charge", 17);
            var fresh = driver.snapshotItems(Set.of(Items.IRON_INGOT)).items();
            assertEquals(1, fresh.get(0).getCount());
            assertEquals(17, fresh.get(1).getTag().getInt("charge"));
            assertEquals(2, snapshot.items().get(0).getCount());
            list.clear();
            assertTrue(driver.snapshotItems(Set.of(Items.IRON_INGOT)).items().isEmpty());
        }

        @Test
        void multiTypeQueryKeepsNativeGlobalOrder() {
            ItemStackList list = spy(new ItemStackList());
            list.getStacks(new ItemStack(Items.GOLD_INGOT)).add(new StackListEntry<>(new ItemStack(Items.GOLD_INGOT)));
            list.getStacks(named("first", 2)).add(new StackListEntry<>(named("first", 2)));
            list.getStacks(named("second", 3)).add(new StackListEntry<>(named("second", 3)));
            var expected = list.getStacks().stream().map(entry -> entry.getStack().save(new net.minecraft.nbt.CompoundTag())).toList();
            clearInvocations(list);
            var actual = driver(list).snapshotItems(Set.of(Items.GOLD_INGOT, Items.IRON_INGOT));
            assertEquals(expected, actual.items().stream().map(stack -> stack.save(new net.minecraft.nbt.CompoundTag())).toList());
            verify(list).getStacks();
            verify(list, never()).getStacks(any(ItemStack.class));
        }

        @Test
        @SuppressWarnings("unchecked")
        void customStackListFallsBackToItsFullEnumeration() {
            IStackList<ItemStack> list = mock(IStackList.class);
            when(list.getStacks()).thenReturn(List.of(new StackListEntry<>(named("first", 2)),
                    new StackListEntry<>(new ItemStack(Items.GOLD_INGOT, 10))));
            assertEquals(1, driver(list).snapshotItems(Set.of(Items.IRON_INGOT)).items().size());
            verify(list).getStacks();
            verify(list, never()).getStacks(any(ItemStack.class));
        }

        private static NativeRefinedStorageDriver driver(IStackList<ItemStack> list) {
            INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
            when(network.canRun()).thenReturn(true);
            when(network.getItemStorageCache().getList()).thenReturn(list);
            return new NativeRefinedStorageDriver(network);
        }

        private static ItemStack named(String variant, int count) {
            ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
            stack.getOrCreateTag().putString("variant", variant);
            return stack;
        }
    }

    @Nested
    class RefinedStorageItemKeysTest extends BootstrapTest {
        @Test
        void identityMatchesRsItemAndTagSemantics() {
            ItemStack one = new ItemStack(Items.DIAMOND, 1);
            ItemStack many = new ItemStack(Items.DIAMOND, 64);

            assertEquals(RefinedStorageItemKeys.fromStack(one), RefinedStorageItemKeys.fromStack(many));

            many.getOrCreateTag().putString("variant", "tagged");
            assertNotEquals(RefinedStorageItemKeys.fromStack(one), RefinedStorageItemKeys.fromStack(many));
            assertNotEquals(RefinedStorageItemKeys.fromStack(one),
                    RefinedStorageItemKeys.fromStack(new ItemStack(Items.GOLD_INGOT)));
        }

        @Test
        void nullAndEmptyTagsFollowNativeStackTagEquality() {
            ItemStack withoutTag = new ItemStack(Items.DIAMOND);
            ItemStack emptyTag = new ItemStack(Items.DIAMOND);
            emptyTag.setTag(new CompoundTag());

            assertEquals(ItemStack.isSameItemSameTags(withoutTag, emptyTag),
                    RefinedStorageItemKeys.fromStack(withoutTag)
                            .equals(RefinedStorageItemKeys.fromStack(emptyTag)));
        }
    }

    @Nested
    class RefinedStoragePermissionRulesTest {
        @Test
        void viewRequiresAtLeastOneItemFacingPermission() {
            assertFalse(RefinedStoragePermissionRules.canView(() -> false, () -> false, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> true, () -> false, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> false, () -> true, () -> false));
            assertTrue(RefinedStoragePermissionRules.canView(() -> false, () -> false, () -> true));
        }
    }

    @Nested
    class RefinedStorageSnapshotMapperTest extends BootstrapTest {
        @Test
        void nullAndUnavailableResponsesRemainDistinct() {
            var invalid = RefinedStorageSnapshotMapper.map(null);
            assertEquals(StorageSnapshotStatus.INVALID_RESPONSE, invalid.status());
            assertEquals(StorageDiagnosticCode.INVALID_NATIVE_RESPONSE, invalid.diagnosticCode());
            assertEquals(StorageSnapshotStatus.UNAVAILABLE,
                    RefinedStorageSnapshotMapper.map(RefinedStorageSnapshotRead.unavailable()).status());
        }

        @Test
        void nanFoodIdentityDoesNotHideOtherMaterials() {
            ItemStack malformed = new ItemStack(Items.BREAD);
            CompoundTag dish = new CompoundTag();
            dish.putFloat("nutrition", Float.NaN);
            malformed.getOrCreateTag().put("dish_attribute", dish);
            ItemStack iron = new ItemStack(Items.IRON_INGOT, 4);
            ItemStack gold = new ItemStack(Items.GOLD_INGOT, 2);
            List<ItemStack> skipped = new ArrayList<>();

            var result = RefinedStorageSnapshotMapper.map(
                    RefinedStorageSnapshotRead.available(List.of(iron, malformed, gold)),
                    (stack, failure) -> {
                        assertTrue(failure.getMessage().contains("NaN"));
                        skipped.add(stack);
                    });

            assertEquals(StorageSnapshotStatus.SUCCESS, result.status());
            assertEquals(List.of(Items.IRON_INGOT, Items.GOLD_INGOT), result.snapshot().orElseThrow()
                    .items().stream().map(item -> item.stack().getItem()).toList());
            assertEquals(List.of(4L, 2L), result.snapshot().orElseThrow()
                    .items().stream().map(item -> item.amount()).toList());
            assertEquals(1, skipped.size());
            assertTrue(Float.isNaN(malformed.getTag().getCompound("dish_attribute").getFloat("nutrition")));
        }

        @Test
        void validResponsesProduceAnImmutableSnapshot() {
            ItemStack source = new ItemStack(Items.DIAMOND, 3);
            RefinedStorageSnapshotRead read = RefinedStorageSnapshotRead.available(List.of(source));
            source.setCount(1);
            read.items().get(0).setCount(2);
            var result = RefinedStorageSnapshotMapper.map(read);

            assertEquals(StorageSnapshotStatus.SUCCESS, result.status());
            assertEquals(3, result.snapshot().orElseThrow().items().get(0).amount());
        }

        @Test
        void wideBackendAmountReplacesTheNativeIntCacheValue() {
            ItemStack source = new ItemStack(Items.DIAMOND, Integer.MAX_VALUE);
            long exact = Integer.MAX_VALUE + 5_000_000_000L;

            var result = RefinedStorageSnapshotMapper.map(
                    RefinedStorageSnapshotRead.available(List.of(source)),
                    stack -> exact,
                    (stack, failure) -> { });

            assertEquals(exact, result.snapshot().orElseThrow().items().get(0).amount());
        }
    }

    @Nested
    class StorageCacheChangeBatchTest {
        @Test
        void nestedPickupFlushesEachTouchedCacheOnce() {
            Cache first = new Cache();
            Cache second = new Cache();
            int inserted = StorageCacheChangeBatch.call(() -> {
                assertTrue(StorageCacheChangeBatch.defer(first));
                assertTrue(StorageCacheChangeBatch.defer(first));
                return StorageCacheChangeBatch.call(() -> {
                    assertTrue(StorageCacheChangeBatch.defer(second));
                    assertFalse(StorageCacheChangeBatch.defer(null));
                    return 3;
                });
            });
            assertEquals(3, inserted);
            assertEquals(1, first.flushes);
            assertEquals(1, second.flushes);
            assertFalse(StorageCacheChangeBatch.defer(first));
        }

        private static final class Cache implements com.refinedmods.refinedstorage.api.storage.cache.IStorageCache<Object> {
            private int flushes;

            @Override public void flush() { flushes++; }
            @Override public void invalidate(com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause cause) {}
            @Override public void add(Object stack, int size, boolean rebuilding, boolean batched) {}
            @Override public void remove(Object stack, int size, boolean batched) {}
            @Override public void addListener(com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener<Object> listener) {}
            @Override public void removeListener(com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener<Object> listener) {}
            @Override public void reAttachListeners() {}
            @Override public void sort() {}
            @Override public com.refinedmods.refinedstorage.api.util.IStackList<Object> getList() { return null; }
            @Override public com.refinedmods.refinedstorage.api.util.IStackList<Object> getCraftablesList() { return null; }
            @Override public java.util.List<com.refinedmods.refinedstorage.api.storage.IStorage<Object>> getStorages() { return java.util.List.of(); }
        }
    }

    @Nested
    class VerifiedDataWriterTest extends BootstrapTest {
        @TempDir Path directory;

        @Test
        void cleanDataSkipsSerializationAndDirtyDataRoundTrips() throws IOException {
            Fixture data = new Fixture();
            Path file = directory.resolve("storage.dat");
            VerifiedDataWriter.save(data, file.toFile());
            assertEquals(0, data.calls);
            assertFalse(Files.exists(file));
            data.setDirty();
            VerifiedDataWriter.save(data, file.toFile());
            assertFalse(data.isDirty());
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(file.toFile()).getCompound("data").getInt("amount"));
            assertFalse(Files.exists(directory.resolve("storage.dat.temp")));
        }

        @Test
        void failedReplacementRetainsOldDataDirtyFlagAndRetryableTemporaryFile() throws IOException {
            Path file = directory.resolve("storage.dat");
            Files.writeString(file, "上一版文件");
            Fixture data = new Fixture();
            data.setDirty();
            VerifiedDataWriter.save(data, file.toFile(), (source, target, atomic) -> {
                throw new IOException("模拟文件被占用");
            });
            assertTrue(data.isDirty());
            assertEquals("上一版文件", Files.readString(file));
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(directory.resolve("storage.dat.temp").toFile())
                    .getCompound("data").getInt("amount"));
            VerifiedDataWriter.save(data, file.toFile());
            assertFalse(data.isDirty());
        }

        @Test
        void unsupportedAtomicMoveCreatesBackupBeforeReplacement() throws IOException {
            Path file = directory.resolve("storage.dat");
            Files.writeString(file, "上一版文件");
            Fixture data = new Fixture();
            data.setDirty();
            AtomicInteger attempts = new AtomicInteger();
            VerifiedDataWriter.save(data, file.toFile(), (source, target, atomic) -> {
                attempts.incrementAndGet();
                if (atomic) throw new AtomicMoveNotSupportedException(source.toString(), target.toString(), "模拟文件系统");
                assertEquals("上一版文件", Files.readString(directory.resolve("storage.dat.bak")));
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            });
            assertEquals(2, attempts.get());
            assertFalse(data.isDirty());
            assertEquals(Integer.MAX_VALUE, NbtIo.readCompressed(file.toFile()).getCompound("data").getInt("amount"));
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

        private static final class Fixture extends SavedData {
            private int calls;

            @Override public CompoundTag save(CompoundTag tag) {
                calls++;
                tag.putInt("amount", Integer.MAX_VALUE);
                return tag;
            }
        }
    }

}
