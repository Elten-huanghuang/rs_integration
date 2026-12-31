package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftObservation;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.CaptureLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor.Observation;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor.StartStatus;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.OperationBudget;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.graph.OperationResourceCoordinator;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.CraftFailureCode;
import com.huanghuang.rsintegration.crafting.runtime.CraftNodeRuntime;
import com.huanghuang.rsintegration.crafting.runtime.ProgressWatchdog;
import com.huanghuang.rsintegration.crafting.runtime.RefinedStorageOutputReception;
import com.huanghuang.rsintegration.crafting.runtime.TerminationCoordinator;
import com.huanghuang.rsintegration.crafting.service.SlotOutputReception;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.ItemEntityAccessor;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CraftNodeRuntimeBufferedProgressTest extends BootstrapTest {
    private final AtomicLong tick = new AtomicLong();
    private ServerLevel level;
    private ServerPlayer player;
    private ItemEntity outputEntity;

    @BeforeAll
    static void initializeModRuntime() {
        RsiTestKit.initModConfigs();
    }

    @BeforeEach
    void createContextWithShortIdleTimeout() {
        RsiTestKit.initModConfigs();
        RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS.set(10);
        var env = RsiTestKit.mockEnv();
        level = env.level();
        player = env.player();
        when(env.server().getTickCount()).thenAnswer(c -> Math.toIntExact(tick.get()));
        when(level.getGameTime()).thenAnswer(c -> tick.get());
        outputEntity = mock(ItemEntity.class, withSettings().extraInterfaces(ItemEntityAccessor.class));
        when(outputEntity.position()).thenReturn(Vec3.ZERO);
    }

    @AfterEach
    void restoreConfig() {
        CraftOutputInterceptor.clearAll();
        RsiTestKit.initModConfigs();
    }

    @Test
    void graphSettlesConsumedMaterialsAfterReturnedSlotMismatch() {
        var expected = new ItemStack(Items.DIAMOND, 8);
        var wrong = new ItemStack(Items.EMERALD);
        var returned = new ArrayList<ItemStack>();
        var slotOutput = new SlotOutputReception();
        IBatchDelegate delegate = new BufferedDelegate() {
            @Override public ItemStack getExpectedOutput() { return null; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public CraftObservation observe(ServerLevel current) { return new CraftObservation(CraftPhase.DONE); }
            @Override public OperationOutputSource outputSource() {
                return p -> {
                    var accepted = new ArrayList<ItemStack>();
                    slotOutput.receive(List.of(wrong, expected), getExpectedProduction(),
                            IBatchDelegate::matchesProducedItem, accepted::add, returned::add);
                    return slotOutput.finish(accepted, outputContract());
                };
            }
        };
        var runtime = new CraftNodeRuntime(new NodeId(0), "test:returned_slot_mismatch", delegate, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        attachDiamondOutput(runtime, 8);

        assertEquals(Observation.SUCCEEDED, runtime.observe());
        assertEquals(List.of(wrong), returned);
        var published = runtime.drainIncrementalOutputs();
        assertEquals(1, published.size());
        assertTrue(ItemStack.matches(expected, published.get(0).stack()));
        var settlements = new AtomicInteger();
        assertEquals(OperationExecutionKernel.CompletionResult.OUTPUT_SHORTAGE,
                runtime.completeOperation(runtime::operationOutputsComplete, settlements::incrementAndGet));
        assertEquals(1, settlements.get());
        assertTrue(runtime.outputShortageDetail().contains("got minecraft:emerald x1"));
    }

    @Test
    void mixedReceptionDispatchesNextBatchOnlyAfterSafeFinishAndCleanup() {
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(network.getLevel()).thenReturn(level);
        when(network.getPosition()).thenReturn(BlockPos.ZERO);
        when(network.canRun()).thenReturn(true);
        when(network.insertItem(any(), anyInt(), any())).thenAnswer(c ->
                RefinedStorageOutputReception.insertItem(network, c.getArgument(0), c.getArgument(1),
                        c.getArgument(2), ItemStack::copyWithCount));
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        List<TaskOutputReception.Batch> sessions = new ArrayList<>();
        List<Integer> dispatched = new ArrayList<>();
        var safelyFinished = new AtomicBoolean();
        var outputSlot = new AtomicInteger();
        var cleanups = new AtomicInteger();
        var group = groupOf("test_multi_batch_network_reception", "multi_batch_network_reception", 5, () -> new BufferedDelegate() {
            private int operations;
            private TaskOutputReception.Writer reception;
            @Override public void bindProduction(TaskOutputReception.Writer writer) { reception = writer; }
            @Override public int preferredParallelBatchSize(int total, int workers) { return 2; }
            @Override public void prepareGraphBatch(int count) { super.prepareGraphBatch(count); operations = count; }
            @Override public boolean start(OperationStartContext context) {
                assertEquals(dispatched.size(), cleanups.get(), "前批清理完成后才能再次派发");
                reception.bindTo(CraftStorageEndpoints.fromResolvedNetwork(network));
                reception.prepare(List.of(new TaskOutputReception.Demand("out", resource, 8L * operations, 8L * operations))).activate();
                sessions.add(reception.current());
                dispatched.add(operations);
                safelyFinished.set(false);
                return true;
            }
            @Override public ItemStack getExpectedOutput() { return null; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.incremental(c -> {
                    int extracted = outputSlot.getAndSet(0);
                    if (extracted > 0) reception.current().collect(resource, extracted);
                }, super.outputSource());
            }
            @Override public CraftObservation observe(ServerLevel current) {
                return new CraftObservation(safelyFinished.get() && reception.current().complete() ? CraftPhase.DONE : CraftPhase.WORKING);
            }
            @Override public void cleanup(ServerPlayer current) {
                assertTrue(safelyFinished.get());
                assertEquals(8L * operations, reception.current().received("out"));
                cleanups.incrementAndGet();
            }
        });
        try {
            startGroup(group);
            var runtime = runtime(group);
            attachDiamondOutput(runtime, 40);
            int published = 0, completed = 0;
            for (int batch = 0; batch < 3; batch++) {
                int operations = batch < 2 ? 2 : 1;
                var reception = sessions.get(batch);
                assertEquals(batch + 1, dispatched.size());
                assertEquals(0, reception.received("out"), "前批收货不能成为新批进度");
                safelyFinished.set(true);
                assertEquals(Observation.WORKING, tickObserve(runtime));
                assertEquals(completed, group.getCompletedOperations());
                safelyFinished.set(false);
                outputSlot.set(2);
                assertEquals(Observation.WORKING, tickObserve(runtime));
                published += drainCount(runtime);
                assertEquals(2, reception.received("out"));
                assertEquals(3, network.insertItem(new ItemStack(Items.DIAMOND), operations * 8 + 1, Action.PERFORM).getCount());
                assertEquals(Observation.WORKING, tickObserve(runtime));
                published += drainCount(runtime);
                assertEquals(completed, group.getCompletedOperations(), "收货齐全不能代替机器安全结束");
                assertEquals(batch + 1, dispatched.size());
                assertEquals(batch, cleanups.get());
                safelyFinished.set(true);
                assertEquals(batch == 2 ? Observation.SUCCEEDED : Observation.WORKING, tickObserve(runtime));
                completed += operations;
                assertEquals(completed, group.getCompletedOperations());
                assertTrue(reception.closed());
                assertEquals(batch + 1, cleanups.get());
                assertTrue(runtime.drainIncrementalOutputs().isEmpty(), "结算不能重复发布已移交实物");
            }
            assertEquals(List.of(2, 2, 1), dispatched);
            assertEquals(40, published);
            assertTrue(runtime.outputsComplete());
            assertEquals(1, network.insertItem(new ItemStack(Items.DIAMOND), 1, Action.PERFORM).getCount());
        } finally {
            group.machineOperation().recover(player, "test cleanup");
        }
    }

    @Test
    void parallelObservationReadsGroupStateAndRuntimePollsWorkerInOrder() {
        var calls = new ArrayList<String>();
        var group = groupOf("test_transfer_before_observe", "transfer_before_observe", 1, () -> new BufferedDelegate() {
            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.incremental(c -> calls.add("transfer"), super.outputSource());
            }
            @Override public void advance(ServerLevel current) { calls.add("advance"); }
            @Override public CraftObservation observe(ServerLevel current) {
                calls.add("observe");
                return new CraftObservation(CraftPhase.WORKING);
            }
            @Override public AABB getOutputCaptureRegion() { return null; }
        });
        startGroup(group);
        group.machineOperation().observe(level);
        assertTrue(calls.isEmpty());
        assertEquals(Observation.WORKING, tickObserve(runtime(group)));
        assertEquals(List.of("transfer", "advance", "observe"), calls);
        group.machineOperation().recover(player, "test cleanup");
    }

    @Test
    void cancellationRecoversUndrainedCollectedResourcesOnceAndClosesHolding() {
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        var recovered = new ArrayList<ItemStack>();
        var batch = new AtomicReference<TaskOutputReception.Batch>();
        var group = receptionGroup("test_received_output_cancel", "received_output_cancel", resource, batch, null);
        startGroup(group);
        var runtime = runtime(group);
        runtime.setChainContext(recovered, player);
        assertEquals(5, batch.get().collect(resource, 5));
        runtime.cleanupFailure();
        assertEquals(5, sumCounts(recovered));
        runtime.cleanupFailure();
        assertEquals(5, sumCounts(recovered));
        assertTrue(batch.get().closed());
    }

    @Test
    void partialCollectionsPublishIncrementallyOnceAndDoNotFinishABusyWorker() {
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        var finished = new AtomicBoolean();
        var batch = new AtomicReference<TaskOutputReception.Batch>();
        var group = receptionGroup("test_received_output_progress", "received_output_progress", resource, batch, finished);
        startGroup(group);
        var runtime = runtime(group);
        attachDiamondOutput(runtime, 8);
        assertEquals(5, batch.get().collect(resource, 5));
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(5, drainCount(runtime));
        batch.get().collect(resource, 3);
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(3, drainCount(runtime));
        assertEquals(0, group.getCompletedOperations());
        finished.set(true);
        assertEquals(Observation.SUCCEEDED, tickObserve(runtime));
        assertEquals(1, group.getCompletedOperations());
        assertTrue(runtime.drainIncrementalOutputs().isEmpty());
        assertTrue(runtime.outputsComplete());
        assertTrue(batch.get().closed());
    }

    @Test
    void malumRuntimeNbtCaptureSettlesAndStartsTheNextReservedOperation() {
        var group = groupOf("test_malum_runtime_nbt_capture", "malum:runtime_nbt_capture", 2, () -> new BufferedDelegate() {
            @Override public int preferredParallelBatchSize(int operations, int workers) { return 1; }
        });
        startGroup(group);
        var runtime = runtime(group);
        attachDiamondOutput(runtime, 16);

        for (int op = 0; op < 2; op++) {
            var captured = new ItemStack(Items.DIAMOND, 8);
            captured.getOrCreateTag().putInt("Damage", 0);
            captured.getOrCreateTag().putString("source", "center_" + op);
            produceOutput(captured);
            assertEquals(op == 0 ? Observation.WORKING : Observation.SUCCEEDED, tickObserve(runtime));
            assertEquals(op + 1, group.getCompletedOperations());
            assertEquals(op == 0 ? 1 : 0, group.getRunningOperations());
            var results = runtime.drainIncrementalOutputs().stream().map(NodeOutputAccumulator.Publication::stack).toList();
            assertEquals(1, results.size());
            assertEquals(8, results.get(0).getCount());
            assertEquals("center_" + op, results.get(0).getTag().getString("source"));
            assertTrue(runtime.drainIncrementalOutputs().isEmpty());
        }
    }

    @Test
    void completedWorkerMayReleaseItsMachineContextBeforeGraphPublishesOutput() {
        var contextValid = new AtomicBoolean(true);
        var cleanups = new AtomicInteger();
        var group = groupOf("test_completed_context_release", "completed_context_release", 1, () -> new BufferedDelegate() {
            @Override public boolean validateExecutionContext(ServerPlayer current) { return contextValid.get(); }
            @Override public void cleanup(ServerPlayer current) { cleanups.incrementAndGet(); contextValid.set(false); }
        });
        startGroup(group);
        var runtime = runtime(group);
        attachDiamondOutput(runtime, 8);
        produceOutput();

        assertEquals(Observation.SUCCEEDED, runtime.observe());
        assertFalse(contextValid.get());
        assertEquals(1, cleanups.get());
        assertEquals(1, group.getCompletedOperations());
        assertEquals(8, drainCount(runtime));
        assertTrue(runtime.drainIncrementalOutputs().isEmpty());
        runtime.cleanupFailure();
        assertEquals(1, cleanups.get());
    }

    @Test
    void invalidWorkerContextIsRejectedBeforeOutputCollectionAndFinishCleanup() {
        var contextValid = new AtomicBoolean(true);
        var collections = new AtomicInteger();
        var cleanups = new AtomicInteger();
        var group = groupOf("test_invalid_context_before_settlement", "invalid_context_before_settlement", 1, () -> new BufferedDelegate() {
            @Override public boolean validateExecutionContext(ServerPlayer current) { return contextValid.get(); }
            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.single(c -> { collections.incrementAndGet(); return ItemStack.EMPTY; }, outputContract());
            }
            @Override public void cleanup(ServerPlayer current) { cleanups.incrementAndGet(); }
        });
        startGroup(group);
        var runtime = runtime(group);
        contextValid.set(false);
        produceOutput();

        assertEquals(Observation.FAILED, runtime.observe());
        assertEquals(0, collections.get());
        assertEquals(0, cleanups.get());
        assertEquals(0, group.getCompletedOperations());
        assertEquals(8, sumCounts(runtime.drainSettledResults()));
        assertTrue(runtime.drainSettledResults().isEmpty());
    }

    @Test
    void defaultWindowUsesNativeCapacityBeyond256() {
        assertEquals(0, RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.get());
        var group = groupOf("test_native_capacity", "native_capacity", 50_000_000, () -> new BufferedDelegate() {
            @Override public int preferredParallelBatchSize(int operations, int workers) { return 4096; }
        });
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(4096, group.getRunningOperations());
        assertEquals(50_000_000, group.getTotalOperations());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void partialRecoveryProofIsSpentOnceAcrossInitialVirtualAndProducerInputs() {
        var group = groupOf("test_mixed_recovery", "mixed_recovery", 128, () -> new BufferedDelegate() {
            @Override public List<ItemStack> failureRecoveredInputs() { return List.of(new ItemStack(Items.IRON_INGOT, 35)); }
        });
        var source = new Pool().add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 10)
                .add(Origin.VIRTUAL, new ItemStack(Items.IRON_INGOT), 20)
                .add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 98);
        group.setCountedOperationMaterials(new CountedOperationMaterials.Builder(128, 1)
                .add(group.materialPlan().entries().get(0), source).build());
        assertTrue(group.machineOperation().start(OperationStartContext.chainReserved(player,
                mock(ExtractionLedger.class), MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertEquals(64, group.getRunningOperations());
        group.machineOperation().recover(player, "partial recovery");
        assertEquals(10, sumCounts(group.failureRecoveredInputs()));
        assertEquals(20, sumCounts(group.drainRecoveredVirtualInputs()));
        assertEquals(5, sumCounts(group.failureRecoveredProducerInputs()));
        assertEquals(64, sumCounts(group.drainQueuedProducerMaterialsForRecovery()));
        group.machineOperation().recover(player, "repeated cancellation");
        assertTrue(group.drainRecoveredVirtualInputs().isEmpty());
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completedBatchIsExcludedFromRecoveryAfterCancellationOrFailure(boolean failed) {
        var failure = new AtomicBoolean();
        var group = groupOf("test_settled_recovery_" + failed, "settled_recovery", 129, () -> new BufferedDelegate() {
            @Override public CraftObservation observe(ServerLevel current) {
                return new CraftObservation(failure.get() ? CraftPhase.FAILED : CraftPhase.WORKING);
            }
            @Override public List<ItemStack> failureRecoveredInputs() {
                return List.of(new ItemStack(Items.IRON_INGOT, 64));
            }
        });
        var ledger = mock(ExtractionLedger.class);
        var source = new Pool().add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 64)
                .add(Origin.VIRTUAL, new ItemStack(Items.IRON_INGOT), 20)
                .add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 45);
        group.setCountedOperationMaterials(new CountedOperationMaterials.Builder(129, 1)
                .add(group.materialPlan().entries().get(0), source).build());
        assertTrue(group.machineOperation().start(OperationStartContext.chainReserved(
                player, ledger, MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        var runtime = runtime(group);
        produceOutput(new ItemStack(Items.DIAMOND, 64 * 8));
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(64, group.getCompletedOperations());
        assertEquals(64, group.getRunningOperations());
        if (failed) {
            failure.set(true);
            assertEquals(Observation.FAILED, tickObserve(runtime));
        }
        group.machineOperation().recover(player, "完成首批后取消或失败");
        assertTrue(group.failureRecoveredInputs().isEmpty(), "已结算的初始投入不能占用恢复证明");
        assertEquals(20, sumCounts(group.drainRecoveredVirtualInputs()));
        assertEquals(44, sumCounts(group.failureRecoveredProducerInputs()));
        assertEquals(1, sumCounts(group.drainQueuedProducerMaterialsForRecovery()));
        var settled = stackLists();
        verify(ledger).releaseCommittedEntries(settled.capture());
        assertEquals(64, sumCounts(settled.getValue()));
        group.machineOperation().recover(player, "重复清理");
        assertTrue(group.drainRecoveredVirtualInputs().isEmpty());
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
    }

    @Test
    void retryingNextBatchKeepsItsMaterialsQueuedUntilItStarts() {
        var blocked = new AtomicBoolean();
        var starts = new AtomicInteger();
        var group = groupOf("test_compact_retry_materials", "compact_retry_materials", 129, () -> new BufferedDelegate() {
            @Override public PreparationResult prepare(ServerPlayer p, ResourceLocation recipe,
                    ResourceLocation dimension, BlockPos pos) {
                return blocked.get() ? PreparationResult.retry("机器暂忙") : PreparationResult.ready();
            }
            @Override public boolean start(OperationStartContext context) { starts.incrementAndGet(); return true; }
            @Override public List<ItemStack> failureRecoveredInputs() {
                return List.of(new ItemStack(Items.IRON_INGOT, 64));
            }
        });
        startBulkGroup(group, mock(ExtractionLedger.class), true);
        var runtime = runtime(group);
        blocked.set(true);
        produceOutput(new ItemStack(Items.DIAMOND, 64 * 8));
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(64, group.getCompletedOperations());
        assertEquals(0, group.getRunningOperations());
        assertEquals(1, starts.get());
        blocked.set(false);
        for (int i = 0; i < 100 && starts.get() == 1; i++) {
            assertEquals(Observation.WORKING, tickObserve(runtime));
        }
        assertEquals(2, starts.get());
        assertEquals(64, group.getRunningOperations());
        group.machineOperation().recover(player, "重试启动后取消");
        assertEquals(64, sumCounts(group.failureRecoveredProducerInputs()));
        assertEquals(1, sumCounts(group.drainQueuedProducerMaterialsForRecovery()));
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
    }

    @Test
    void missingRecoveryAccountingDoesNotEraseAnotherWorkersProofOrRefundUnknownInputs() {
        var created = new AtomicInteger();
        var type = BatchDelegateRegistry.register("test_incomplete_recovery", new String[0], new String[0], new String[0], () -> {
            boolean audited = created.getAndIncrement() == 0;
            return new BufferedDelegate() {
                @Override public List<ItemStack> failureRecoveredInputs() {
                    return audited ? List.of(new ItemStack(Items.IRON_INGOT, 7)) : null;
                }
            };
        });
        var machines = List.of(
                new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test"),
                new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO.east(), type, "test"));
        var group = new ParallelCraftGroup(machines, type, id("incomplete_recovery"), player, 128);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(128, group.getRunningOperations());
        group.machineOperation().recover(player, "partially audited cleanup");
        assertEquals(7, sumCounts(group.failureRecoveredInputs()));
        assertTrue(group.failureRecoveredProducerInputs().isEmpty());
    }

    @Test
    void optionalWindowRestrictsOnlyTheNativeBatchAndKeepsTheOrderQuantity() {
        RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.set(8);
        var group = createGroup(50_000_000);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(8, group.getRunningOperations());
        assertEquals(50_000_000, group.getTotalOperations());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void cancellingLargeOrdersClassifiesQuantitiesWithoutExpandingEachOperation() {
        var group = createGroup(50_000_000);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        var coordinator = new TerminationCoordinator(UUID.randomUUID(), TerminationCoordinator.Cause.CANCELLED, "quantity audit");
        runtime(group).classifyTermination(coordinator);
        coordinator.classify(TerminationCoordinator.OperationState.SETTLED, 3_000_000_000L);
        assertEquals(64, coordinator.report().inFlightOperations());
        assertEquals(49_999_936, coordinator.report().preStartOperations());
        assertEquals(3_000_000_000L, coordinator.report().settledOperations());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void graphReservationUsesDeclaredPartitionWhenIdenticalInputsOccupySparseSlots() {
        var spec = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
        var plan = new MaterialPlan(List.of(
                new MaterialPlan.Entry("tip", spec, MaterialPlan.Allocation.SUPPLEMENTAL, 4),
                new MaterialPlan.Entry("base", spec, MaterialPlan.Allocation.GRAPH, 0)));
        var group = mock(ParallelCraftGroup.class);
        when(group.machineOperation()).thenReturn(mock(MachineOperation.class));
        when(group.materialPlan()).thenReturn(plan);
        when(group.getChildCount()).thenReturn(1);
        when(group.getMaterialOperations()).thenReturn(1);
        when(group.materialBuilder()).thenReturn(new CountedOperationMaterials.Builder(1, 1));
        var produced = new ItemStack(Items.IRON_INGOT);
        produced.getOrCreateTag().putString("source", "graph");
        var key = MaterialKey.of(produced);
        var producer = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0));
        var broker = new MaterialBroker();
        broker.publish(producer, key, 1);
        var token = broker.reserve(new NodeId(1), List.of(new MaterialBroker.Request(producer, key, 1)));
        var ledger = mock(ExtractionLedger.class);
        when(ledger.reserveExactAcrossNetworkAndInventory(any(), eq(1), isNull(), eq(player)))
                .thenReturn(new ItemStack(Items.IRON_INGOT));
        try (var sources = mockStatic(MaterialSources.class)) {
            sources.when(() -> MaterialSources.listAllAvailable(player, null))
                    .thenReturn(Map.of(new StackKey(Items.IRON_INGOT, null), 1L));
            assertNotNull(reserveMaterials(group, broker, ledger, token));
        }
        var captured = ArgumentCaptor.forClass(CountedOperationMaterials.class);
        verify(group).setCountedOperationMaterials(captured.capture());
        var slots = OperationStartContext.chainReserved(player, ledger, plan, captured.getValue().batchMaterials(0, 0, 1), null).inputSlots();
        assertEquals("graph", slots.get(0).getTag().getString("source"));
        assertTrue(slots.get(1).isEmpty());
        assertTrue(slots.get(4).is(Items.IRON_INGOT));
        assertFalse(slots.get(4).hasTag());
    }

    @Test
    void graphReservationEntryUsesOnePhysicalReservationForFiftyMillionOperations() {
        int operations = 50_000_000;
        var group = createGroup(operations);
        var broker = new MaterialBroker();
        var iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var source = new MaterialSource.InitialPool(iron);
        broker.publish(source, iron, operations);
        var token = broker.reserve(new NodeId(0), List.of(new MaterialBroker.Request(source, iron, operations)));
        var ledger = mock(ExtractionLedger.class);
        var reservationCalls = new AtomicInteger();
        when(ledger.reserveExactAcrossNetworkAndInventory(any(ItemStack.class), anyInt(), isNull(), eq(player)))
                .thenAnswer(c -> {
                    assertEquals(1, reservationCalls.incrementAndGet(), "同质批量不能逐次预留");
                    return ((ItemStack) c.getArgument(0)).copyWithCount(c.getArgument(1));
                });
        assertNotNull(reserveMaterials(group, broker, ledger, token));
        assertTrue(group.usesCountedOperationMaterials());
        verify(ledger).reserveExactAcrossNetworkAndInventory(any(ItemStack.class), eq(operations), isNull(), eq(player));
        assertEquals(operations, broker.heldBy(new NodeId(0)));
        group.releasePreparationResources();
    }

    @Test
    void compactPlanExecutesSeveralWorkerBatchesAndSettlesOnlyTheirQuantities() {
        int operations = 129;
        var group = createGroup(operations);
        var ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        var runtime = runtime(group);
        for (int i = 0; i < operations; i++) {
            produceOutput();
            assertEquals(i + 1 == operations ? Observation.SUCCEEDED : Observation.WORKING, tickObserve(runtime));
        }
        var settled = stackLists();
        verify(ledger, times(3)).releaseCommittedEntries(settled.capture());
        assertEquals(List.of(64, 64, 1), settled.getAllValues().stream().map(CraftNodeRuntimeBufferedProgressTest::sumCounts).toList());
        assertEquals(operations, group.getCompletedOperations());
    }

    @ParameterizedTest
    @CsvSource({"4, false, 4", "0, false, 1", "4, true, 1"})
    void workerUsesActualBufferCapacityOrStartsOneOperationWithoutBuffer(
            int capacity, boolean mismatchedEntry, int expectedBatch) {
        int operations = 8;
        List<Integer> startedAmounts = new ArrayList<>();
        List<Boolean> bufferedStarts = new ArrayList<>();
        ModType type = BatchDelegateRegistry.register("test_buffer_capacity_" + capacity + "_" + mismatchedEntry,
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public int preferredParallelBatchSize(int total, int workers) { return 8; }
                    @Override public boolean supportsInputBuffer() { return true; }
                    @Override public InputBufferPlan inputBufferPlan(int requested) {
                        int count = Math.min(requested, capacity);
                        if (count == 0) return InputBufferPlan.none();
                        String id = mismatchedEntry ? "unbound" : "slot:0";
                        return new InputBufferPlan(count, List.of(new InputBufferPlan.InputSlot(
                                id, 0, new ItemStack(Items.IRON_INGOT, count), 1,
                                InputConsumption.consumed())), List.of());
                    }
                    @Override public boolean start(OperationStartContext context) {
                        startedAmounts.add(context.inputSlots().get(0).getCount());
                        bufferedStarts.add(context.buffered());
                        return true;
                    }
                });
        var machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        var group = new ParallelCraftGroup(List.of(machine), type,
                ResourceLocation.parse("test:buffer_capacity"), player, operations);
        var ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);

        assertEquals(expectedBatch, group.getRunningOperations());
        var runtime = runtime(group);
        for (int i = 0; i < operations; i++) {
            produceOutput();
            tick.incrementAndGet();
            assertEquals(i + 1 == operations ? ConcurrentNodeExecutor.Observation.SUCCEEDED
                    : ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        }
        int batches = operations / expectedBatch;
        assertEquals(Collections.nCopies(batches, expectedBatch), startedAmounts);
        assertEquals(Collections.nCopies(batches, expectedBatch > 1), bufferedStarts);
        assertEquals(operations, group.getCompletedOperations());
        var settled = stackLists();
        verify(ledger, times(batches)).releaseCommittedEntries(settled.capture());
        assertEquals(startedAmounts, settled.getAllValues().stream()
                .map(stacks -> stacks.stream().mapToInt(ItemStack::getCount).sum()).toList());
    }

    @Test
    void fiftyMillionCompactOperationsStartWithoutExpandingAndRefundOnlyQueuedInputs() {
        int operations = 50_000_000;
        var group = createGroup(operations);
        var ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        assertEquals(64, group.getRunningOperations());
        group.stopDispatch();
        group.refundQueuedBulkMaterials(player);
        group.refundQueuedBulkMaterials(player);
        var refunded = stackLists();
        verify(ledger).refundCommittedMaterials(refunded.capture(), isNull(), eq(player));
        assertEquals(operations - 64, sumCounts(refunded.getValue()));
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void compactProducerRecoveryExcludesRunningBatchAndCannotRepeat() {
        var group = createGroup(129);
        startBulkGroup(group, mock(ExtractionLedger.class), true);
        produceOutput();
        produceOutput();
        group.stopDispatch();
        assertEquals(65, sumCounts(group.drainQueuedProducerMaterialsForRecovery()));
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
        group.machineOperation().recover(player, "test cancellation");
        assertEquals(16, sumCounts(group.drainSettledResults()));
    }

    @Test
    void rejectedCompactBatchRecoversOnlyUncompletedInputs() {
        var group = groupOf("test_rejected_compact", "rejected_compact", 129, () -> new BufferedDelegate() {
            @Override public boolean start(OperationStartContext context) { produceOutput(); return false; }
        });
        var ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        assertTrue(group.isDraining());
        group.refundQueuedBulkMaterials(player);
        var refunded = stackLists();
        verify(ledger).refundCommittedMaterials(refunded.capture(), isNull(), eq(player));
        assertEquals(65, sumCounts(refunded.getValue()), "接口调用后未确认恢复的 63 份投入不能直接退款");
        var settled = stackLists();
        verify(ledger).releaseCommittedEntries(settled.capture());
        assertEquals(1, settled.getValue().get(0).getCount());
        assertEquals(8, sumCounts(group.drainSettledResults()));
        group.machineOperation().recover(player, "test rejection");
        assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
        group.machineOperation().recover(player, "repeated rejection");
        assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void safeRejectionReturnsInputsByOriginButThrownStartDoesNot(boolean throwsOnStart) {
        var bow = new ItemStack(Items.BOW);
        bow.getOrCreateTag().putString("source", "previous_step");
        var shard = new ItemStack(Items.AMETHYST_SHARD);
        var group = groupOf("test_rejected_unchanged_" + throwsOnStart, "rejected_unchanged", 1, () -> new BufferedDelegate() {
            @Override public MaterialPlan materialPlan() {
                return MaterialPlan.graphSlots(List.of(
                        new IngredientSpec(Ingredient.of(Items.BOW), 1),
                        new IngredientSpec(Ingredient.of(Items.AMETHYST_SHARD), 1)));
            }
            @Override public ItemStack getExpectedOutput() { return null; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public boolean rejectedStartLeavesInputsUntouched() { return true; }
            @Override public boolean start(OperationStartContext context) {
                if (throwsOnStart) throw new IllegalStateException("test start exception");
                return false;
            }
        });
        var ledger = mock(ExtractionLedger.class);
        var entries = group.materialPlan().entries();
        group.setCountedOperationMaterials(new CountedOperationMaterials.Builder(1, 1)
                .add(entries.get(0), new Pool().add(Origin.PRODUCER, List.of(bow)))
                .add(entries.get(1), new Pool().add(Origin.INITIAL, List.of(shard))).build());
        assertTrue(group.machineOperation().start(OperationStartContext.chainReserved(
                player, ledger, MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertTrue(group.isDraining());
        assertEquals(0, group.getCompletedOperations());

        group.refundQueuedBulkMaterials(player);
        group.refundQueuedBulkMaterials(player);
        var producerRefund = group.drainQueuedProducerMaterialsForRecovery();
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
        if (throwsOnStart) {
            verify(ledger, times(0)).refundCommittedMaterials(any(), any(), any());
            assertTrue(producerRefund.isEmpty());
        } else {
            var initialRefund = stackLists();
            verify(ledger).refundCommittedMaterials(initialRefund.capture(), isNull(), eq(player));
            assertEquals(1, initialRefund.getValue().size());
            assertTrue(ItemStack.matches(shard, initialRefund.getValue().get(0)));
            assertEquals(1, producerRefund.size());
            assertTrue(ItemStack.matches(bow, producerRefund.get(0)));
        }
        group.machineOperation().recover(player, "test rejection");
        if (throwsOnStart) assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
    }

    @Test
    void incrementalNativeOutputsKeepLongBufferedOrderAlive() {
        int operations = 1024;
        var group = startGroup(operations);
        var runtime = runtime(group);
        for (int op = 0; op < operations; op++) {
            produceOutput();
            var result = tickObserve(runtime);
            assertTrue(runtime.consumeProgressSignal());
            if (op + 1 == operations) {
                assertEquals(Observation.SUCCEEDED, result);
            } else {
                assertEquals(Observation.WORKING, result);
                assertEquals(0, runtime.waitTicks());
                assertEquals(Observation.WORKING, tickObserve(runtime));
                assertFalse(runtime.consumeProgressSignal());
            }
            if (op < 63) assertEquals(0, group.getCompletedOperations(), "子批次尚未完成时，也必须观察到每一轮实际产物");
        }
        assertTrue(tick.get() > timeoutTicks());
        assertEquals(operations, runtime.completedOperations());
    }

    @Test
    void parallelWorkerKeepsCatalystUntilItsWholeBufferedOrderCompletes() {
        int operations = 129;
        var inventory = new ItemStackHandler(1);
        var collections = new AtomicInteger();
        var delegate = new BufferedDelegate() {
            @Override public MaterialPlan materialPlan() { return catalystPlan(); }
            @Override public boolean supportsReusableBatchAggregation() { return true; }
            @Override public boolean start(OperationStartContext ctx) {
                if (inventory.getStackInSlot(0).isEmpty()) inventory.setStackInSlot(0, ctx.inputSlots().get(0).copy());
                return true;
            }
            @Override public List<ItemStack> collectReusableMaterials(ServerPlayer p) {
                collections.incrementAndGet();
                var catalyst = inventory.extractItem(0, 1, false);
                return catalyst.isEmpty() ? List.of() : List.of(catalyst);
            }
        };
        var group = startCatalystGroup("test_buffered_catalyst_return", "catalyst", operations, () -> delegate, s -> {});
        var node = new NodeId(0);
        var runtime = runtime(group);
        runtime.attachOutputs(new NodeOutputAccumulator(List.of(
                OutputDeclaration.item(new OutputPortId(node, 0), MaterialKey.of(new ItemStack(Items.DIAMOND)), operations * 8L, OutputKind.PRIMARY),
                OutputDeclaration.item(new OutputPortId(node, 1), MaterialKey.of(new ItemStack(Items.STICK)), 1, OutputKind.CATALYST_RETURN,
                        1, 1, OutputProbability.guaranteed(), false, new InputPortId(node, 0)))));
        for (int i = 1; i <= operations; i++) {
            produceOutput();
            assertEquals(i == operations ? Observation.SUCCEEDED : Observation.WORKING, tickObserve(runtime));
            runtime.drainIncrementalOutputs();
            if (i < operations) {
                assertEquals(0, collections.get());
                assertEquals(1, inventory.getStackInSlot(0).getCount());
            }
        }
        assertEquals(1, collections.get());
        assertTrue(inventory.getStackInSlot(0).isEmpty());
        assertTrue(runtime.outputsComplete());
        assertTrue(runtime.drainIncrementalOutputs().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void freshWorkerDelegatesTransferTheirActualCatalystOrStopWithoutLosingIt(boolean rejectHandoff) {
        int operations = 129;
        var created = new AtomicInteger();
        var starts = new AtomicInteger();
        var handoffs = new AtomicInteger();
        var returned = new ArrayList<ItemStack>();
        class OwnedCatalystDelegate extends BufferedDelegate {
            final boolean first = created.getAndIncrement() == 0;
            ItemStack held = ItemStack.EMPTY;
            boolean finished;
            @Override public MaterialPlan materialPlan() { return catalystPlan(); }
            @Override public boolean supportsReusableBatchAggregation() { return true; }
            @Override public boolean start(OperationStartContext ctx) {
                assertFalse(finished, "已经结束的操作实例不能再次启动");
                if (first) held = ctx.inputSlots().get(0).copy();
                if (held.isEmpty()) return false;
                starts.incrementAndGet();
                return true;
            }
            @Override public void cleanup(ServerPlayer p) { assertFalse(finished); finished = true; }
            @Override public boolean transferReusableMaterialsTo(IBatchDelegate successor) {
                assertTrue(finished);
                handoffs.incrementAndGet();
                if (rejectHandoff) return false;
                var next = (OwnedCatalystDelegate) successor;
                assertTrue(next.held.isEmpty());
                next.held = held;
                held = ItemStack.EMPTY;
                return true;
            }
            @Override public List<ItemStack> collectReusableMaterials(ServerPlayer p) {
                if (held.isEmpty()) return List.of();
                var actual = List.of(held);
                returned.add(held);
                held = ItemStack.EMPTY;
                return actual;
            }
            @Override public void releaseReusableMaterials(ServerPlayer p) { collectReusableMaterials(p); }
        }
        var group = startCatalystGroup("test_fresh_catalyst_" + rejectHandoff, "fresh_catalyst", operations,
                OwnedCatalystDelegate::new, s -> s.getOrCreateTag().putString("owner", "only-real-catalyst"));
        var runtime = runtime(group);
        int completed = rejectHandoff ? 64 : operations;
        for (int i = 1; i <= completed; i++) {
            produceOutput();
            var expected = i == completed ? (rejectHandoff ? Observation.FAILED : Observation.SUCCEEDED) : Observation.WORKING;
            assertEquals(expected, tickObserve(runtime));
            if (i < completed) assertTrue(returned.isEmpty());
        }
        if (rejectHandoff) runtime.cleanupFailure();
        assertEquals(rejectHandoff ? 2 : 3, created.get());
        assertEquals(rejectHandoff ? 1 : 3, starts.get());
        assertEquals(rejectHandoff ? 1 : 2, handoffs.get());
        assertEquals(completed, group.getCompletedOperations());
        assertEquals(1, returned.size());
        assertEquals("only-real-catalyst", returned.get(0).getTag().getString("owner"));
        assertEquals(1, returned.get(0).getCount());
        assertEquals(0, group.getRunningOperations());
    }

    @Test
    void machineWorkWithoutOutputsKeepsNodeAndChainAliveThenStallsNormally() {
        var work = new AtomicLong();
        IBatchDelegate delegate = new BufferedDelegate() {
            @Override public CraftObservation observe(ServerLevel c) {
                return new CraftObservation(CraftPhase.WORKING).withCompletedWork(work.get());
            }
        };
        var runtime = new CraftNodeRuntime(new NodeId(0), "test:long_work", delegate, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        var chainWatchdog = new ProgressWatchdog(timeoutTicks());
        for (int elapsed = 0; elapsed < timeoutTicks() * 3; elapsed++) {
            work.incrementAndGet();
            assertEquals(Observation.WORKING, runtime.observe());
            assertTrue(runtime.consumeProgressSignal());
            chainWatchdog.markProgress();
            assertFalse(chainWatchdog.tick());
        }
        long maximum = work.get();
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            work.set(idle % 2 == 0 ? 0L : maximum);
            assertEquals(Observation.WORKING, runtime.observe());
            assertFalse(runtime.consumeProgressSignal());
        }
        assertEquals(Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
    }

    @Test
    void parallelWorkerWorkIsForwardedBeforeAnyOutputAndResetForTheNextOperation() {
        var work = new AtomicLong();
        var group = groupOf("test_machine_work_progress", "long_work", 2, () -> new BufferedDelegate() {
            @Override public int preferredParallelBatchSize(int operations, int workers) { return 1; }
            @Override public CraftObservation observe(ServerLevel c) {
                return new CraftObservation(CraftPhase.WORKING).withCompletedWork(work.get());
            }
        });
        startGroup(group);
        var runtime = runtime(group);
        for (int elapsed = 0; elapsed < timeoutTicks() * 3; elapsed++) {
            work.incrementAndGet();
            assertEquals(Observation.WORKING, tickObserve(runtime));
            assertTrue(runtime.consumeProgressSignal());
            assertEquals(0, group.getCompletedOperations());
        }
        produceOutput();
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(1, group.getCompletedOperations());
        assertTrue(runtime.consumeProgressSignal());
        work.set(1L);
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertTrue(runtime.consumeProgressSignal());
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            assertEquals(Observation.WORKING, tickObserve(runtime));
            assertFalse(runtime.consumeProgressSignal());
        }
        assertEquals(Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
    }

    @Test
    void repeatedSnapshotWithoutNewOutputStillTimesOut() {
        var runtime = runtime(startGroup(129));
        produceOutput();
        assertEquals(Observation.WORKING, runtime.observe());
        assertTrue(runtime.consumeProgressSignal());
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            assertEquals(Observation.WORKING, tickObserve(runtime));
            assertFalse(runtime.consumeProgressSignal());
        }
        assertEquals(Observation.FAILED, tickObserve(runtime));
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
    }

    @Test
    void leasedMachineQueueOutlivesStartDeadlineAndStillTimesOutAfterARealStall() {
        var group = createGroup(129);
        var leases = new MachineLeaseRegistry();
        var machine = new MachineLeaseRegistry.MachineKey(Level.OVERWORLD.location(), BlockPos.ZERO, "test_buffered_progress");
        var lease = leases.tryAcquire(machine, new OperationId(UUID.randomUUID(), new NodeId(1), 0));
        group.setMachineLeases(leases);
        group.setOperationKernel(new OperationExecutionKernel(new OperationResourceCoordinator(
                        leases, new CaptureLeaseRegistry(), new OperationBudget(1, 10_000))),
                UUID.randomUUID(), new NodeId(0), new OperationBudget(1, 10_000));
        startGroup(group);
        var runtime = runtime(group);

        for (int elapsed = 0; elapsed <= 1200; elapsed++) {
            assertEquals(Observation.WORKING, tickObserve(runtime));
            assertTrue(group.isWaitingForLeasedMachine());
            assertFalse(runtime.consumeProgressSignal());
            assertEquals(0, group.getRunningOperations());
        }
        assertTrue(leases.release(lease));
        tick.addAndGet(20);
        assertEquals(Observation.WORKING, runtime.observe());
        assertFalse(group.isWaitingForLeasedMachine());
        assertTrue(group.getRunningOperations() > 0);
        produceOutput();
        assertEquals(Observation.WORKING, tickObserve(runtime));
        assertTrue(runtime.consumeProgressSignal());
        for (int idle = 0; idle < timeoutTicks(); idle++) assertEquals(Observation.WORKING, tickObserve(runtime));
        assertEquals(Observation.FAILED, tickObserve(runtime));
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
        assertEquals(0, leases.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 129})
    void virtualGraphWorkerStartsAndCompletesWithoutPhysicalMachineLeases(int operations) {
        var starts = new AtomicInteger();
        var machines = new MachineLeaseRegistry();
        var captures = new CaptureLeaseRegistry();
        int expectedStarts = (operations + 63) / 64;
        var globalBudget = new OperationBudget(1, expectedStarts);
        var craftBudget = new OperationBudget(1, expectedStarts);
        var type = BatchDelegateRegistry.registerVirtual("test_virtual_operation_resources", new String[0], () -> new BufferedDelegate() {
            @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.virtualTransaction(); }
            @Override public boolean start(OperationStartContext ctx) {
                starts.incrementAndGet();
                assertEquals(1, craftBudget.active());
                assertEquals(1, globalBudget.active());
                assertEquals(0, machines.size());
                return true;
            }
            @Override public CraftObservation observe(ServerLevel lvl) { return new CraftObservation(CraftPhase.DONE); }
            @Override public ItemStack getExpectedOutput() { return ItemStack.EMPTY; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public OperationOutputSource outputSource() {
                return p -> OperationOutputSource.Handoff.physical(
                        List.of(new ItemStack(Items.DIAMOND, getExpectedProduction().count())), outputContract());
            }
        });
        var machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        var group = new ParallelCraftGroup(List.of(machine), type, id("malum:void_favor/malignant_lead"), player, operations);
        group.setOperationKernel(new OperationExecutionKernel(new OperationResourceCoordinator(
                machines, captures, globalBudget)), UUID.randomUUID(), new NodeId(5), craftBudget);
        startGroup(group);

        CraftObservation observation = null;
        for (int i = 0; i < expectedStarts + 1; i++) {
            tick.incrementAndGet();
            observation = new OperationLifecycle(group).poll(level);
            if (observation.phase() == CraftPhase.DONE) break;
        }
        assertNotNull(observation);
        assertEquals(CraftPhase.DONE, observation.phase());
        assertEquals(operations, group.getCompletedOperations());
        assertEquals(expectedStarts, starts.get());
        assertEquals(expectedStarts, craftBudget.starts());
        assertEquals(expectedStarts, globalBudget.starts());
        assertEquals(0, craftBudget.active());
        assertEquals(0, globalBudget.active());
        assertEquals(0, machines.size());
        assertEquals(0, captures.size());
        assertEquals(operations * 8, sumCounts(group.outputSource().collectFinal(player).stacks()));
    }

    @Test
    void queueTimeDoesNotConsumeLaterMaterialRetryWindow() {
        var chain = new AsyncCraftChain(UUID.randomUUID(), player.getServer(), null, TestCraftGraphs.empty());
        String machineBusy = "所有已绑定机器都在忙碌、未加载或不可用";
        assertEquals(StartStatus.RETRY, retry(chain, machineBusy, Reason.MACHINE_BUSY));
        tick.set(1000);
        assertEquals(StartStatus.RETRY, retry(chain, machineBusy, Reason.MACHINE_BUSY));
        assertEquals(StartStatus.RETRY, retry(chain, "missing material", Reason.WAITING_MATERIALS));
        tick.set(1600);
        assertEquals(StartStatus.RETRY, retry(chain, "missing material", Reason.WAITING_MATERIALS));
        tick.set(1601);
        assertEquals(StartStatus.FAILED, retry(chain, "missing material", Reason.WAITING_MATERIALS));
    }

    // ── Local Builders & Fixtures ──

    private static StartStatus retry(AsyncCraftChain chain, String detail, Reason reason) {
        return RsiTestKit.<ConcurrentNodeExecutor.StartResult>call(
                chain, "graphRetry", new NodeId(0), detail, List.of(), reason).status();
    }

    private Object reserveMaterials(ParallelCraftGroup group, MaterialBroker broker,
            ExtractionLedger ledger, MaterialBroker.ReservationToken token) {
        var chain = new AsyncCraftChain(UUID.randomUUID(), player.getServer(), null, TestCraftGraphs.empty());
        RsiTestKit.setField(chain, "graphMaterials", broker);
        return RsiTestKit.call(chain, "reserveCountedOperationMaterials", group, player, ledger, token);
    }

    private static int timeoutTicks() { return RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS.get() * 20; }
    private static int sumCounts(List<ItemStack> stacks) { return stacks.stream().mapToInt(ItemStack::getCount).sum(); }
    private static int drainCount(CraftNodeRuntime rt) { return rt.drainIncrementalOutputs().stream().mapToInt(o -> o.stack().getCount()).sum(); }
    private Observation tickObserve(CraftNodeRuntime rt) { tick.incrementAndGet(); return rt.observe(); }

    private static void attachDiamondOutput(CraftNodeRuntime rt, long count) {
        rt.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                new OutputPortId(new NodeId(0), 0), MaterialKey.of(new ItemStack(Items.DIAMOND)), count, OutputKind.PRIMARY))));
    }

    private static MaterialPlan catalystPlan() {
        return MaterialPlan.graphSlots(List.of(
                new IngredientSpec(Ingredient.of(Items.STICK), 1, DemandRole.CATALYST),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)));
    }

    private CraftNodeRuntime runtime(ParallelCraftGroup group) {
        var runtime = new CraftNodeRuntime(new NodeId(0), "malum:spirit_crucible/large_order", group, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        return runtime;
    }

    private void produceOutput() { produceOutput(new ItemStack(Items.DIAMOND, 8)); }

    private void produceOutput(ItemStack stack) {
        when(outputEntity.getItem()).thenReturn(stack);
        var event = new EntityJoinLevelEvent(outputEntity, level);
        CraftOutputInterceptor.onEntityJoin(event);
        assertTrue(event.isCanceled());
    }

    private ParallelCraftGroup groupOf(String typeName, String recipeId, int operations, Supplier<IBatchDelegate> factory) {
        var type = BatchDelegateRegistry.register(typeName, new String[0], new String[0], new String[0], factory);
        var machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        return new ParallelCraftGroup(List.of(machine), type, id(recipeId), player, operations);
    }

    private ParallelCraftGroup receptionGroup(String typeName, String recipeId, IntegrationResourceKey resource,
            AtomicReference<TaskOutputReception.Batch> batch, AtomicBoolean finished) {
        return groupOf(typeName, recipeId, 1, () -> new BufferedDelegate() {
            @Override public boolean start(OperationStartContext ctx) { batch.get().activate(); return true; }
            @Override public void bindProduction(TaskOutputReception.Writer writer) {
                batch.set(writer.prepare(List.of(new TaskOutputReception.Demand("out", resource, 8, 8))));
            }
            @Override public ItemStack getExpectedOutput() { return null; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public CraftObservation observe(ServerLevel c) {
                return new CraftObservation(finished != null && finished.get() ? CraftPhase.DONE : CraftPhase.WORKING);
            }
        });
    }

    private ParallelCraftGroup startCatalystGroup(String typeName, String recipeId, int operations,
            Supplier<IBatchDelegate> factory, Consumer<ItemStack> tagCatalyst) {
        var group = groupOf(typeName, recipeId, operations, factory);
        group.setReservationTokens(Collections.nCopies(operations, mock(ExtractionLedger.ReservationToken.class)));
        group.setVirtualDebits(Collections.nCopies(operations, List.of()));
        var materials = new ArrayList<ItemStack>(operations * 2);
        for (int i = 0; i < operations; i++) {
            var catalyst = new ItemStack(Items.STICK);
            tagCatalyst.accept(catalyst);
            materials.add(catalyst);
            materials.add(new ItemStack(Items.IRON_INGOT));
        }
        assertTrue(group.machineOperation().start(OperationStartContext.repeatedChainReserved(
                player, mock(ExtractionLedger.class), group.materialPlan(), operations, materials)));
        return group;
    }

    private ParallelCraftGroup startGroup(int operations) {
        var group = createGroup(operations);
        startGroup(group);
        return group;
    }

    private ParallelCraftGroup createGroup(int operations) {
        return groupOf("test_buffered_progress", "buffered", operations, BufferedDelegate::new);
    }

    private void startGroup(ParallelCraftGroup group) {
        int operations = group.getTotalOperations();
        group.setReservationTokens(Collections.nCopies(operations, mock(ExtractionLedger.ReservationToken.class)));
        group.setVirtualDebits(Collections.nCopies(operations, List.of()));
        var materials = Collections.nCopies(operations, new ItemStack(Items.IRON_INGOT));
        assertTrue(group.machineOperation().start(OperationStartContext.repeatedChainReserved(
                player, mock(ExtractionLedger.class), group.materialPlan(), operations, materials)));
    }

    private void startBulkGroup(ParallelCraftGroup group, ExtractionLedger ledger, boolean producer) {
        var pool = List.of(new ItemStack(Items.IRON_INGOT, group.getTotalOperations()));
        var source = new Pool().add(producer ? Origin.PRODUCER : Origin.INITIAL, pool);
        var builder = new CountedOperationMaterials.Builder(group.getTotalOperations(), group.getChildCount());
        for (var spec : group.materialPlan().entries()) builder.add(spec, source);
        group.setCountedOperationMaterials(builder.build());
        assertTrue(group.machineOperation().start(OperationStartContext.chainReserved(
                player, ledger, MaterialPlan.none(), List.of(), InputBufferPlan.none())));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<List<ItemStack>> stackLists() {
        return ArgumentCaptor.forClass((Class) List.class);
    }

    private static class BufferedDelegate implements IBatchDelegate, MachineOperation {
        private int batchSize = 1;
        @Override public MachineOperation machineOperation() { return this; }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation id, ResourceLocation dim, BlockPos pos) { return true; }
        @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1))); }
        @Override public int preferredParallelBatchSize(int operations, int workers) { return 64; }
        @Override public void prepareGraphBatch(int executions) { batchSize = executions; }
        @Override public boolean start(OperationStartContext context) { return true; }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(CraftPhase.WORKING); }
        @Override public ItemStack getExpectedOutput() { return new ItemStack(Items.DIAMOND, 8); }
        @Override public ExpectedProduction getExpectedProduction() { return new ExpectedProduction(new ItemStack(Items.DIAMOND), 8 * batchSize); }
        @Override public AABB getOutputCaptureRegion() { return new AABB(BlockPos.ZERO).inflate(3); }
        @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }
        @Override public void recover(ServerPlayer player, String reason) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }
}
