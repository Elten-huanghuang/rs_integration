package com.huanghuang.rsintegration.storage.bd;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageIdentityChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StoragePermissionResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageThreadGuard;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.wintercogs.beyonddimensions.api.storage.handler.impl.AbstractUnorderedStackHandler;
import com.wintercogs.beyonddimensions.api.storage.handler.impl.UnorderedStackHandlerRemoveZero;
import com.wintercogs.beyonddimensions.api.storage.key.IStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.KeyAmount;
import com.wintercogs.beyonddimensions.api.storage.key.StackKeyRegistry;
import com.wintercogs.beyonddimensions.api.storage.key.impl.ItemStackKey;
import com.wintercogs.beyonddimensions.api.storage.key.impl.FluidStackKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.RegistryObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BeyondDimensionsFluidSessionTest extends BootstrapTest {
    private static final StorageBackendId BD = new StorageBackendId("beyonddimensions");
    private MockedStatic<StorageThreadGuard> threads;
    private Item tokenItem;
    private Object originalToken;
    private Field registryValue;
    private UnorderedStackHandlerRemoveZero storage;
    private BeyondDimensionsSession session;
    private ServerPlayer player;

    @BeforeEach void setup() throws Exception {
        tokenItem = InkFluidTestFixtures.tokenItem();
        registryValue = RegistryObject.class.getDeclaredField("value");
        registryValue.setAccessible(true);
        originalToken = registryValue.get(ModItems.ALCHEMIST_INK_FLUID);
        registryValue.set(ModItems.ALCHEMIST_INK_FLUID, tokenItem);
        threads = mockStatic(StorageThreadGuard.class);
        storage = new UnorderedStackHandlerRemoveZero(AbstractUnorderedStackHandler.UiTimestampPolicy.NONE);
        session = spy(new BeyondDimensionsSession(new Network(storage), new StorageReference(BD, "1")));
        player = mock(ServerPlayer.class);
        doReturn(StoragePermissionResult.allowed()).when(session).checkPermission(eq(player), any());
    }

    @AfterEach void release() throws Exception {
        threads.close();
        registryValue.set(ModItems.ALCHEMIST_INK_FLUID, originalToken);
    }

    @Test void replacingContentsInPlaceInvalidatesOnceAndRejectsDeltasFromTheOldSubscription() {
        var water = new FluidStackKey(new FluidStack(Fluids.WATER, 1));
        var lava = new FluidStackKey(new FluidStack(Fluids.LAVA, 1));
        var replacement = new UnorderedStackHandlerRemoveZero(AbstractUnorderedStackHandler.UiTimestampPolicy.NONE);
        replacement.setAmountByKey(lava, 8);
        var listener = mock(StorageItemChangeListener.class);
        // 游戏启动时 BD 会注册流体键的反序列化器。JUnit 只替代这一步，存储和重载流程均用原生实现。
        try (var types = mockStatic(StackKeyRegistry.class);
             var handle = session.subscribeItemChanges(listener).orElseThrow()) {
            types.when(() -> StackKeyRegistry.getType(FluidStackKey.ID)).thenAnswer(call -> FluidStackKey.EMPTY);
            storage.setAmountByKey(water, 5_000_000_003L);
            storage.setAmountByKey(water, 7);
            verify(listener).onFluidChanged(argThat(stack -> stack.getFluid() == Fluids.WATER), eq(5_000_000_003L));
            verify(listener).onFluidChanged(argThat(stack -> stack.getFluid() == Fluids.WATER), eq(7L));

            storage.deserializeNBT(replacement.serializeNBT());
            assertEquals(0, storage.getStackByKey(water).amount());
            assertEquals(8, storage.getStackByKey(lava).amount());
            storage.setAmountByKey(lava, 9);
            storage.clearStorage();
            assertFalse(handle.isValid());
            verify(listener).onInvalidated();
            verifyNoMoreInteractions(listener);
        }
        var next = mock(StorageItemChangeListener.class);
        try (var handle = session.subscribeItemChanges(next).orElseThrow()) {
            storage.setAmountByKey(lava, 12);
            storage.setAmountByKey(lava, 0);
            handle.close(); // close 可重复；真正离开窗口后不再唤醒。
            storage.setAmountByKey(lava, 13);
            verify(next).onFluidChanged(argThat(stack -> stack.getFluid() == Fluids.LAVA), eq(12L));
            verify(next).onFluidChanged(argThat(stack -> stack.getFluid() == Fluids.LAVA), eq(0L));
            verifyNoMoreInteractions(next);
        }
    }

    @Test void waitingTaskWakesInlineForItemAndFluidWithoutReadingTheAmount() {
        var backend = spy(new UnorderedStackHandlerRemoveZero(AbstractUnorderedStackHandler.UiTimestampPolicy.NONE));
        var session = new BeyondDimensionsSession(new Network(backend), new StorageReference(BD, "1"));
        var wake = mock(StorageIdentityChangeListener.class);
        try (var handle = session.subscribeItemChanges(wake).orElseThrow()) {
            // BD 的物品键构造依赖游戏启动期 AT；测试只替代该键，变更和广播仍走原生库存。
            var diamond = mock(ItemStackKey.class);
            when(diamond.getStackClass()).thenReturn(ItemStack.class);
            when(diamond.getReadOnlyStack()).thenReturn(new ItemStack(Items.DIAMOND));
            backend.setAmountByKey(diamond, 1);
            verify(wake).onItemIdentityChanged(argThat(stack -> stack.is(Items.DIAMOND)));
            backend.setAmountByKey(new FluidStackKey(new FluidStack(Fluids.WATER, 1)), 700);
            verify(wake).onFluidIdentityChanged(argThat(stack -> stack.getFluid() == Fluids.WATER));
            verify(backend, never()).getStackByKey(any());
            verifyNoMoreInteractions(wake);
        }
    }

    @Test void fullAndNarrowSnapshotsExposeExactFluidNbtAndLongMilliBucketCounts() {
        FluidStack water = water("first", 1);
        long amount = (long) Integer.MAX_VALUE + 5000;
        storage.insert(new FluidStackKey(water), amount, false);
        storage.insert(new FluidStackKey(water("second", 1)), 750, false);
        for (Set<Item> filter : new Set[] {null, Set.of(tokenItem)}) {
            var snapshot = session.snapshotItems(player, filter).snapshot().orElseThrow();
            assertEquals(amount, snapshot.countExact(session.itemKey(FluidTokenItem.token(water))));
            assertEquals(750, snapshot.countExact(session.itemKey(FluidTokenItem.token(water("second", 1)))));
        }
        assertEquals(0, session.snapshotItems(player, Set.of(Items.BUCKET)).snapshot().orElseThrow().items().size());
        assertEquals(0, session.countDerivedContainer(player, new ItemStack(Items.WATER_BUCKET)),
                "装桶由配方计划消耗空桶和流体，不能同时虚增水桶库存");
        assertEquals(1, water.getAmount());
    }

    @Test void simulateThenExtractMatchingAndRefundUseNativeFluidRatherThanTokenItems() {
        FluidStack water = water("chosen", 1);
        FluidStack other = water("other", 1);
        storage.insert(new FluidStackKey(water), 2000, false);
        storage.insert(new FluidStackKey(other), 3000, false);
        ItemStack token = FluidTokenItem.token(water);
        var ingredient = StrictNBTIngredient.of(token);
        var probe = session.extractMatching(player, ingredient, 750, true);
        assertTrue(probe.complete());
        assertEquals(2000, count(water));
        var extraction = session.extractMatching(player, ingredient, 750, false);
        assertTrue(extraction.complete());
        ItemStack extracted = extraction.extractedStacks().get(0);
        assertEquals(750, extracted.getCount());
        assertTrue(FluidTokenItem.fluid(extracted).isFluidEqual(water));
        assertEquals(1250, count(water));
        assertEquals(3000, count(other));
        assertTrue(session.insert(player, extracted, true).complete());
        assertEquals(1250, count(water));
        assertTrue(session.insert(player, extracted, false).complete());
        assertEquals(2000, count(water));
        assertTrue(storage.getStorage().stream().allMatch(entry -> entry.key() instanceof FluidStackKey));
    }

    @Test void matchingMultipleTokenIdentitiesUsesFreshSnapshotsAndExactReceipts() {
        FluidStack first = water("first", 1);
        FluidStack second = water("second", 1);
        storage.insert(new FluidStackKey(first), 13, false);
        storage.insert(new FluidStackKey(second), 29, false);
        Ingredient allTokens = Ingredient.of(tokenItem);

        var simulated = session.extractMatching(player, allTokens, 42, true);
        assertTrue(simulated.complete());
        assertEquals(13, count(first));
        assertEquals(29, count(second));

        var extracted = session.extractMatching(player, allTokens, 42, false);
        assertTrue(extracted.complete());
        assertEquals(13, extracted.extractedStacks().stream()
                .filter(stack -> first.isFluidEqual(FluidTokenItem.fluid(stack))).mapToLong(ItemStack::getCount).sum());
        assertEquals(29, extracted.extractedStacks().stream()
                .filter(stack -> second.isFluidEqual(FluidTokenItem.fluid(stack))).mapToLong(ItemStack::getCount).sum());
        assertEquals(0, count(first));
        assertEquals(0, count(second));

        // 同一服务端调用周期内修改库存，下一次提取必须看到新数据。
        storage.insert(new FluidStackKey(second), 7, false);
        assertTrue(session.extractExact(player, session.itemKey(FluidTokenItem.token(second)), 7, false).complete());
        assertEquals(0, count(second));
    }

    @Test void partialExtractionAndPartialCapacityPreserveKnownFluidRemainders() {
        storage = new UnorderedStackHandlerRemoveZero(AbstractUnorderedStackHandler.UiTimestampPolicy.NONE, 1000, 8);
        session = spy(new BeyondDimensionsSession(new Network(storage), new StorageReference(BD, "1")));
        doReturn(StoragePermissionResult.allowed()).when(session).checkPermission(eq(player), any());
        FluidStack water = new FluidStack(Fluids.WATER, 1);
        storage.insert(new FluidStackKey(water), 600, false);
        var extracted = session.extractExact(player, session.itemKey(FluidTokenItem.token(water)), 1000, false);
        assertEquals(600, extracted.transferredAmount().orElseThrow());
        assertEquals(0, count(water));
        var inserted = session.insert(player, FluidTokenItem.token(new FluidStack(Fluids.WATER, 1500)), false);
        assertEquals(1000, inserted.transferredAmount().orElseThrow());
        ItemStack remainder = inserted.remainder().orElseThrow();
        assertEquals(500, remainder.getCount());
        assertTrue(FluidTokenItem.fluid(remainder).isFluidEqual(water));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void longFluidExtractionReturnsEverythingDebitedWithoutUnboundedChunks(boolean overCallLimit) {
        FluidStack water = water("large", 1);
        StorageFluidKey key = StorageFluidKey.fromStack(BD, water);
        long expected = overCallLimit ? 1024L * Integer.MAX_VALUE : (long) Integer.MAX_VALUE + 5000;
        long request = overCallLimit ? Long.MAX_VALUE : expected;
        long initial = expected + 7000;
        storage.insert(new FluidStackKey(water), initial, false);
        storage.insert(new FluidStackKey(water("other", 1)), 750, false);

        var simulated = session.extractFluidExact(player, key, request, true);
        assertEquals(expected, simulated.transferredAmountExact().orElseThrow());
        assertEquals(initial, count(water));

        var performed = session.extractFluidExact(player, key, request, false);
        assertEquals(request, performed.requestedAmount());
        assertEquals(overCallLimit ? StorageOperationStatus.PARTIAL : StorageOperationStatus.SUCCESS,
                performed.status());
        assertEquals(expected, performed.transferredAmountExact().orElseThrow());
        assertEquals(expected, performed.transferredFluids().stream().mapToLong(FluidStack::getAmount).sum());
        assertEquals(overCallLimit ? 1024 : 2, performed.transferredFluids().size());
        assertTrue(performed.transferredFluids().stream().allMatch(water::isFluidEqual));
        assertEquals(initial - expected, count(water));
        assertEquals(750, count(water("other", 1)));
    }

    @Test void deniedAccessAndOversizedRequestsDoNotMutateStorage() {
        FluidStack water = new FluidStack(Fluids.WATER, 1);
        storage.insert(new FluidStackKey(water), 2000, false);
        doReturn(StoragePermissionResult.denied()).when(session).checkPermission(player, StoragePermission.EXTRACT);
        assertFalse(session.extractExact(player, session.itemKey(FluidTokenItem.token(water)), 1000, false).complete());
        assertFalse(session.extractExact(player, session.itemKey(FluidTokenItem.token(water)),
                (long) Integer.MAX_VALUE + 1, false).complete());
        assertEquals(2000, count(water));
    }

    @Test void incompatibleKeyFailsBeforeAnyNativeMutation() {
        FluidStack water = water("wrong-key", 750);
        StorageFluidKey key = StorageFluidKey.fromStack(BD, water);
        ItemStack stack = new ItemStack(Items.STICK);
        var itemKey = session.itemKey(stack);
        try (var bridge = mockStatic(BeyondDimensionsReflection.class)) {
            bridge.when(() -> BeyondDimensionsReflection.fluidKey(any(FluidStack.class))).thenReturn(new Object());
            bridge.when(() -> BeyondDimensionsReflection.itemKey(any(ItemStack.class))).thenReturn(new Object());
            assertEquals(StorageOperationStatus.FAILED, session.insertFluid(player, water, false).status());
            assertEquals(StorageOperationStatus.FAILED, session.extractFluidExact(player, key, 750, false).status());
            assertEquals(StorageOperationStatus.FAILED, session.insert(player, stack, false).status());
            assertEquals(StorageOperationStatus.FAILED, session.extractExact(player, itemKey, 1, false).status());
        }
        assertTrue(storage.getStorage().isEmpty());
    }

    @Test void insertionThatThrowsAfterMutationDoesNotReturnAConfirmableRefund() {
        FluidStack water = water("post-write", 750);
        storage = new ThrowAfterInsert();
        session = spy(new BeyondDimensionsSession(new Network(storage), new StorageReference(BD, "1")));
        doReturn(StoragePermissionResult.allowed()).when(session).checkPermission(eq(player), any());

        assertEquals(750, session.insertFluid(player, water, true).transferredAmountExact().orElseThrow());
        var receipt = session.insertFluid(player, water, false);
        assertEquals(750, count(water));
        assertEquals(StorageOperationStatus.INDETERMINATE, receipt.status());
        assertEquals(StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION, receipt.diagnosticCode());
        assertTrue(receipt.transferredAmountExact().isEmpty());
        assertTrue(receipt.remainder().isEmpty());
    }

    public static class ThrowAfterInsert extends UnorderedStackHandlerRemoveZero {
        public ThrowAfterInsert() {
            super(AbstractUnorderedStackHandler.UiTimestampPolicy.NONE);
        }

        @Override public KeyAmount insert(IStackKey<?> key, long amount, boolean simulate) {
            KeyAmount receipt = super.insert(key, amount, simulate);
            if (!simulate) throw new IllegalStateException("test failure after insertion");
            return receipt;
        }
    }

    private long count(FluidStack fluid) { return storage.getStackByKey(new FluidStackKey(fluid)).amount(); }
    private static FluidStack water(String variant, int amount) {
        FluidStack fluid = new FluidStack(Fluids.WATER, amount);
        fluid.getOrCreateTag().putString("variant", variant);
        return fluid;
    }

    public record Network(UnorderedStackHandlerRemoveZero storage) {
        public Object getUnifiedStorage() { return storage; }
    }
}
