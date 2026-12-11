package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.runtime.RefinedStorageOutputReception;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.AbstractFurnaceAccessor;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.ForgeHooks;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;

import java.util.*;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 通过实际缓冲批次启动入口验证燃料数量，防止把快照展示栈当成库存。 */
class VanillaMachineFuelTest extends BootstrapTest {
    private static final StorageBackendId BACKEND = new StorageBackendId("test");
    private static final BlockPos POS = new BlockPos(-1, -60, 1);

    private VanillaMachineBatchDelegate delegate;
    private TestFurnace furnace;
    private ServerLevel level;
    private ServerPlayer player;
    private CraftStorageEndpoint endpoint;
    private MockedStatic<ForgeHooks> fuels;

    @BeforeAll static void configure() { RsiTestKit.initModConfigs(); }

    @BeforeEach void createFurnace() {
        // 纯单测不启动 Forge 的燃料表注册，固定煤炭的原版燃烧时间。
        fuels = mockStatic(ForgeHooks.class);
        fuels.when(() -> ForgeHooks.getBurnTime(any(ItemStack.class), any()))
                .thenAnswer(c -> c.getArgument(0, ItemStack.class).is(Items.COAL) ? 1600 : 0);
        delegate = new VanillaMachineBatchDelegate();
        furnace = new TestFurnace();
        endpoint = mock(CraftStorageEndpoint.class);
        var env = RsiTestKit.mockEnv().withBlockEntity(POS, furnace);
        level = env.level();
        player = env.player();
        when(level.getBlockState(POS)).thenReturn(Blocks.FURNACE.defaultBlockState());
        when(level.getRecipeManager()).thenReturn(new RecipeManager());
        furnace.setLevel(level);
        setField(delegate, "myLevel", level);
        setField(delegate, "myPos", POS);
        setField(delegate, "furnaceBE", furnace);
        setField(delegate, "recipe", new SmeltingRecipe(new ResourceLocation("minecraft", "iron_ingot_from_smelting_iron_ore"),
                "", CookingBookCategory.MISC, Ingredient.of(Items.IRON_ORE), ingot(1), 0.7F, 200));
        setField(delegate, "kind", Arrays.stream(kindConstants()).filter(v -> ((Enum<?>) v).name().equals("FURNACE")).findFirst().orElseThrow());
        delegate.setStorageEndpoint(endpoint);
        when(endpoint.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(c ->
                StorageOperationResult.inserted(StorageOperationMode.PERFORM, c.getArgument(1, ItemStack.class), ItemStack.EMPTY));
        when(endpoint.extractExact(eq(player), any(ItemStack.class), anyLong(), eq(false))).thenAnswer(c ->
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, c.getArgument(2, Long.class),
                        List.of(c.getArgument(1, ItemStack.class).copyWithCount(Math.toIntExact(c.getArgument(2, Long.class))))));
    }

    @AfterEach void closeFuelHook() { if (fuels != null) fuels.close(); }

    @ParameterizedTest @CsvSource({"11,64,2", "64,64,8", "64,9223372036854775807,8"})
    void bufferedBatchUsesActualSnapshotAmount(int operations, long stock, int expectedFuel) {
        StorageSnapshot snapshot = stock(stock);
        assertEquals(1, snapshot.items().get(0).stack().getCount());
        assertTrue(start(operations));
        assertEquals(operations, furnace.getItem(0).getCount());
        assertTrue(furnace.getItem(1).is(Items.COAL));
        assertEquals(expectedFuel, furnace.getItem(1).getCount());
        assertEquals(operations, delegate.getExpectedProduction().count());
        assertNull(delegate.lastStartFailureDetail());
        verifyCoalExtracted(expectedFuel);
        assertEquals(stock, snapshot.items().get(0).amount());
        assertEquals(1, snapshot.items().get(0).stack().getCount());
    }

    @Test void runningFurnaceRefillsForRemainingInputOnlyWhenOutputHasRoom() {
        stock(64);
        assertTrue(start(11));
        furnace.setItem(0, ore(2));
        furnace.setItem(1, ItemStack.EMPTY);
        furnace.setItem(2, ingot(64));
        observe(1);
        assertTrue(furnace.getItem(1).isEmpty());
        furnace.setItem(2, ItemStack.EMPTY);
        delegate.machineOperation().observe(level);
        delegate.machineOperation().observe(level);
        assertTrue(furnace.getItem(1).isEmpty(), "单独观察不应取煤");
        observe(2);
        assertTrue(furnace.getItem(1).is(Items.COAL));
        assertEquals(1, furnace.getItem(1).getCount());
        observe(3);
        verifyCoalExtracted(1);
    }

    @Test void advancementDoesNotRefuelAnUnloadedOrReplacedFurnace() {
        stock(64);
        assertTrue(start(2));
        furnace.setItem(1, ItemStack.EMPTY);
        clearInvocations(endpoint);
        when(level.hasChunkAt(POS)).thenReturn(false);
        delegate.machineOperation().advance(level);
        assertTrue(furnace.getItem(1).isEmpty());
        var replacement = new TestFurnace();
        replacement.setLevel(level);
        replacement.setItem(0, ore(1));
        when(level.hasChunkAt(POS)).thenReturn(true);
        when(level.getBlockEntity(POS)).thenReturn(replacement);
        delegate.machineOperation().advance(level);
        assertTrue(replacement.getItem(1).isEmpty());
        assertTrue(furnace.getItem(1).isEmpty());
        verifyNoInteractions(endpoint);
    }

    @Test void genuinelyInsufficientFuelRejectsBatchAndRemovesInput() {
        stock(1);
        assertFalse(start(11));
        assertTrue(furnace.getItem(0).isEmpty());
        assertTrue(furnace.getItem(1).isEmpty());
        String detail = delegate.lastStartFailureDetail();
        assertNotNull(detail);
        assertTrue(detail.contains("燃料"));
        assertTrue(detail.contains("操作数=11"));
        assertTrue(detail.contains("minecraft:iron_ingot_from_smelting_iron_ore"));
        verify(endpoint, never()).extractExact(any(ServerPlayer.class), any(ItemStack.class), anyLong(), anyBoolean());
    }

    @Test void emptyStorageRejectsBatch() {
        stock(0);
        assertFalse(start(11));
        assertTrue(furnace.getItem(0).isEmpty());
        assertTrue(furnace.getItem(1).isEmpty());
    }

    @Test void existingFuelIsToppedUpOnlyByMissingAmount() {
        stock(64);
        furnace.setItem(1, new ItemStack(Items.COAL));
        assertTrue(start(11));
        assertEquals(2, furnace.getItem(1).getCount());
        verifyCoalExtracted(1);
        verify(endpoint, never()).snapshot(any(ServerPlayer.class));
    }

    @Test void successfulRetryClearsPreviousFuelFailure() {
        stock(1);
        assertFalse(start(11));
        assertNotNull(delegate.lastStartFailureDetail());
        stock(64);
        assertTrue(start(11));
        assertNull(delegate.lastStartFailureDetail());
        assertEquals(11, furnace.getItem(0).getCount());
        assertEquals(2, furnace.getItem(1).getCount());
    }

    @Test void collectedOutputNeedsConsumedInputAndIdleTimerOnDifferentTicks() {
        withBound(64, s -> {
            assertTrue(delegate.acceptsFixedOutput());
            assertTrue(start(11));
            assertEquals(11, s.current().remaining("vanilla:primary"));
            furnace.setItem(2, ingot(11));
            assertPhase(CraftPhase.WORKING, 1);
            assertEquals(11, s.current().received("vanilla:primary"));
            assertTrue(furnace.getItem(2).isEmpty());

            furnace.setItem(0, ItemStack.EMPTY);
            furnace.progress = 10;
            assertPhase(CraftPhase.WORKING, 2);
            furnace.progress = 0;
            // 余火不是加工状态；不能等到燃料完全熄灭才完成。
            setField(furnace, "litTime", 1200);
            assertPhase(CraftPhase.WORKING, 3);
            assertPhase(CraftPhase.WORKING, 3);
            assertPhase(CraftPhase.DONE, 4);
            assertTrue(delegate.outputSource().collectFinal(player).ports().isEmpty());
            assertDrainedAll(s, 11);
        });
    }

    @Test void partialCollectionUsesTheActualPhysicalBatchOnly() {
        delegate.prepareGraphBatch(64);
        withBound(64, s -> {
            assertTrue(start(11));
            assertEquals(11, s.current().remaining("vanilla:primary"));
            furnace.setItem(2, ingot(5));
            assertPhase(CraftPhase.WORKING, 1);
            furnace.setItem(2, ingot(6));
            assertPhase(CraftPhase.WORKING, 2);
            assertTrue(furnace.getItem(2).isEmpty());
            assertEquals(11, s.current().received("vanilla:primary"));
            assertEquals(0, s.current().remaining("vanilla:primary"));
            assertEquals(11, s.drainStacks().get(0).getCount());
            furnace.setItem(0, ItemStack.EMPTY);
            assertPhase(CraftPhase.WORKING, 3);
            assertPhase(CraftPhase.DONE, 4);
            assertFinalEmpty(s);
        });
    }

    @Test void consumedInputWithoutDeliveryStillWaitsAndLateOutputIsCollected() {
        withBound(64, s -> {
            assertTrue(start(2));
            furnace.setItem(0, ItemStack.EMPTY);
            assertPhase(CraftPhase.WORKING, 1);
            assertPhase(CraftPhase.WORKING, 2);
            furnace.setItem(2, ingot(2));
            assertPhase(CraftPhase.DONE, 3);
            assertEquals(2, s.drainStacks().get(0).getCount());
        });
    }

    @Test void actualOutputBeyondTheDeclarationIsNotDiscarded() {
        withBound(64, s -> {
            assertTrue(start(2));
            furnace.setItem(0, ItemStack.EMPTY);
            furnace.setItem(2, ingot(4));
            assertPhase(CraftPhase.WORKING, 1);
            assertPhase(CraftPhase.DONE, 2);
            assertEquals(4, s.drainStacks().get(0).getCount());
        });
    }

    @Test void preparedReceptionSurvivesSynchronousDeliveryAndFailedFuelAdmission() {
        withBound(0, s -> {
            furnace.onInputInserted = () -> {
                assertNotNull(s.current());
                assertFalse(s.current().complete());
                // 模拟受控收取在投料回调中已经移交实物，后续启动失败仍须保留。
                assertEquals(2, s.current().collect(TaskOutputReception.resource(ingot(1)), 2));
            };
            assertFalse(startReserved(new OperationLifecycle(delegate, s), 2));
            assertTrue(s.closed());
            assertTrue(furnace.getItem(0).isEmpty());
            assertDrainedAll(s, 2);
        });
    }

    @Test void cancellationPreservesAlreadyReceivedResourcesAndRecoversOwnedInput() {
        withBound(64, s -> {
            assertTrue(start(3));
            furnace.setItem(0, ore(2));
            furnace.setItem(2, ingot(1));
            assertPhase(CraftPhase.WORKING, 1);
            new OperationLifecycle(delegate, s).recover(player, "cancelled");
            assertTrue(s.closed());
            assertTrue(furnace.getItem(0).isEmpty());
            assertEquals(2, delegate.failureRecoveredInputs().get(0).getCount());
            assertDrainedAll(s, 1);
        });
    }

    @Test void differentNbtAndAReplacedMachineCannotCompleteTheBatch() {
        withBound(64, s -> {
            assertTrue(start(1));
            ItemStack tagged = ingot(1);
            tagged.getOrCreateTag().putString("owner", "other");
            furnace.setItem(2, tagged);
            assertPhase(CraftPhase.FAILED, 1);
            assertEquals(1, furnace.getItem(2).getCount());
            assertTrue(s.drainStacks().isEmpty());
            assertEquals(CraftPhase.FAILED, delegate.observeMachineCraft(level, new TestFurnace()).phase());
        });
    }

    @Test void furnaceClaimsItsOwnOutputBeforeAnImporterCanCreditAnotherBatch() {
        var iron = ingot(1);
        var resource = TaskOutputReception.resource(iron);
        var network = new Object();
        try (var other = TaskOutputReception.open()) {
            other.bindNetwork(network, () -> true);
            other.prepare(List.of(new TaskOutputReception.Demand("iron", resource, 2, 2))).activate();
            withBound(64, own -> {
                own.bindNetwork(network, () -> true);
                assertTrue(start(2));
                for (int i = 1; i <= 2; i++) {
                    furnace.setItem(0, i == 2 ? ItemStack.EMPTY : ore(1));
                    furnace.setItem(2, iron.copy());
                    assertNotNull(furnace.afterCooking);
                    furnace.afterCooking.run();
                    assertTrue(furnace.getItem(2).isEmpty());
                    assertEquals(i, own.received(resource));
                    assertEquals(0, other.received(resource));
                }
                assertPhase(CraftPhase.WORKING, 1);
                assertPhase(CraftPhase.DONE, 2);
                assertEquals(2, own.drainStacks().get(0).getCount());
                delegate.cleanup(player);
                assertNull(furnace.afterCooking);
            });
        }
    }

    @Test void oldEntryWithoutReceptionStillReturnsTheActualSlotOutput() {
        stock(64);
        assertTrue(start(2));
        furnace.setItem(0, ItemStack.EMPTY);
        furnace.setItem(2, ingot(2));
        assertPhase(CraftPhase.DONE, 1);
        assertEquals(2, delegate.outputSource().collectFinal(player).stacks().get(0).getCount());
        assertTrue(furnace.getItem(2).isEmpty());
    }

    @Test void virtualMachinesAndMachinesWithoutTimerAreNotOptedIn() {
        assertTrue(delegate.acceptsFixedOutput());
        setField(delegate, "furnaceBE", new FurnaceBlockEntity(POS, Blocks.FURNACE.defaultBlockState()));
        assertFalse(delegate.acceptsFixedOutput());
        setField(delegate, "furnaceBE", furnace);
        for (Object value : kindConstants()) {
            if (((Enum<?>) value).name().equals("FURNACE")) continue;
            setField(delegate, "kind", value);
            assertFalse(delegate.acceptsFixedOutput());
        }
    }

    @Test void observationDoesNotExtractAndNetworkDeliveryDoesNotFinishRunningMachine() {
        Object network = new Object();
        withBound(64, s -> {
            s.bindNetwork(network, () -> true);
            assertTrue(start(4));
            furnace.setItem(2, ingot(2));
            assertEquals(CraftPhase.WORKING, delegate.observeMachineCraft(level, furnace).phase());
            assertEquals(2, furnace.getItem(2).getCount());
            assertEquals(0, s.current().received("vanilla:primary"));
            delegate.outputSource().transferAvailable(level);
            assertTrue(furnace.getItem(2).isEmpty());
            assertEquals(2, TaskOutputReception.receive(network, TaskOutputReception.resource(ingot(1)), 3, false));
            assertPhase(CraftPhase.WORKING, 1);
            assertPhase(CraftPhase.WORKING, 2);
            assertEquals(4, s.drainStacks().get(0).getCount());
            furnace.setItem(0, ItemStack.EMPTY);
            assertPhase(CraftPhase.WORKING, 3);
            assertPhase(CraftPhase.DONE, 4);
            assertFinalEmpty(s);
        });
    }

    @Test void operationAutomaticallyBindsRsAndSettlesMixedPhysicalDeliveryOnlyOnce() {
        stock(64);
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(network.canRun()).thenReturn(true);
        when(network.getLevel()).thenReturn(level);
        when(network.getPosition()).thenReturn(POS);
        var sess = CraftStorageEndpoints.fromResolvedNetwork(network).session();
        when(endpoint.session()).thenReturn(sess);
        // 使用正式 RS 会话，磁盘拒收余量；不手工绑定任务。
        when(network.insertItem(any(), anyInt(), any())).thenAnswer(c ->
                RefinedStorageOutputReception.insertItem(network, c.getArgument(0), c.getArgument(1),
                        c.getArgument(2), (stack, count) -> stack.copyWithCount(count)));
        try (var s = TaskOutputReception.open()) {
            var op = new OperationLifecycle(delegate, s);
            assertTrue(startReserved(op, 4));
            ItemStack iron = ingot(1);
            assertEquals(1, network.insertItem(iron, 5, Action.SIMULATE).getCount());
            assertEquals(0, s.received(TaskOutputReception.resource(iron)));
            furnace.setItem(2, iron.copyWithCount(2));
            assertEquals(CraftPhase.WORKING, delegate.machineOperation().observe(level).phase());
            assertEquals(2, furnace.getItem(2).getCount());
            delegate.outputSource().transferAvailable(level);
            delegate.outputSource().transferAvailable(level);
            assertEquals(2, s.received(TaskOutputReception.resource(iron)));
            assertEquals(1, network.insertItem(iron, 3, Action.PERFORM).getCount());
            assertPhase(CraftPhase.WORKING, 1);
            furnace.setItem(0, ItemStack.EMPTY);
            assertPhase(CraftPhase.WORKING, 2);
            assertPhase(CraftPhase.DONE, 3);
            assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
            assertEquals(4, s.drainStacks().get(0).getCount());
            // 已关闭批次不能在重复结算时移走后来放入机器的物品。
            furnace.setItem(2, iron.copy());
            assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
            delegate.outputSource().transferAvailable(level);
            assertEquals(1, furnace.getItem(2).getCount());
            assertTrue(s.drainStacks().isEmpty());
            assertEquals(2, network.insertItem(iron, 2, Action.PERFORM).getCount());
            op.cleanup(player);
            assertTrue(s.closed());
        }
    }

    private static ItemStack ingot(int count) { return new ItemStack(Items.IRON_INGOT, count); }
    private static ItemStack ore(int count) { return new ItemStack(Items.IRON_ORE, count); }
    private static Object[] kindConstants() { return RsiTestKit.findField(VanillaMachineBatchDelegate.class, "kind").getType().getEnumConstants(); }

    private void withBound(long coalStock, Consumer<TaskOutputReception.Session> body) {
        stock(coalStock);
        try (var s = TaskOutputReception.open()) { delegate.bindProduction(s.writer()); body.accept(s); }
    }
    private void assertPhase(CraftPhase expected, long tick) { assertEquals(expected, observe(tick)); }
    private void assertDrainedAll(TaskOutputReception.Session s, int count) { assertEquals(count, s.drainStacks().get(0).getCount()); assertTrue(s.drainStacks().isEmpty()); }
    private void assertFinalEmpty(TaskOutputReception.Session s) { assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty()); assertTrue(s.drainStacks().isEmpty()); }
    private void verifyCoalExtracted(long amount) { verify(endpoint).extractExact(eq(player), argThat(s -> s.is(Items.COAL)), eq(amount), eq(false)); }
    private CraftPhase observe(long tick) { when(level.getGameTime()).thenReturn(tick); return new OperationLifecycle(delegate).poll(level).phase(); }

    private StorageSnapshot stock(long amount) {
        StorageSnapshot snapshot = new StorageSnapshot(BACKEND, amount == 0 ? List.of()
                : List.of(new StoredItem(StorageItemKey.fromItemStack(BACKEND, new ItemStack(Items.COAL)), amount)));
        when(endpoint.snapshot(player)).thenReturn(StorageSnapshotResult.success(snapshot));
        return snapshot;
    }

    private boolean start(int operations) { return delegate.startBufferedOperation(player, delegate.inputBufferPlan(operations), mock(ExtractionLedger.class)); }
    private boolean startReserved(OperationLifecycle op, int count) {
        return op.start(OperationStartContext.chainReserved(player, mock(ExtractionLedger.class),
                delegate.materialPlan(), List.of(new ReservedMaterial("slot:0", ore(count))), delegate.inputBufferPlan(count)));
    }

    private static final class TestFurnace extends FurnaceBlockEntity implements AbstractFurnaceAccessor, FurnaceOutputHook {
        private int progress;
        private Runnable onInputInserted, afterCooking;
        private TestFurnace() { super(POS, Blocks.FURNACE.defaultBlockState()); }
        @Override public void setItem(int slot, ItemStack stack) {
            super.setItem(slot, stack);
            if (slot == 0 && !stack.isEmpty() && onInputInserted != null) onInputInserted.run();
        }
        @Override public int rsi$getCookingProgress() { return progress; }
        @Override public int rsi$getCookingTotalTime() { return 200; }
        @Override public int rsi$callGetBurnDuration(ItemStack stack) { return stack.is(Items.COAL) ? 1600 : 0; }
        @Override public void rsi$setAfterCooking(Runnable listener) { afterCooking = listener; }
    }
}
