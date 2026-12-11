package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OperationResourceCoordinator;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.CraftFailureCode;
import com.huanghuang.rsintegration.crafting.runtime.CraftNodeRuntime;
import com.huanghuang.rsintegration.crafting.runtime.ProgressWatchdog;
import com.huanghuang.rsintegration.crafting.runtime.TerminationCoordinator;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.service.SlotOutputReception;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.CaptureLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.OperationBudget;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.ItemEntityAccessor;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.crafting.runtime.RefinedStorageOutputReception;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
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
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.ArgumentCaptor;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;

class CraftNodeRuntimeBufferedProgressTest extends BootstrapTest {
    @Test
    void graphSettlesConsumedMaterialsAfterReturnedSlotMismatch() {
        ItemStack expected = new ItemStack(Items.DIAMOND, 8);
        ItemStack wrong = new ItemStack(Items.EMERALD);
        var returned = new ArrayList<ItemStack>();
        var slotOutput = new SlotOutputReception();
        IBatchDelegate delegate = new BufferedDelegate() {
            @Override public ItemStack getExpectedOutput() { return null; }
            @Override public AABB getOutputCaptureRegion() { return null; }
            @Override public CraftObservation observe(ServerLevel current) { return new CraftObservation(CraftPhase.DONE); }
            @Override public OperationOutputSource outputSource() {
                return player -> {
                    var accepted = new ArrayList<ItemStack>();
                    slotOutput.receive(List.of(wrong, expected), getExpectedProduction(),
                            IBatchDelegate::matchesProducedItem, accepted::add, returned::add);
                    return slotOutput.finish(accepted, outputContract());
                };
            }
        };
        var nodeId = new NodeId(0);
        var runtime = new CraftNodeRuntime(nodeId, "test:returned_slot_mismatch", delegate, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        runtime.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                new OutputPortId(nodeId, 0), MaterialKey.of(expected), 8, OutputKind.PRIMARY))));

        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, runtime.observe());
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
        when(network.insertItem(any(), anyInt(), any())).thenAnswer(call ->
                RefinedStorageOutputReception.insertItem(network, call.getArgument(0), call.getArgument(1),
                        call.getArgument(2), (stack, count) -> stack.copyWithCount(count)));
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        List<TaskOutputReception.Batch> sessions = new ArrayList<>();
        List<Integer> dispatched = new ArrayList<>();
        AtomicBoolean safelyFinished = new AtomicBoolean();
        AtomicInteger outputSlot = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        ModType type = BatchDelegateRegistry.register("test_multi_batch_network_reception",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    private int operations;
                    private TaskOutputReception.Writer reception;
                    @Override public void bindProduction(TaskOutputReception.Writer writer) { reception = writer; }
                    @Override public int preferredParallelBatchSize(int total, int workers) { return 2; }
                    @Override public void prepareGraphBatch(int count) {
                        super.prepareGraphBatch(count);
                        operations = count;
                    }
                    @Override public boolean start(OperationStartContext context) {
                        assertEquals(dispatched.size(), cleanups.get(), "前批清理完成后才能再次派发");
                        reception.bindTo(CraftStorageEndpoints.fromResolvedNetwork(network));
                        reception.prepare(List.of(new TaskOutputReception.Demand("out", resource,
                                8L * operations, 8L * operations))).activate();
                        sessions.add(reception.current());
                        dispatched.add(operations);
                        safelyFinished.set(false);
                        return true;
                    }
                    @Override public ItemStack getExpectedOutput() { return null; }
                    @Override public AABB getOutputCaptureRegion() { return null; }
                    @Override public OperationOutputSource outputSource() {
                        return OperationOutputSource.incremental(current -> {
                        int extracted = outputSlot.getAndSet(0);
                        if (extracted > 0) reception.current().collect(resource, extracted);
                        }, super.outputSource());
                    }
                    @Override public CraftObservation observe(ServerLevel current) {
                        return new CraftObservation(safelyFinished.get() && reception.current().complete()
                                ? CraftPhase.DONE : CraftPhase.WORKING);
                    }
                    @Override public void cleanup(ServerPlayer current) {
                        assertTrue(safelyFinished.get());
                        assertEquals(8L * operations, reception.current().received("out"));
                        cleanups.incrementAndGet();
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "multi_batch_network_reception"), player, 5);
        try {
            startGroup(group);
            CraftNodeRuntime runtime = runtime(group);
            runtime.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                    new OutputPortId(new NodeId(0), 0), MaterialKey.of(new ItemStack(Items.DIAMOND)),
                    40, OutputKind.PRIMARY))));
            int published = 0;
            int completed = 0;
            for (int batch = 0; batch < 3; batch++) {
                int operations = batch < 2 ? 2 : 1;
                var reception = sessions.get(batch);
                assertEquals(batch + 1, dispatched.size());
                assertEquals(0, reception.received("out"), "前批收货不能成为新批进度");
                // 机器先报告可安全结束，但缺货时仍不得完成本批。
                safelyFinished.set(true);
                tick.incrementAndGet();
                assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
                assertEquals(completed, group.getCompletedOperations());
                safelyFinished.set(false);
                outputSlot.set(2);
                tick.incrementAndGet();
                assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
                published += runtime.drainIncrementalOutputs().stream().mapToInt(p -> p.stack().getCount()).sum();
                assertEquals(2, reception.received("out"));
                assertEquals(3, network.insertItem(new ItemStack(Items.DIAMOND),
                        operations * 8 + 1, Action.PERFORM).getCount());
                tick.incrementAndGet();
                assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
                published += runtime.drainIncrementalOutputs().stream().mapToInt(p -> p.stack().getCount()).sum();
                assertEquals(completed, group.getCompletedOperations(), "收货齐全不能代替机器安全结束");
                assertEquals(batch + 1, dispatched.size());
                assertEquals(batch, cleanups.get());
                safelyFinished.set(true);
                tick.incrementAndGet();
                assertEquals(batch == 2 ? ConcurrentNodeExecutor.Observation.SUCCEEDED
                        : ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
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
        List<String> calls = new ArrayList<>();
        ModType type = BatchDelegateRegistry.register("test_transfer_before_observe", new String[0], new String[0],
                new String[0], () -> new BufferedDelegate() {
                    @Override public OperationOutputSource outputSource() {
                        return OperationOutputSource.incremental(current -> { calls.add("transfer"); }, super.outputSource()); }
                    @Override public void advance(ServerLevel current) { calls.add("advance"); }
                    @Override public CraftObservation observe(ServerLevel current) {
                        calls.add("observe");
                        return new CraftObservation(CraftPhase.WORKING);
                    }
                    @Override public AABB getOutputCaptureRegion() { return null; }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "transfer_before_observe"), player, 1);
        startGroup(group);
        group.machineOperation().observe(level);
        assertTrue(calls.isEmpty());
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime(group).observe());
        assertEquals(List.of("transfer", "advance", "observe"), calls);
        group.machineOperation().recover(player, "test cleanup");
    }

    @Test
    void cancellationRecoversUndrainedCollectedResourcesOnceAndClosesHolding() {
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        List<ItemStack> recovered = new ArrayList<>();
        var batch = new AtomicReference<TaskOutputReception.Batch>();
        {
            ModType type = BatchDelegateRegistry.register("test_received_output_cancel", new String[0], new String[0],
                    new String[0], () -> new BufferedDelegate() {
                        @Override public boolean start(OperationStartContext context) {
                            batch.get().activate();
                            return true;
                        }
                        @Override public void bindProduction(TaskOutputReception.Writer writer) {
                            batch.set(writer.prepare(List.of(new TaskOutputReception.Demand("out", resource, 8, 8))));
                        }
                        @Override public ItemStack getExpectedOutput() { return null; }
                        @Override public AABB getOutputCaptureRegion() { return null; }
                    });
            BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
            ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                    new ResourceLocation("test", "received_output_cancel"), player, 1);
            startGroup(group);
            CraftNodeRuntime runtime = runtime(group);
            runtime.setChainContext(recovered, player);
            assertEquals(5, batch.get().collect(resource, 5));
            runtime.cleanupFailure();
            assertEquals(5, recovered.stream().mapToInt(ItemStack::getCount).sum());
            runtime.cleanupFailure();
            assertEquals(5, recovered.stream().mapToInt(ItemStack::getCount).sum());
            assertTrue(batch.get().closed());
        }
    }

    @Test
    void partialCollectionsPublishIncrementallyOnceAndDoNotFinishABusyWorker() {
        var resource = TaskOutputReception.resource(new ItemStack(Items.DIAMOND));
        AtomicBoolean finished = new AtomicBoolean();
        var batch = new AtomicReference<TaskOutputReception.Batch>();
        {
            ModType type = BatchDelegateRegistry.register("test_received_output_progress", new String[0], new String[0],
                    new String[0], () -> new BufferedDelegate() {
                        @Override public boolean start(OperationStartContext context) {
                            batch.get().activate();
                            return true;
                        }
                        @Override public void bindProduction(TaskOutputReception.Writer writer) {
                            batch.set(writer.prepare(List.of(new TaskOutputReception.Demand("out", resource, 8, 8))));
                        }
                        @Override public ItemStack getExpectedOutput() { return null; }
                        @Override public AABB getOutputCaptureRegion() { return null; }
                        @Override public CraftObservation observe(ServerLevel current) { return new CraftObservation(finished.get() ? CraftPhase.DONE : CraftPhase.WORKING); }
                    });
            BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
            ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                    new ResourceLocation("test", "received_output_progress"), player, 1);
            startGroup(group);
            CraftNodeRuntime runtime = runtime(group);
            runtime.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                    new OutputPortId(new NodeId(0), 0), MaterialKey.of(new ItemStack(Items.DIAMOND)),
                    8, OutputKind.PRIMARY))));
            assertEquals(5, batch.get().collect(resource, 5));
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertEquals(5, runtime.drainIncrementalOutputs().stream()
                    .mapToInt(output -> output.stack().getCount()).sum());
            batch.get().collect(resource, 3);
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertEquals(3, runtime.drainIncrementalOutputs().stream()
                    .mapToInt(output -> output.stack().getCount()).sum());
            assertEquals(0, group.getCompletedOperations());
            finished.set(true);
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, runtime.observe());
            assertEquals(1, group.getCompletedOperations());
            assertTrue(runtime.drainIncrementalOutputs().isEmpty());
            assertTrue(runtime.outputsComplete());
            assertTrue(batch.get().closed());
        }
    }

    @Test
    void malumRuntimeNbtCaptureSettlesAndStartsTheNextReservedOperation() {
        ModType type = BatchDelegateRegistry.register("test_malum_runtime_nbt_capture",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public int preferredParallelBatchSize(int operations, int workers) {
                        return 1;
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("malum", "runtime_nbt_capture"), player, 2);
        startGroup(group);
        CraftNodeRuntime runtime = runtime(group);

        runtime.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                new OutputPortId(new NodeId(0), 0),
                MaterialKey.of(new ItemStack(Items.DIAMOND)), 16, OutputKind.PRIMARY))));

        for (int operation = 0; operation < 2; operation++) {
            ItemStack captured = new ItemStack(Items.DIAMOND, 8);
            captured.getOrCreateTag().putInt("Damage", 0);
            captured.getOrCreateTag().putString("source", "center_" + operation);
            when(outputEntity.getItem()).thenReturn(captured);
            EntityJoinLevelEvent event = new EntityJoinLevelEvent(outputEntity, level);
            CraftOutputInterceptor.onEntityJoin(event);
            assertTrue(event.isCanceled());

            tick.incrementAndGet();
            assertEquals(operation == 0 ? ConcurrentNodeExecutor.Observation.WORKING
                    : ConcurrentNodeExecutor.Observation.SUCCEEDED, runtime.observe());
            assertEquals(operation + 1, group.getCompletedOperations());
            assertEquals(operation == 0 ? 1 : 0, group.getRunningOperations());
            List<ItemStack> results = runtime.drainIncrementalOutputs().stream()
                    .map(NodeOutputAccumulator.Publication::stack).toList();
            assertEquals(1, results.size());
            assertEquals(8, results.get(0).getCount());
            assertEquals("center_" + operation, results.get(0).getTag().getString("source"));
            assertTrue(runtime.drainIncrementalOutputs().isEmpty());
        }
    }

    @Test
    void completedWorkerMayReleaseItsMachineContextBeforeGraphPublishesOutput() {
        AtomicBoolean contextValid = new AtomicBoolean(true);
        AtomicInteger cleanups = new AtomicInteger();
        ModType type = BatchDelegateRegistry.register("test_completed_context_release",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public boolean validateExecutionContext(ServerPlayer current) {
                        return contextValid.get();
                    }

                    @Override public void cleanup(ServerPlayer current) {
                        cleanups.incrementAndGet();
                        contextValid.set(false);
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "completed_context_release"), player, 1);
        startGroup(group);
        CraftNodeRuntime runtime = runtime(group);
        runtime.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(
                new OutputPortId(new NodeId(0), 0),
                MaterialKey.of(new ItemStack(Items.DIAMOND)), 8, OutputKind.PRIMARY))));
        produceOutput();

        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, runtime.observe());
        assertFalse(contextValid.get());
        assertEquals(1, cleanups.get());
        assertEquals(1, group.getCompletedOperations());
        assertEquals(8, runtime.drainIncrementalOutputs().stream()
                .mapToInt(output -> output.stack().getCount()).sum());
        assertTrue(runtime.drainIncrementalOutputs().isEmpty());
        runtime.cleanupFailure();
        assertEquals(1, cleanups.get());
    }

    @Test
    void invalidWorkerContextIsRejectedBeforeOutputCollectionAndFinishCleanup() {
        AtomicBoolean contextValid = new AtomicBoolean(true);
        AtomicInteger collections = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        ModType type = BatchDelegateRegistry.register("test_invalid_context_before_settlement",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public boolean validateExecutionContext(ServerPlayer current) {
                        return contextValid.get();
                    }

                    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(current -> { collections.incrementAndGet();
                        return ItemStack.EMPTY; }, outputContract()); }

                    @Override public void cleanup(ServerPlayer current) {
                        cleanups.incrementAndGet();
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "invalid_context_before_settlement"), player, 1);
        startGroup(group);
        CraftNodeRuntime runtime = runtime(group);
        contextValid.set(false);
        produceOutput();

        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, runtime.observe());
        assertEquals(0, collections.get());
        assertEquals(0, cleanups.get());
        assertEquals(0, group.getCompletedOperations());
        assertEquals(8, runtime.drainSettledResults().stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(runtime.drainSettledResults().isEmpty());
    }

    @Test
    void defaultWindowUsesNativeCapacityBeyond256() {
        assertEquals(0, RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.get());
        ModType type = BatchDelegateRegistry.register("test_native_capacity",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public int preferredParallelBatchSize(int operations, int workers) {
                        return 4096;
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "native_capacity"), player, 50_000_000);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(4096, group.getRunningOperations());
        assertEquals(50_000_000, group.getTotalOperations());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void partialRecoveryProofIsSpentOnceAcrossInitialVirtualAndProducerInputs() {
        ModType type = BatchDelegateRegistry.register("test_mixed_recovery",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public List<ItemStack> failureRecoveredInputs() {
                        return List.of(new ItemStack(Items.IRON_INGOT, 35));
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "mixed_recovery"), player, 128);
        Pool source = new Pool().add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 10)
                .add(Origin.VIRTUAL, new ItemStack(Items.IRON_INGOT), 20)
                .add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 98);
        group.setCountedOperationMaterials(new CountedOperationMaterials.Builder(128, 1)
                .add(group.materialPlan().entries().get(0), source).build());
        assertTrue(group.machineOperation().start(OperationStartContext.chainReserved(player,
                mock(ExtractionLedger.class), MaterialPlan.none(), List.of(), InputBufferPlan.none())));
        assertEquals(64, group.getRunningOperations());
        group.machineOperation().recover(player, "partial recovery");
        assertEquals(10, group.failureRecoveredInputs().stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(20, group.drainRecoveredVirtualInputs().stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(5, group.failureRecoveredProducerInputs().stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(64, group.drainQueuedProducerMaterialsForRecovery().stream().mapToInt(ItemStack::getCount).sum());
        group.machineOperation().recover(player, "repeated cancellation");
        assertTrue(group.drainRecoveredVirtualInputs().isEmpty());
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
    }

    @Test
    void missingRecoveryAccountingDoesNotEraseAnotherWorkersProofOrRefundUnknownInputs() {
        AtomicInteger created = new AtomicInteger();
        ModType type = BatchDelegateRegistry.register("test_incomplete_recovery",
                new String[0], new String[0], new String[0], () -> {
                    boolean audited = created.getAndIncrement() == 0;
                    return new BufferedDelegate() {
                        @Override public List<ItemStack> failureRecoveredInputs() {
                            return audited ? List.of(new ItemStack(Items.IRON_INGOT, 7)) : null;
                        }
                    };
                });
        List<BoundMachine> machines = List.of(
                new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test"),
                new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO.east(), type, "test"));
        ParallelCraftGroup group = new ParallelCraftGroup(machines, type,
                new ResourceLocation("test", "incomplete_recovery"), player, 128);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(128, group.getRunningOperations());
        group.machineOperation().recover(player, "partially audited cleanup");
        assertEquals(7, group.failureRecoveredInputs().stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(group.failureRecoveredProducerInputs().isEmpty());
    }

    @Test
    void optionalWindowRestrictsOnlyTheNativeBatchAndKeepsTheOrderQuantity() {
        RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW.set(8);
        ParallelCraftGroup group = createGroup(50_000_000);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        assertEquals(8, group.getRunningOperations());
        assertEquals(50_000_000, group.getTotalOperations());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void cancellingLargeOrdersClassifiesQuantitiesWithoutExpandingEachOperation() {
        ParallelCraftGroup group = createGroup(50_000_000);
        startBulkGroup(group, mock(ExtractionLedger.class), false);
        TerminationCoordinator coordinator = new TerminationCoordinator(UUID.randomUUID(),
                TerminationCoordinator.Cause.CANCELLED, "quantity audit");
        runtime(group).classifyTermination(coordinator);
        coordinator.classify(TerminationCoordinator.OperationState.SETTLED, 3_000_000_000L);
        assertEquals(64, coordinator.report().inFlightOperations());
        assertEquals(49_999_936, coordinator.report().preStartOperations());
        assertEquals(3_000_000_000L, coordinator.report().settledOperations());
        group.machineOperation().recover(player, "test cancellation");
    }
    @Test
    void graphReservationUsesDeclaredPartitionWhenIdenticalInputsOccupySparseSlots() throws Exception {
        var spec = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
        var plan = new MaterialPlan(List.of(
                new MaterialPlan.Entry("tip", spec, MaterialPlan.Allocation.SUPPLEMENTAL, 4),
                new MaterialPlan.Entry("base", spec, MaterialPlan.Allocation.GRAPH, 0)));
        var group = mock(ParallelCraftGroup.class);
        when(group.machineOperation()).thenReturn(mock(MachineOperation.class));
        when(group.materialPlan()).thenReturn(plan);
        when(group.getChildCount()).thenReturn(1);
        when(group.getMaterialOperations()).thenReturn(1);
        var produced = new ItemStack(Items.IRON_INGOT);
        produced.getOrCreateTag().putString("source", "graph");
        var key = MaterialKey.of(produced);
        var producer = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0));
        var broker = new MaterialBroker();
        broker.publish(producer, key, 1);
        var token = broker.reserve(new NodeId(1), List.of(new MaterialBroker.Request(producer, key, 1)));
        var chain = new AsyncCraftChain(UUID.randomUUID(), player.getServer(), null, TestCraftGraphs.empty());
        var field = AsyncCraftChain.class.getDeclaredField("graphMaterials");
        field.setAccessible(true);
        field.set(chain, broker);
        var ledger = mock(ExtractionLedger.class);
        when(ledger.reserveExactAcrossNetworkAndInventory(any(), eq(1), isNull(), eq(player)))
                .thenReturn(new ItemStack(Items.IRON_INGOT));
        Method reserve = AsyncCraftChain.class.getDeclaredMethod("reserveCountedOperationMaterials",
                ParallelCraftGroup.class, ServerPlayer.class, ExtractionLedger.class, MaterialBroker.ReservationToken.class);
        reserve.setAccessible(true);
        try (var sources = mockStatic(MaterialSources.class)) {
            sources.when(() -> MaterialSources.listAllAvailable(player, null))
                    .thenReturn(Map.of(new StackKey(Items.IRON_INGOT, null), 1L));
            assertNotNull(reserve.invoke(chain, group, player, ledger, token));
        }
        var captured = ArgumentCaptor.forClass(CountedOperationMaterials.class);
        verify(group).setCountedOperationMaterials(captured.capture());
        var reserved = captured.getValue().batchMaterials(0, 0, 1);
        var slots = OperationStartContext.chainReserved(player, ledger, plan, reserved, null).inputSlots();
        assertEquals("graph", slots.get(0).getTag().getString("source"));
        assertTrue(slots.get(1).isEmpty());
        assertTrue(slots.get(4).is(Items.IRON_INGOT));
        assertFalse(slots.get(4).hasTag());
    }

    @Test
    void graphReservationEntryUsesOnePhysicalReservationForFiftyMillionOperations() throws Exception {
        int operations = 50_000_000;
        ParallelCraftGroup group = createGroup(operations);
        MaterialBroker broker = new MaterialBroker();
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var source = new MaterialSource.InitialPool(iron);
        broker.publish(source, iron, operations);
        var token = broker.reserve(new NodeId(0), List.of(new MaterialBroker.Request(source, iron, operations)));
        AsyncCraftChain chain = new AsyncCraftChain(UUID.randomUUID(), player.getServer(), null, TestCraftGraphs.empty());
        Field materials = AsyncCraftChain.class.getDeclaredField("graphMaterials");
        materials.setAccessible(true);
        materials.set(chain, broker);
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        AtomicInteger reservationCalls = new AtomicInteger();
        when(ledger.reserveExactAcrossNetworkAndInventory(any(ItemStack.class), anyInt(), isNull(), eq(player)))
                .thenAnswer(call -> {
                    assertEquals(1, reservationCalls.incrementAndGet(), "同质批量不能逐次预留");
                    return ((ItemStack) call.getArgument(0)).copyWithCount(call.getArgument(1));
                });
        Method reserve = AsyncCraftChain.class.getDeclaredMethod("reserveCountedOperationMaterials",
                ParallelCraftGroup.class, ServerPlayer.class,
                ExtractionLedger.class, MaterialBroker.ReservationToken.class);
        reserve.setAccessible(true);
        assertNotNull(reserve.invoke(chain, group, player, ledger, token));
        assertTrue(group.usesCountedOperationMaterials());
        verify(ledger).reserveExactAcrossNetworkAndInventory(any(ItemStack.class), eq(operations), isNull(), eq(player));
        assertEquals(operations, broker.heldBy(new NodeId(0)));
        group.releasePreparationResources();
    }

    @Test
    void compactPlanExecutesSeveralWorkerBatchesAndSettlesOnlyTheirQuantities() {
        int operations = 129;
        ParallelCraftGroup group = createGroup(operations);
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        CraftNodeRuntime runtime = runtime(group);
        for (int i = 0; i < operations; i++) {
            produceOutput();
            tick.incrementAndGet();
            assertEquals(i + 1 == operations ? ConcurrentNodeExecutor.Observation.SUCCEEDED
                    : ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        }
        ArgumentCaptor<List<ItemStack>> settled = stackLists();
        verify(ledger, times(3)).releaseCommittedEntries(settled.capture());
        assertEquals(List.of(64, 64, 1), settled.getAllValues().stream()
                .map(stacks -> stacks.stream().mapToInt(ItemStack::getCount).sum()).toList());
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
        ParallelCraftGroup group = createGroup(operations);
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        assertEquals(64, group.getRunningOperations());
        group.stopDispatch();
        group.refundQueuedBulkMaterials(player);
        group.refundQueuedBulkMaterials(player);
        ArgumentCaptor<List<ItemStack>> refunded = stackLists();
        verify(ledger).refundCommittedMaterials(refunded.capture(), isNull(), eq(player));
        assertEquals(operations - 64, refunded.getValue().stream().mapToInt(ItemStack::getCount).sum());
        group.machineOperation().recover(player, "test cancellation");
    }

    @Test
    void compactProducerRecoveryExcludesRunningBatchAndCannotRepeat() {
        ParallelCraftGroup group = createGroup(129);
        startBulkGroup(group, mock(ExtractionLedger.class), true);
        produceOutput();
        produceOutput();
        group.stopDispatch();
        var queued = group.drainQueuedProducerMaterialsForRecovery();
        assertEquals(65, queued.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(group.drainQueuedProducerMaterialsForRecovery().isEmpty());
        group.machineOperation().recover(player, "test cancellation");
        assertEquals(16, group.drainSettledResults().stream().mapToInt(ItemStack::getCount).sum());
    }

    @Test
    void rejectedCompactBatchRecoversOnlyUncompletedInputs() {
        ModType type = BatchDelegateRegistry.register("test_rejected_compact",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override public boolean start(OperationStartContext context) {
                        produceOutput();
                        return false;
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "rejected_compact"), player, 129);
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        startBulkGroup(group, ledger, false);
        assertTrue(group.isDraining());
        group.refundQueuedBulkMaterials(player);
        ArgumentCaptor<List<ItemStack>> refunded = stackLists();
        verify(ledger).refundCommittedMaterials(refunded.capture(), isNull(), eq(player));
        assertEquals(65, refunded.getValue().stream().mapToInt(ItemStack::getCount).sum(),
                "接口调用后未确认恢复的 63 份投入不能直接退款");
        ArgumentCaptor<List<ItemStack>> settled = stackLists();
        verify(ledger).releaseCommittedEntries(settled.capture());
        assertEquals(1, settled.getValue().get(0).getCount());
        assertEquals(8, group.drainSettledResults().stream().mapToInt(ItemStack::getCount).sum());
        group.machineOperation().recover(player, "test rejection");
        assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
        group.machineOperation().recover(player, "repeated rejection");
        assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void safeRejectionReturnsInputsByOriginButThrownStartDoesNot(boolean throwsOnStart) {
        ItemStack bow = new ItemStack(Items.BOW);
        bow.getOrCreateTag().putString("source", "previous_step");
        ItemStack shard = new ItemStack(Items.AMETHYST_SHARD);
        ModType type = BatchDelegateRegistry.register("test_rejected_unchanged_" + throwsOnStart,
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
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
        var machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        var group = new ParallelCraftGroup(List.of(machine), type,
                ResourceLocation.parse("test:rejected_unchanged"), player, 1);
        var ledger = mock(ExtractionLedger.class);
        var builder = new CountedOperationMaterials.Builder(1, 1);
        var entries = group.materialPlan().entries();
        builder.add(entries.get(0), new Pool().add(Origin.PRODUCER, List.of(bow)));
        builder.add(entries.get(1), new Pool().add(Origin.INITIAL, List.of(shard)));
        group.setCountedOperationMaterials(builder.build());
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
        if (throwsOnStart) {
            assertEquals(OperationExecutionKernel.TerminalClass.IN_FLIGHT, group.failureTerminalClass());
        }
    }

    private void startBulkGroup(ParallelCraftGroup group, ExtractionLedger ledger, boolean producer) {
        List<ItemStack> pool = List.of(new ItemStack(Items.IRON_INGOT, group.getTotalOperations()));
        Pool source = new Pool().add(producer ? Origin.PRODUCER : Origin.INITIAL, pool);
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

    private final AtomicLong tick = new AtomicLong();
    private ServerLevel level;
    private ServerPlayer player;
    private ItemEntity outputEntity;

    @BeforeAll
    static void initializeModRuntime() {
        resetConfig();
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @BeforeEach
    void createContextWithShortIdleTimeout() {
        resetConfig();
        RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS.set(10);
        MinecraftServer server = mock(MinecraftServer.class);
        level = mock(ServerLevel.class);
        player = mock(ServerPlayer.class);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(server.getTickCount()).thenAnswer(call -> Math.toIntExact(tick.get()));
        when(level.getGameTime()).thenAnswer(call -> tick.get());
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        outputEntity = mock(ItemEntity.class, withSettings().extraInterfaces(ItemEntityAccessor.class));
        when(outputEntity.position()).thenReturn(Vec3.ZERO);
    }

    @AfterEach
    void restoreConfig() {
        CraftOutputInterceptor.clearAll();
        resetConfig();
    }

    private static void resetConfig() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
    }

    @Test
    void incrementalNativeOutputsKeepLongBufferedOrderAlive() {
        int operations = 1024;
        ParallelCraftGroup group = startGroup(operations);
        CraftNodeRuntime runtime = runtime(group);

        for (int operation = 0; operation < operations; operation++) {
            produceOutput();
            tick.incrementAndGet();
            ConcurrentNodeExecutor.Observation result = runtime.observe();
            assertTrue(runtime.consumeProgressSignal());
            if (operation + 1 == operations) {
                assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, result);
            } else {
                assertEquals(ConcurrentNodeExecutor.Observation.WORKING, result);
                assertEquals(0, runtime.waitTicks());
                tick.incrementAndGet();
                assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
                assertFalse(runtime.consumeProgressSignal());
            }
            if (operation < 63) {
                assertEquals(0, group.getCompletedOperations(),
                        "子批次尚未完成时，也必须观察到每一轮实际产物");
            }
        }
        assertTrue(tick.get() > timeoutTicks());
        assertEquals(operations, runtime.completedOperations());
    }

    @Test
    void parallelWorkerKeepsCatalystUntilItsWholeBufferedOrderCompletes() {
        int operations = 129;
        ItemStackHandler inventory = new ItemStackHandler(1);
        AtomicInteger collections = new AtomicInteger();
        BufferedDelegate delegate = new BufferedDelegate() {
            @Override
            public MaterialPlan materialPlan() {
                return MaterialPlan.graphSlots(List.of(
                        new IngredientSpec(Ingredient.of(Items.STICK), 1, DemandRole.CATALYST),
                        new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)));
            }

            @Override
            public boolean supportsReusableBatchAggregation() {
                return true;
            }

            @Override
            public boolean start(OperationStartContext context) {
                if (inventory.getStackInSlot(0).isEmpty()) {
                    inventory.setStackInSlot(0, context.inputSlots().get(0).copy());
                }
                return true;
            }

            @Override
            public List<ItemStack> collectReusableMaterials(ServerPlayer player) {
                collections.incrementAndGet();
                ItemStack catalyst = inventory.extractItem(0, 1, false);
                return catalyst.isEmpty() ? List.of() : List.of(catalyst);
            }
        };
        ModType type = BatchDelegateRegistry.register("test_buffered_catalyst_return",
                new String[0], new String[0], new String[0], () -> delegate);
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(
                List.of(machine), type, new ResourceLocation("test", "catalyst"), player, operations);
        group.setReservationTokens(Collections.nCopies(
                operations, mock(ExtractionLedger.ReservationToken.class)));
        group.setVirtualDebits(Collections.nCopies(operations, List.of()));
        List<ItemStack> materials = new ArrayList<>();
        for (int i = 0; i < operations; i++) {
            materials.add(new ItemStack(Items.STICK));
            materials.add(new ItemStack(Items.IRON_INGOT));
        }
        assertTrue(group.machineOperation().start(OperationStartContext.repeatedChainReserved(
                player, mock(ExtractionLedger.class), group.materialPlan(),
                operations, materials)));
        NodeId node = new NodeId(0);
        CraftNodeRuntime runtime = runtime(group);
        runtime.attachOutputs(new NodeOutputAccumulator(List.of(
                OutputDeclaration.item(new OutputPortId(node, 0),
                        MaterialKey.of(new ItemStack(Items.DIAMOND)), operations * 8L, OutputKind.PRIMARY),
                OutputDeclaration.item(new OutputPortId(node, 1),
                        MaterialKey.of(new ItemStack(Items.STICK)), 1, OutputKind.CATALYST_RETURN,
                        1, 1, OutputProbability.guaranteed(), false, new InputPortId(node, 0)))));

        for (int i = 1; i <= operations; i++) {
            produceOutput();
            tick.incrementAndGet();
            assertEquals(i == operations ? ConcurrentNodeExecutor.Observation.SUCCEEDED
                    : ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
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
        AtomicInteger created = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger handoffs = new AtomicInteger();
        List<ItemStack> returned = new ArrayList<>();
        class OwnedCatalystDelegate extends BufferedDelegate {
            final boolean first = created.getAndIncrement() == 0;
            ItemStack held = ItemStack.EMPTY;
            boolean finished;

            @Override
            public MaterialPlan materialPlan() {
                return MaterialPlan.graphSlots(List.of(
                        new IngredientSpec(Ingredient.of(Items.STICK), 1, DemandRole.CATALYST),
                        new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)));
            }

            @Override
            public boolean supportsReusableBatchAggregation() {
                return true;
            }

            @Override
            public boolean start(OperationStartContext context) {
                assertFalse(finished, "已经结束的操作实例不能再次启动");
                if (first) held = context.inputSlots().get(0).copy();
                if (held.isEmpty()) return false;
                starts.incrementAndGet();
                return true;
            }

            @Override
            public void cleanup(ServerPlayer player) {
                assertFalse(finished);
                finished = true;
            }

            @Override
            public boolean transferReusableMaterialsTo(IBatchDelegate successor) {
                assertTrue(finished);
                handoffs.incrementAndGet();
                if (rejectHandoff) return false;
                OwnedCatalystDelegate next = (OwnedCatalystDelegate) successor;
                assertTrue(next.held.isEmpty());
                next.held = held;
                held = ItemStack.EMPTY;
                return true;
            }

            @Override
            public List<ItemStack> collectReusableMaterials(ServerPlayer player) {
                if (held.isEmpty()) return List.of();
                List<ItemStack> actual = List.of(held);
                returned.add(held);
                held = ItemStack.EMPTY;
                return actual;
            }

            @Override
            public void releaseReusableMaterials(ServerPlayer player) {
                collectReusableMaterials(player);
            }
        }
        ModType type = BatchDelegateRegistry.register("test_fresh_catalyst_" + rejectHandoff,
                new String[0], new String[0], new String[0], OwnedCatalystDelegate::new);
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(
                List.of(machine), type, new ResourceLocation("test", "fresh_catalyst"), player, operations);
        group.setReservationTokens(Collections.nCopies(
                operations, mock(ExtractionLedger.ReservationToken.class)));
        group.setVirtualDebits(Collections.nCopies(operations, List.of()));
        List<ItemStack> materials = new ArrayList<>();
        for (int i = 0; i < operations; i++) {
            ItemStack catalyst = new ItemStack(Items.STICK);
            catalyst.getOrCreateTag().putString("owner", "only-real-catalyst");
            materials.add(catalyst);
            materials.add(new ItemStack(Items.IRON_INGOT));
        }
        assertTrue(group.machineOperation().start(OperationStartContext.repeatedChainReserved(
                player, mock(ExtractionLedger.class), group.materialPlan(),
                operations, materials)));
        CraftNodeRuntime runtime = runtime(group);
        int completed = rejectHandoff ? 64 : operations;
        for (int i = 1; i <= completed; i++) {
            produceOutput();
            tick.incrementAndGet();
            assertEquals(i == completed
                            ? rejectHandoff ? ConcurrentNodeExecutor.Observation.FAILED
                            : ConcurrentNodeExecutor.Observation.SUCCEEDED
                            : ConcurrentNodeExecutor.Observation.WORKING,
                    runtime.observe());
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
        AtomicLong work = new AtomicLong();
        IBatchDelegate delegate = new BufferedDelegate() {
            @Override
            public CraftObservation observe(ServerLevel current) {
                return new CraftObservation(CraftPhase.WORKING).withCompletedWork(work.get());
            }
        };
        CraftNodeRuntime runtime = new CraftNodeRuntime(new NodeId(0), "test:long_work", delegate, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        ProgressWatchdog chainWatchdog = new ProgressWatchdog(timeoutTicks());
        for (int elapsed = 0; elapsed < timeoutTicks() * 3; elapsed++) {
            work.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertTrue(runtime.consumeProgressSignal());
            chainWatchdog.markProgress();
            assertFalse(chainWatchdog.tick());
        }
        long maximum = work.get();
        // 进度倒退再回到旧值不属于新进度，不能靠反复重启同一工序永远续命。
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            work.set(idle % 2 == 0 ? 0L : maximum);
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertFalse(runtime.consumeProgressSignal());
        }
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
    }

    @Test
    void parallelWorkerWorkIsForwardedBeforeAnyOutputAndResetForTheNextOperation() {
        AtomicLong work = new AtomicLong();
        ModType type = BatchDelegateRegistry.register("test_machine_work_progress",
                new String[0], new String[0], new String[0], () -> new BufferedDelegate() {
                    @Override
                    public int preferredParallelBatchSize(int operations, int workers) { return 1; }

                    @Override
                    public CraftObservation observe(ServerLevel current) {
                        return new CraftObservation(CraftPhase.WORKING).withCompletedWork(work.get());
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("test", "long_work"), player, 2);
        startGroup(group);
        CraftNodeRuntime runtime = runtime(group);
        for (int elapsed = 0; elapsed < timeoutTicks() * 3; elapsed++) {
            work.incrementAndGet();
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertTrue(runtime.consumeProgressSignal());
            assertEquals(0, group.getCompletedOperations());
        }
        produceOutput();
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        assertEquals(1, group.getCompletedOperations());
        assertTrue(runtime.consumeProgressSignal());
        work.set(1L);
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        assertTrue(runtime.consumeProgressSignal());
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertFalse(runtime.consumeProgressSignal());
        }
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
    }

    @Test
    void repeatedSnapshotWithoutNewOutputStillTimesOut() {
        ParallelCraftGroup group = startGroup(129);
        CraftNodeRuntime runtime = runtime(group);
        produceOutput();
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        assertTrue(runtime.consumeProgressSignal());

        for (int idle = 0; idle < timeoutTicks(); idle++) {
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertFalse(runtime.consumeProgressSignal());
        }
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
    }

    @Test
    void leasedMachineQueueOutlivesStartDeadlineAndStillTimesOutAfterARealStall() {
        ParallelCraftGroup group = createGroup(129);
        MachineLeaseRegistry leases = new MachineLeaseRegistry();
        var machine = new MachineLeaseRegistry.MachineKey(
                Level.OVERWORLD.location(), BlockPos.ZERO, "test_buffered_progress");
        var lease = leases.tryAcquire(machine, new OperationId(UUID.randomUUID(), new NodeId(1), 0));
        group.setMachineLeases(leases);
        group.setOperationKernel(new OperationExecutionKernel(new OperationResourceCoordinator(
                        leases, new CaptureLeaseRegistry(), new OperationBudget(1, 10_000))),
                UUID.randomUUID(), new NodeId(0), new OperationBudget(1, 10_000));
        startGroup(group);
        CraftNodeRuntime runtime = runtime(group);

        for (int elapsed = 0; elapsed <= 1200; elapsed++) {
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
            assertTrue(group.isWaitingForLeasedMachine());
            assertFalse(runtime.consumeProgressSignal());
            assertEquals(0, group.getRunningOperations());
        }
        assertTrue(leases.release(lease));
        tick.addAndGet(20);
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        assertFalse(group.isWaitingForLeasedMachine());
        assertTrue(group.getRunningOperations() > 0);
        produceOutput();
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        assertTrue(runtime.consumeProgressSignal());
        for (int idle = 0; idle < timeoutTicks(); idle++) {
            tick.incrementAndGet();
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, runtime.observe());
        }
        tick.incrementAndGet();
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, runtime.observe());
        assertEquals(CraftFailureCode.TIMEOUT, runtime.failureCode());
        runtime.cleanupFailure();
        assertEquals(0, leases.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 129})
    void virtualGraphWorkerStartsAndCompletesWithoutPhysicalMachineLeases(int operations) {
        AtomicInteger starts = new AtomicInteger();
        MachineLeaseRegistry machines = new MachineLeaseRegistry();
        CaptureLeaseRegistry captures = new CaptureLeaseRegistry();
        int expectedStarts = (operations + 63) / 64;
        OperationBudget globalBudget = new OperationBudget(1, expectedStarts);
        OperationBudget craftBudget = new OperationBudget(1, expectedStarts);
        ModType type = BatchDelegateRegistry.registerVirtual("test_virtual_operation_resources",
                new String[0], () -> new BufferedDelegate() {
                    @Override
                    public BatchConcurrencyCapabilities concurrencyCapabilities() {
                        return BatchConcurrencyCapabilities.virtualTransaction();
                    }

                    @Override
                    public boolean start(OperationStartContext context) {
                        starts.incrementAndGet();
                        assertEquals(1, craftBudget.active());
                        assertEquals(1, globalBudget.active());
                        assertEquals(0, machines.size());
                        return true;
                    }

                    @Override
                    public CraftObservation observe(ServerLevel level) { return new CraftObservation(true ? CraftPhase.DONE : CraftPhase.WORKING); }

                    @Override
                    public ItemStack getExpectedOutput() { return ItemStack.EMPTY; }

                    @Override
                    public AABB getOutputCaptureRegion() { return null; }

                    @Override public OperationOutputSource outputSource() {
                        return player -> OperationOutputSource.Handoff.physical(List.of(new ItemStack(Items.DIAMOND, getExpectedProduction().count())), outputContract());
                    }
                });
        BoundMachine machine = new BoundMachine(Level.OVERWORLD.location(), BlockPos.ZERO, type, "test");
        ParallelCraftGroup group = new ParallelCraftGroup(List.of(machine), type,
                new ResourceLocation("malum", "void_favor/malignant_lead"), player, operations);
        group.setOperationKernel(new OperationExecutionKernel(new OperationResourceCoordinator(
                machines, captures, globalBudget)), UUID.randomUUID(), new NodeId(5), craftBudget);
        startGroup(group);

        MachineOperation.CraftObservation observation = null;
        for (int i = 0; i < expectedStarts + 1; i++) {
            tick.incrementAndGet();
            observation = new OperationLifecycle(group).poll(level);
            if (observation.phase() == MachineOperation.CraftPhase.DONE) break;
        }
        assertNotNull(observation);
        assertEquals(MachineOperation.CraftPhase.DONE, observation.phase());
        assertEquals(operations, group.getCompletedOperations());
        assertEquals(expectedStarts, starts.get());
        assertEquals(expectedStarts, craftBudget.starts());
        assertEquals(expectedStarts, globalBudget.starts());
        assertEquals(0, craftBudget.active());
        assertEquals(0, globalBudget.active());
        assertEquals(0, machines.size());
        assertEquals(0, captures.size());
        assertEquals(operations * 8,
                group.outputSource().collectFinal(player).stacks().stream().mapToInt(ItemStack::getCount).sum());
    }

    @Test
    void queueTimeDoesNotConsumeLaterMaterialRetryWindow() throws Exception {
        AsyncCraftChain chain = new AsyncCraftChain(
                UUID.randomUUID(), player.getServer(), null, TestCraftGraphs.empty());
        String machineBusy = "所有已绑定机器都在忙碌、未加载或不可用";
        assertEquals(ConcurrentNodeExecutor.StartStatus.RETRY, retry(chain, machineBusy, Reason.MACHINE_BUSY));
        tick.set(1000);
        assertEquals(ConcurrentNodeExecutor.StartStatus.RETRY, retry(chain, machineBusy, Reason.MACHINE_BUSY));
        assertEquals(ConcurrentNodeExecutor.StartStatus.RETRY, retry(chain, "missing material", Reason.WAITING_MATERIALS));
        tick.set(1600);
        assertEquals(ConcurrentNodeExecutor.StartStatus.RETRY, retry(chain, "missing material", Reason.WAITING_MATERIALS));
        tick.set(1601);
        assertEquals(ConcurrentNodeExecutor.StartStatus.FAILED, retry(chain, "missing material", Reason.WAITING_MATERIALS));
    }

    private static ConcurrentNodeExecutor.StartStatus retry(
            AsyncCraftChain chain, String detail, Reason reason) throws Exception {
        Method method = AsyncCraftChain.class.getDeclaredMethod(
                "graphRetry", NodeId.class, String.class, List.class, Reason.class);
        method.setAccessible(true);
        return ((ConcurrentNodeExecutor.StartResult) method.invoke(
                chain, new NodeId(0), detail, List.of(), reason)).status();
    }

    private static int timeoutTicks() {
        return RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS.get() * 20;
    }

    private CraftNodeRuntime runtime(ParallelCraftGroup group) {
        CraftNodeRuntime runtime = new CraftNodeRuntime(
                new NodeId(0), "malum:spirit_crucible/large_order", group, null, null);
        runtime.setChainContext(new ArrayList<>(), player);
        return runtime;
    }

    private void produceOutput() {
        when(outputEntity.getItem()).thenReturn(new ItemStack(Items.DIAMOND, 8));
        EntityJoinLevelEvent event = new EntityJoinLevelEvent(outputEntity, level);
        CraftOutputInterceptor.onEntityJoin(event);
        assertTrue(event.isCanceled());
    }

    private ParallelCraftGroup startGroup(int operations) {
        ParallelCraftGroup group = createGroup(operations);
        startGroup(group);
        return group;
    }

    private ParallelCraftGroup createGroup(int operations) {
        ModType type = BatchDelegateRegistry.register("test_buffered_progress",
                new String[0], new String[0], new String[0], BufferedDelegate::new);
        BoundMachine machine = new BoundMachine(new ResourceLocation("minecraft", "overworld"),
                BlockPos.ZERO, type, "test");
        return new ParallelCraftGroup(
                List.of(machine), type, new ResourceLocation("test", "buffered"), player, operations);
    }

    private void startGroup(ParallelCraftGroup group) {
        int operations = group.getTotalOperations();
        group.setReservationTokens(Collections.nCopies(
                operations, mock(ExtractionLedger.ReservationToken.class)));
        group.setVirtualDebits(Collections.nCopies(operations, List.of()));
        ExtractionLedger ledger = mock(ExtractionLedger.class);
        List<ItemStack> materials = Collections.nCopies(operations, new ItemStack(Items.IRON_INGOT));
        assertTrue(group.machineOperation().start(OperationStartContext.repeatedChainReserved(
                player, ledger, group.materialPlan(), operations, materials)));
    }

    private static class BufferedDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }

        private int batchSize = 1;

        @Override
        public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                       ResourceLocation dimension, BlockPos pos) {
            return true;
        }

        @Override
        public MaterialPlan materialPlan() {
            return MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)));
        }

        @Override
        public int preferredParallelBatchSize(int operations, int workers) {
            return 64;
        }

        @Override
        public void prepareGraphBatch(int executions) {
            batchSize = executions;
        }

        @Override
        public boolean start(OperationStartContext context) {
            return true;
        }

        @Override
        public CraftObservation observe(ServerLevel level) {
            return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING);
        }

        @Override
        public ItemStack getExpectedOutput() {
            return new ItemStack(Items.DIAMOND, 8);
        }

        @Override
        public ExpectedProduction getExpectedProduction() {
            return new ExpectedProduction(new ItemStack(Items.DIAMOND), 8 * batchSize);
        }

        @Override
        public AABB getOutputCaptureRegion() {
            return new AABB(BlockPos.ZERO).inflate(3);
        }

        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }

        @Override
        public void recover(ServerPlayer player, String reason) {}

        @Override
        public void cleanup(ServerPlayer player) {}

        @Override
        public BlockPos getMachinePos() {
            return BlockPos.ZERO;
        }
    }
}
