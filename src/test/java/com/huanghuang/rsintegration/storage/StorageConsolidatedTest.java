package com.huanghuang.rsintegration.storage;
import com.huanghuang.rsintegration.storage.service.ItemRetrievalFallbacks;
import com.huanghuang.rsintegration.storage.service.ItemRetrievalService;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;

import com.huanghuang.rsintegration.api.RSIItemRetrieval;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Delivered;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Destination;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Handler;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Request;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Result;
import com.huanghuang.rsintegration.api.RSIItemRetrievalFallback.Scene;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.runtime.RefinedStorageOutputReception;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.ISecurityManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.tracker.ItemStorageTracker;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class StorageConsolidatedTest {
    @Nested
    class ItemRetrievalFallbacksTest extends BootstrapTest {
        @Test
        void passContinuesAndDeliveryStopsAtActualCount() {
            Request request = request();
            assertEquals(2, ItemRetrievalFallbacks.dispatch(request, List.of(
                    handler("pass", received -> {
                        received.target().shrink(1);
                        return Result.PASS;
                    }),
                    handler("deliver", received -> {
                        assertEquals(1, received.target().getCount());
                        return new Delivered(2);
                    }),
                    handler("never", received -> fail("已交付后不应调用后续处理器")))));
        }

        @Test
        void invalidDeliveryCannotFallThroughToAnotherSource() {
            assertEquals(-1, ItemRetrievalFallbacks.dispatchOutcome(request(), List.of(
                    handler("invalid", received -> new Delivered(5)),
                    handler("never", received -> fail("结果异常后不应尝试第二个来源")))));
        }

        @Test
        void partialNativeDeliveryAndPermissionFailureAreNotShortages() {
            var mode = StorageOperationMode.PERFORM;
            assertTrue(StorageRestockSupport.confirmedMissing(StorageOperationResult.extracted(mode, 4, List.of())));
            assertFalse(StorageRestockSupport.confirmedMissing(StorageOperationResult.extracted(
                    mode, 4, List.of(new ItemStack(Items.IRON_INGOT)))));
            assertFalse(StorageRestockSupport.confirmedMissing(StorageOperationResult.failedExtraction(
                    mode, 4, StorageOperationStatus.DENIED, List.of(), List.of())));
        }

        @Test
        void uncertainDeliveryIsDifferentFromConfirmedZero() {
            var unknown = new RSIItemRetrieval.Result(RSIItemRetrieval.Status.INDETERMINATE, 0);
            var noNetwork = new RSIItemRetrieval.Result(RSIItemRetrieval.Status.NO_NETWORK, 0);
            assertFalse(unknown.confirmedZeroDelivery());
            assertTrue(noNetwork.confirmedZeroDelivery());
        }

        private static Request request() {
            return new Request(mock(ServerPlayer.class), new ItemStack(Items.IRON_INGOT), 4,
                    Scene.JEI, Destination.PLAYER_INVENTORY, "refinedstorage", "test");
        }

        private static Map.Entry<ResourceLocation, Handler> handler(String path, Handler handler) {
            return Map.entry(ResourceLocation.tryParse("test:" + path), handler);
        }
    }

    @Nested
    class ItemRetrievalServiceTest extends BootstrapTest {
        @Test
        void validatesBackendIdentityWithoutMergingOrRewritingPayloads() {
            var session = mock(StorageSession.class);
            var backend = new StorageBackendId("beyonddimensions");
            when(session.itemKey(any(ItemStack.class))).thenAnswer(call -> {
                ItemStack stack = call.getArgument(0);
                ItemStack payload = stack.copyWithCount(1);
                ItemStack canonical = payload.copy();
                if (canonical.getTag() != null && canonical.getTag().isEmpty()) canonical.setTag(null);
                return StorageItemKey.withCanonicalIdentity(backend, payload.save(new CompoundTag()),
                        canonical.save(new CompoundTag()), payload);
            });
            ItemStack plain = new ItemStack(Items.IRON_INGOT, 2);
            ItemStack emptyTag = new ItemStack(Items.IRON_INGOT, 3);
            emptyTag.setTag(new CompoundTag());
            var key = session.itemKey(plain);
            var result = StorageOperationResult.extracted(StorageOperationMode.PERFORM, 5, List.of(plain, emptyTag));
            var fragments = result.extractedStacks();

            assertTrue(ItemRetrievalService.validFragments(session, key, result, 5, fragments));
            assertFalse(ItemStack.isSameItemSameTags(fragments.get(0), fragments.get(1)));
            assertNotNull(fragments.get(1).getTag());
            assertFalse(ItemRetrievalService.validFragments(session, key, result, 5, List.of(plain)));
            assertFalse(ItemRetrievalService.validFragments(session, key, result, 5,
                    List.of(new ItemStack(Items.GOLD_INGOT, 5))));
        }
    }

    @Nested
    class StorageBackendLoaderTest {
        private static final StorageBackendId ID = new StorageBackendId("loader_test");

        @Test
        void absentModDoesNotAttemptToLoadProviderClass() {
            ClassLoader failOnUse = new ClassLoader() {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) {
                    throw new AssertionError("provider class loader must not be touched");
                }
            };
            StorageBackendLoadResult result = StorageBackendLoader.load(
                    new OptionalStorageBackendDescriptor(ID, "missing_mod", "missing.Provider"),
                    new StorageBackendRegistry(), ignored -> false, failOnUse);

            assertEquals(StorageBackendLoadStatus.MOD_NOT_LOADED, result.status());
        }

        @Test
        void matchingProviderRegistersBackend() {
            StorageBackendRegistry registry = new StorageBackendRegistry();
            StorageBackendLoadResult result = StorageBackendLoader.load(
                    new OptionalStorageBackendDescriptor(ID, "present_mod", TestProvider.class.getName()),
                    registry, ignored -> true, getClass().getClassLoader());

            assertEquals(StorageBackendLoadStatus.LOADED, result.status());
            assertSame(TestProvider.BACKEND, registry.get(ID).orElseThrow());
        }

        @Test
        void modPresenceFailureIsContained() {
            StorageBackendLoadResult result = StorageBackendLoader.load(
                    new OptionalStorageBackendDescriptor(ID, "broken_mod", TestProvider.class.getName()),
                    new StorageBackendRegistry(), ignored -> { throw new IllegalStateException("broken"); },
                    getClass().getClassLoader());

            assertEquals(StorageBackendLoadStatus.FAILED, result.status());
        }

        public static final class TestProvider implements StorageBackendProvider {
            static final StorageBackend BACKEND = new TestBackend();

            @Override
            public StorageBackend createBackend() { return BACKEND; }
        }

        private static final class TestBackend implements StorageBackend {
            @Override public StorageBackendId id() { return ID; }
            @Override public boolean isAvailable() { return true; }
            @Override public StorageResolutionResult resolveForPlayer(ServerPlayer player) {
                return StorageResolutionResult.failure(StorageResolutionStatus.NOT_FOUND);
            }
            @Override public StorageResolutionResult resolve(StorageReference reference, ServerPlayer player) {
                return StorageResolutionResult.failure(StorageResolutionStatus.NOT_FOUND);
            }
        }
    }

    @Nested
    class StorageBackendRuntimeTest {
        private static final StorageBackendId ID = new StorageBackendId("runtime_test");
        private static final OptionalStorageBackendDescriptor DESCRIPTOR =
                new OptionalStorageBackendDescriptor(ID, "runtime_mod", "runtime.Provider");

        @Test
        void descriptorIsLoadedOnlyOnceForTheModLifetime() {
            AtomicInteger calls = new AtomicInteger();
            StorageBackendRuntime runtime = new StorageBackendRuntime((descriptor, registry) -> {
                calls.incrementAndGet();
                return new StorageBackendLoadResult(descriptor.backendId(), StorageBackendLoadStatus.LOADED);
            });

            StorageBackendLoadResult first = runtime.load(DESCRIPTOR);
            StorageBackendLoadResult second = runtime.load(DESCRIPTOR);

            assertSame(first, second);
            assertEquals(1, calls.get());
            assertEquals(java.util.List.of(first), runtime.loadResults());
        }

        @Test
        void loaderFailureIsContainedAndRemainsTerminal() {
            AtomicInteger calls = new AtomicInteger();
            StorageBackendRuntime runtime = new StorageBackendRuntime((descriptor, registry) -> {
                calls.incrementAndGet();
                throw new NoClassDefFoundError("optional backend disappeared");
            });

            assertEquals(StorageBackendLoadStatus.FAILED, runtime.load(DESCRIPTOR).status());
            assertEquals(StorageBackendLoadStatus.FAILED, runtime.load(DESCRIPTOR).status());
            assertEquals(1, calls.get());
        }

        @Test
        void mismatchedLoaderResultCannotPolluteLifecycleState() {
            StorageBackendRuntime runtime = new StorageBackendRuntime((descriptor, registry) ->
                    new StorageBackendLoadResult(new StorageBackendId("foreign"),
                            StorageBackendLoadStatus.LOADED));

            StorageBackendLoadResult result = runtime.load(DESCRIPTOR);

            assertEquals(ID, result.backendId());
            assertEquals(StorageBackendLoadStatus.ID_MISMATCH, result.status());
            assertEquals(java.util.List.of(result), runtime.loadResults());
        }
    }

    @Nested
    class StorageFluidContractTest extends BootstrapTest {
        private static final StorageBackendId BACKEND =
                new StorageBackendId("test_fluid");

        @Test
        void fluidKeyDefensivelyCopiesTagAndIgnoresCompoundKeyOrder() {
            CompoundTag first = new CompoundTag();
            first.putString("name", "water");
            first.putInt("temperature", 20);
            CompoundTag second = new CompoundTag();
            second.putInt("temperature", 20);
            second.putString("name", "water");
            FluidStack stack = new FluidStack(Fluids.WATER, 1000);
            stack.setTag(first);

            StorageFluidKey key = StorageFluidKey.fromStack(BACKEND, stack);
            StorageFluidKey equal = new StorageFluidKey(
                    BACKEND,
                    ForgeRegistries.FLUIDS.getKey(stack.getFluid()),
                    second
            );
            first.putString("mutated", "true");

            assertEquals(key, equal);
            assertTrue(!key.tag().contains("mutated"));
            assertNotEquals(key, new StorageFluidKey(
                    BACKEND, key.fluidId(), new CompoundTag()));
        }

        @Test
        void snapshotAggregatesLongAmountsAndSupportsExactOrBroadTagMatching() {
            FluidStack tagged = new FluidStack(Fluids.WATER, 1);
            tagged.getOrCreateTag().putString("kind", "clean");
            StorageFluidKey taggedKey = StorageFluidKey.fromStack(
                    BACKEND, tagged);
            StorageFluidKey plainKey = StorageFluidKey.fromStack(
                    BACKEND, new FluidStack(Fluids.WATER, 1));
            StorageFluidSnapshot snapshot = new StorageFluidSnapshot(
                    BACKEND,
                    List.of(
                            new StoredFluid(taggedKey, 5L),
                            new StoredFluid(taggedKey, 7L),
                            new StoredFluid(plainKey, 3L)
                    )
            );

            assertEquals(12L, snapshot.countExact(taggedKey));
            assertEquals(12L, snapshot.countMatching(taggedKey, true));
            assertEquals(15L, snapshot.countMatching(taggedKey, false));
        }

        @Test
        void fluidOperationResultTracksPartialLongTransfers() {
            FluidStack fluid = new FluidStack(Fluids.WATER, 1200);
            StorageFluidOperationResult partial =
                    StorageFluidOperationResult.extracted(
                            StorageOperationMode.PERFORM,
                            2000L,
                            List.of(fluid)
                    );

            assertEquals(StorageOperationStatus.PARTIAL, partial.status());
            assertEquals(1200L,
                    partial.transferredAmountExact().orElseThrow());
            assertThrows(IllegalArgumentException.class,
                    () -> new StoredFluid(
                            StorageFluidKey.fromStack(BACKEND, fluid), 0L));
        }
    }

    @Nested
    class StorageRestockSupportTest extends BootstrapTest {
        @Test
        void onlyConfirmedZeroStockEnablesFallback() {
            var endpoint = mock(CraftStorageEndpoint.class);
            var player = mock(ServerPlayer.class);
            var template = new ItemStack(Items.APPLE);
            var mode = StorageOperationMode.PERFORM;
            var key = StorageItemKey.fromItemStack(new StorageBackendId("test"), template);
            var session = mock(StorageSession.class);
            when(endpoint.session()).thenReturn(session);
            when(session.itemKey(any())).thenReturn(key);
            when(endpoint.extractExact(player, template, 1, false)).thenReturn(
                    StorageOperationResult.extracted(mode, 1, List.of()),
                    StorageOperationResult.failedExtraction(mode, 1, StorageOperationStatus.DENIED, List.of(), List.of()),
                    StorageOperationResult.indeterminateExtraction(1, List.of(template), List.of(),
                            StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION));
            var missing = StorageRestockSupport.extractOutcome(endpoint, player, template, 1);
            assertTrue(missing.confirmedMissing());
            assertFalse(missing.failed());
            var denied = StorageRestockSupport.extractOutcome(endpoint, player, template, 1);
            assertFalse(denied.confirmedMissing());
            assertTrue(denied.failed());
            var uncertain = StorageRestockSupport.extractOutcome(endpoint, player, template, 1);
            assertFalse(uncertain.confirmedMissing());
            assertTrue(uncertain.failed());
            assertTrue(uncertain.stack().is(Items.APPLE));
        }

        @Test
        void exactFragmentsAreMergedWithoutChangingTheirIdentity() {
            ItemStack template = new ItemStack(Items.LAPIS_LAZULI);

            ItemStack merged = StorageRestockSupport.mergeExactStacks(template, List.of(
                    new ItemStack(Items.LAPIS_LAZULI, 20),
                    new ItemStack(Items.LAPIS_LAZULI, 12)),
                    ItemStack::isSameItemSameTags);

            assertEquals(32, merged.getCount());
            assertTrue(ItemStack.isSameItemSameTags(template, merged));
        }

        @Test
        void unexpectedExtractionIdentityRejectsTheWholeResult() {
            ItemStack merged = StorageRestockSupport.mergeExactStacks(
                    new ItemStack(Items.LAPIS_LAZULI), List.of(
                            new ItemStack(Items.LAPIS_LAZULI, 3),
                            new ItemStack(Items.DIAMOND, 1)),
                    ItemStack::isSameItemSameTags);

            assertTrue(merged.isEmpty());
        }

        @Test
        void recognizesBeyondDimensionsTerminalMenusAcrossVersions() {
            assertTrue(StorageRestockSupport.isBeyondDimensionsTerminalMenuClass(
                    "com.wintercogs.beyonddimensions.common.menu.DimensionsCraftMenuTerminal"));
            assertTrue(StorageRestockSupport.isBeyondDimensionsTerminalMenuClass(
                    "com.wintercogs.beyonddimensions.common.menu.DimensionsNetMenu"));
            assertTrue(StorageRestockSupport.isBeyondDimensionsTerminalMenuClass(
                    "com.wintercogs.beyonddimensions.common.menu.DimensionsNetTerminalMenu"));
            assertFalse(StorageRestockSupport.isBeyondDimensionsTerminalMenuClass(
                    "com.wintercogs.beyonddimensions.common.menu.NetFurnaceMenu"));
            assertFalse(StorageRestockSupport.isBeyondDimensionsTerminalMenuClass(
                    "net.minecraft.world.inventory.ChestMenu"));
        }

        @Test
        void refundUpdatesLastModifiedWithoutFeedingWaitingCraft() throws Exception {
            MinecraftServer server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            ServerPlayer player = mock(FakePlayer.class);
            var serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, server);
            when(player.getName()).thenReturn(Component.literal("refund-player"));

            var tracker = new ItemStorageTracker(() -> { });
            INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
            ServerLevel level = mock(ServerLevel.class);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(network.canRun()).thenReturn(true);
            when(network.getLevel()).thenReturn(level);
            when(network.getPosition()).thenReturn(new BlockPos(1, 64, 1));
            when(network.getItemStorageTracker()).thenReturn(tracker);
            ISecurityManager security = mock(ISecurityManager.class);
            when(security.hasPermission(Permission.INSERT, player)).thenReturn(true);
            when(network.getSecurityManager()).thenReturn(security);

            var stored = new AtomicInteger();
            when(network.insertItem(any(), anyInt(), any())).thenAnswer(call ->
                    RefinedStorageOutputReception.insertItem(network, call.getArgument(0), call.getArgument(1),
                            call.getArgument(2), (stack, size) -> {
                                if (call.getArgument(2) == Action.PERFORM) stored.addAndGet(size);
                                return ItemStack.EMPTY;
                            }));

            var endpoint = CraftStorageEndpoints.fromResolvedNetwork(network);
            ItemStack iron = new ItemStack(Items.IRON_INGOT, 3);
            var resource = TaskOutputReception.resource(iron);
            try (var reception = TaskOutputReception.open()) {
                reception.bindNetwork(network, () -> true);
                reception.prepare(List.of(new TaskOutputReception.Demand("iron", resource, 5, 5))).activate();

                long beforeRefund = System.currentTimeMillis();
                assertTrue(StorageRestockSupport.refund(endpoint, player, List.of(iron), "test"));
                assertEquals(3, stored.get());
                assertEquals(0, reception.received(resource));
                var modification = tracker.get(iron.copyWithCount(1));
                assertNotNull(modification);
                assertTrue(modification.getTime() >= beforeRefund);
                assertEquals("refund-player", modification.getName());

                assertTrue(network.insertItem(iron, 3, Action.PERFORM).isEmpty());
                assertEquals(3, reception.received(resource));
                assertEquals(3, stored.get());
            }
        }
    }

}
