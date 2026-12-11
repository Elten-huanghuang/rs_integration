package com.huanghuang.rsintegration.crafting;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.CraftFailureCode;
import com.huanghuang.rsintegration.crafting.runtime.CraftNodeRuntime;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftProgressRuntimeTest extends BootstrapTest {
    private ServerPlayer player;
    private ServerLevel level;

    @BeforeAll static void loadDefaultServerConfig() {
        CommentedConfig cfg = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(cfg); RSIntegrationConfig.SERVER_SPEC.setConfig(cfg);
    }

    @BeforeEach void createWorldContext() {
        MinecraftServer server = mock(MinecraftServer.class); level = mock(ServerLevel.class); player = mock(ServerPlayer.class);
        when(player.getServer()).thenReturn(server); when(player.serverLevel()).thenReturn(level);
    }

    private CraftNodeRuntime rt(NodeId n, String id, IBatchDelegate del, List<ItemStack> bag) {
        var r = new CraftNodeRuntime(n, id, del, null, null); r.setChainContext(bag, player); return r;
    }
    private CraftNodeRuntime rt(int n, String id, IBatchDelegate del) { return rt(new NodeId(n), id, del, new ArrayList<>()); }
    private static OutputDeclaration diamondOut(NodeId n, int qty) {
        return OutputDeclaration.item(new OutputPortId(n, 0), MaterialKey.of(new ItemStack(Items.DIAMOND)), qty, OutputKind.PRIMARY);
    }
    private static OperationExecutionKernel.Session openSession(NodeId node) {
        var kernel = new OperationExecutionKernel(new OperationResourceCoordinator(new MachineLeaseRegistry(), new CaptureLeaseRegistry(), new OperationBudget(1, 2)));
        ResourceLocation ow = ResourceLocation.parse("minecraft:overworld");
        var s = kernel.tryPrepare(UUID.randomUUID(), node, 0, new OperationBudget(1, 2),
                new MachineLeaseRegistry.MachineKey(ow, BlockPos.ZERO, "test"),
                new OperationResourceCoordinator.CaptureRequest(ow, new AABB(0, 0, 0, 1, 1, 1), new ItemStack(Items.DIAMOND)));
        assertNotNull(s); assertTrue(s.commit(() -> true)); assertTrue(s.tryStart(() -> true)); return s;
    }

    @Test void completedOptionalWorldOutputDoesNotWaitForeverForAnEntityThatMayNeverExist() {
        IBatchDelegate del = mock(IBatchDelegate.class);
        when(del.machineOperation()).thenReturn(mock(MachineOperation.class));
        when(del.machineOperation().observe(level)).thenReturn(new MachineOperation.CraftObservation(MachineOperation.CraftPhase.DONE));
        when(del.validateExecutionContext(player)).thenReturn(true);
        when(del.outputSource()).thenReturn(p -> OperationOutputSource.Handoff.physical(List.of(), null));
        when(del.outputContract()).thenReturn(new OutputContract(List.of(new OutputContract.Port("random", null, new ItemStack(Items.DIAMOND), 0,
                OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD, 0, 1, OutputProbability.probabilistic(0.35, 16, "world"), false, null))));
        var rt = rt(0, "test:random_world", del);
        CaptureSession cap = mock(CaptureSession.class); when(cap.snapshot()).thenReturn(List.of()); when(cap.drainAndClose()).thenReturn(List.of());
        rt.attachCapture(cap);
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
    }

    @Test void graphPublishesTheActualCatalystBeforeFinishCleanupAndOnlyOnce() {
        ItemStack cat = new ItemStack(Items.STICK); cat.getOrCreateTag().putString("owner", "original");
        List<String> calls = new ArrayList<>();
        StubDelegate del = new StubDelegate(MachineOperation.CraftPhase.DONE, "") {
            @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> new ItemStack(Items.DIAMOND, 4), outputContract()); }
            @Override public List<ItemStack> collectReusableMaterials(ServerPlayer p) { calls.add("collect"); return List.of(cat.copy()); }
            @Override public void cleanup(ServerPlayer p) { calls.add("finish"); }
            @Override public void releaseReusableMaterials(ServerPlayer p) { calls.add("release"); }
        };
        NodeId n = new NodeId(20); var rt = rt(n, "test:catalyst-return", del, new ArrayList<>());
        rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, 4),
                OutputDeclaration.item(new OutputPortId(n, 1), MaterialKey.of(cat), 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, new InputPortId(n, 0)))));
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        var pub = rt.drainIncrementalOutputs();
        assertTrue(rt.outputsComplete()); assertEquals(List.of("collect", "finish", "release"), calls);
        assertEquals(2, pub.size()); assertTrue(ItemStack.isSameItemSameTags(cat, pub.get(1).stack()));
        assertTrue(rt.drainIncrementalOutputs().isEmpty());
    }

    @Test void reusableCollectionFailureStillCleansTheMachineAndPreservesItsActualOutput() {
        NodeId n = new NodeId(18);
        StubDelegate del = new StubDelegate(MachineOperation.CraftPhase.DONE, "") {
            @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> new ItemStack(Items.DIAMOND), outputContract()); }
            @Override public List<ItemStack> collectReusableMaterials(ServerPlayer p) { throw new IllegalStateException("catalyst inventory unavailable"); }
        };
        var rt = rt(n, "test:catalyst_collection_error", del, new ArrayList<>());
        rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, 1))));
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, rt.observe());
        rt.cleanupFailure(); rt.cleanupFailure();
        assertEquals(0, del.failureCleanups); assertEquals(1, del.finishCleanups);
        assertEquals(1, rt.drainIncrementalOutputs().get(0).stack().getCount()); assertTrue(rt.drainIncrementalOutputs().isEmpty());
    }

    @Test void failureAfterPartialPublicationRecoversOnlyUnpublishedPhysicalFragmentsOnce() {
        NodeId n = new NodeId(19);
        StubDelegate del = new StubDelegate(MachineOperation.CraftPhase.DONE, "") {
            @Override public OperationOutputSource outputSource() {
                return p -> OperationOutputSource.Handoff.physical(List.of(new ItemStack(Items.DIAMOND, 4), new ItemStack(Items.DIAMOND, 2)), outputContract());
            }
        };
        List<ItemStack> rec = new ArrayList<>(); var rt = rt(n, "test:partial-publication", del, rec);
        rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, 6))));
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        rt.prepareGraphPublications(); assertEquals(4, rt.nextGraphPublication().stack().getCount()); rt.graphPublicationCompleted();
        rt.cleanupFailure(); rt.cleanupFailure();
        assertFalse(rt.hasPendingPublications()); assertEquals(2, rec.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(rt.drainIncrementalOutputs().isEmpty()); assertEquals(1, del.finishCleanups); assertEquals(0, del.failureCleanups);
    }

    @Test void graphStillRejectsAnUnrecoveredCatalyst() {
        NodeId n = new NodeId(21); var rt = rt(n, "test:missing-catalyst", new StubDelegate(MachineOperation.CraftPhase.DONE, ""), new ArrayList<>());
        rt.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(new OutputPortId(n, 0), MaterialKey.of(new ItemStack(Items.STICK)), 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, new InputPortId(n, 0)))));
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        assertTrue(rt.drainIncrementalOutputs().isEmpty()); assertFalse(rt.outputsComplete()); assertTrue(rt.outputShortageDetail().contains("catalyst_return"));
    }

    @Test void ordinaryRuntimeReportsOneRunningOperationThenCompletion() {
        var del = new StubDelegate(MachineOperation.CraftPhase.DONE, ""); var rt = rt(4, "test:ordinary", del);
        assertEquals(0, rt.completedOperations()); assertEquals(1, rt.totalOperations()); assertEquals(1, rt.runningOperations());
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        assertSame(level, del.observedLevel); assertEquals(1, rt.completedOperations()); assertEquals(0, rt.runningOperations());
    }

    @Test void observationSlicesCountElapsedWorldTicksInsteadOfOnlyPollingCalls() {
        var rt = rt(4, "test:waiting", new StubDelegate(MachineOperation.CraftPhase.WORKING, ""));
        when(level.getGameTime()).thenReturn(100L); assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe()); assertEquals(1, rt.waitTicks());
        when(level.getGameTime()).thenReturn(120L); assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe()); assertEquals(21, rt.waitTicks());
        when(level.getGameTime()).thenReturn(120L + RSIntegrationConfig.MULTIBLOCK_CRAFT_TIMEOUT_SECONDS.get() * 20L);
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, rt.observe()); assertEquals(CraftFailureCode.TIMEOUT, rt.failureCode());
    }

    @Test void failedAndStoppedRuntimeReportsDetailAndDrainingWithoutCompleting() {
        var del = new StubDelegate(MachineOperation.CraftPhase.FAILED, "machine jammed"); var rt = rt(5, "test:failing", del);
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, rt.observe()); assertEquals("machine jammed", rt.failureReason());
        rt.stopDispatch(); rt.cleanupFailure();
        assertTrue(rt.isDraining()); assertEquals(0, rt.completedOperations()); assertEquals(0, rt.runningOperations()); assertEquals(1, del.failureCleanups);
    }

    @Test void bufferedRuntimeReportsLogicalOperationsInsteadOfPhysicalWorkerCount() {
        var rt = rt(14, "test:buffered", new StubDelegate(MachineOperation.CraftPhase.DONE, "")); rt.setLogicalOperations(6);
        assertEquals(6, rt.totalOperations()); assertEquals(6, rt.runningOperations());
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        assertEquals(6, rt.completedOperations()); assertEquals(0, rt.runningOperations());
    }

    @Test void missingWorldContextFailsBeforeCallingDelegate() {
        var del = new StubDelegate(MachineOperation.CraftPhase.DONE, "");
        var rt = new CraftNodeRuntime(new NodeId(10), "test:missing-world", del, null, null);
        assertEquals(ConcurrentNodeExecutor.Observation.FAILED, rt.observe());
        assertEquals("graph observation level unavailable", rt.failureReason());
        assertEquals(0, del.observationCalls); assertEquals(0, rt.completedOperations());
    }

    @Test void cancellationRecoversReusableMaterialsBeforeMachineCleanup() {
        List<String> calls = new ArrayList<>();
        CraftNodeRuntime.runFailureCleanup(true, () -> calls.add("reusable"), () -> calls.add("cleanup"));
        assertEquals(List.of("reusable", "cleanup"), calls);
    }

    @Test void catalystRecoveryFailureDoesNotSkipMachineCleanup() {
        List<String> calls = new ArrayList<>();
        CraftNodeRuntime.runFailureCleanup(true, () -> { throw new IllegalStateException("recovery failed"); }, () -> calls.add("cleanup"));
        assertEquals(List.of("cleanup"), calls);
    }

    @Test void inFlightInputsRefundOnlyAfterPhysicalMachineCleanup() {
        assertTrue(CraftNodeRuntime.shouldRefundInFlightMaterials(OperationExecutionKernel.TerminalClass.IN_FLIGHT, true));
        assertFalse(CraftNodeRuntime.shouldRefundInFlightMaterials(OperationExecutionKernel.TerminalClass.IN_FLIGHT, false));
        assertFalse(CraftNodeRuntime.shouldRefundInFlightMaterials(OperationExecutionKernel.TerminalClass.SETTLED, true));
    }

    @Test void completionFailureKeepsOutputShortageDetail() {
        NodeId n = new NodeId(6); var rt = rt(n, "test:shortage", new StubDelegate(MachineOperation.CraftPhase.DONE, ""), new ArrayList<>());
        rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, 1))));
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        String detail = rt.outputShortageDetail(); rt.markCompletionFailed(detail);
        assertTrue(detail.contains("minecraft:diamond")); assertTrue(detail.contains("missing=1")); assertEquals(detail, rt.failureReason());
    }

    @Test void worldStateMutationDoesNotRequireDisplayOnlyGraphOutput() {
        NodeId n = new NodeId(9);
        var rt = rt(n, "test:world-state-mutation", new StubDelegate(MachineOperation.CraftPhase.DONE, "") { @Override public boolean publishesDeclaredGraphOutputs() { return false; } }, new ArrayList<>());
        rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, 1))));
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe()); assertTrue(rt.outputsComplete());
    }

    @Test void worldCaptureRuntimeDoesNotTrustDoneBeforePhysicalOutputArrives() {
        NodeId n = new NodeId(7); var del = new StubDelegate(MachineOperation.CraftPhase.DONE, "");
        try (var s = openSession(n)) {
            var rt = new CraftNodeRuntime(n, "test:capture", del, null, null, s); rt.setChainContext(new ArrayList<>(), player);
            assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe()); assertSame(level, del.observedLevel);
        }
    }

    @Test void slotCollectingRuntimeCanFinishWhileDefensiveWorldCaptureIsEmpty() {
        NodeId n = new NodeId(8);
        var del = new StubDelegate(MachineOperation.CraftPhase.DONE, "") { @Override public boolean canCollectResultWithoutWorldCapture() { return true; } };
        try (var s = openSession(n)) {
            var rt = new CraftNodeRuntime(n, "test:slot-output", del, null, null, s); rt.setChainContext(new ArrayList<>(), player);
            assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe()); assertSame(level, del.observedLevel);
        }
    }

    @Test void capturedBatchWithWrongNbtStillReachesOutputValidation() {
        NodeId n = new NodeId(15); List<ItemStack> cap = new ArrayList<>();
        var rt = rt(n, "test:wrong-nbt", bufferedDelegate(2, MachineOperation.CraftPhase.WORKING), new ArrayList<>());
        rt.attachCapture(capture(cap));
        ItemStack decl = new ItemStack(Items.DIAMOND); CompoundTag tag = new CompoundTag(); tag.putString("variant", "required"); decl.setTag(tag);
        rt.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(new OutputPortId(n, 0), MaterialKey.of(decl), 2, OutputKind.PRIMARY))));
        cap.add(new ItemStack(Items.DIAMOND)); assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe());
        cap.add(new ItemStack(Items.DIAMOND)); assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        assertTrue(rt.drainIncrementalOutputs().isEmpty()); assertFalse(rt.outputsComplete()); assertTrue(rt.outputShortageDetail().contains("missing=2"));
    }

    @ParameterizedTest @CsvSource({"3, WORKING, true", "6, DONE, true", "3, WORKING, false"})
    void bufferedWorldCaptureWaitsForEveryOutputBeforeCleaningTheMachine(int ops, MachineOperation.CraftPhase phase, boolean declared) {
        NodeId n = new NodeId(16); var del = bufferedDelegate(ops, phase); List<ItemStack> cap = new ArrayList<>(); var cs = capture(cap);
        var rt = rt(n, "test:buffered-capture", del, new ArrayList<>()); rt.setLogicalOperations(ops); rt.attachCapture(cs);
        if (declared) rt.attachOutputs(new NodeOutputAccumulator(List.of(diamondOut(n, ops))));
        for (int c = 1; c < ops; c++) {
            cap.add(new ItemStack(Items.DIAMOND)); assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe());
            assertEquals(0, rt.completedOperations()); assertEquals(0, del.finishCleanups);
            assertTrue(rt.consumeProgressSignal()); assertEquals(0, rt.waitTicks()); verify(cs, never()).drainAndClose();
        }
        assertEquals(ConcurrentNodeExecutor.Observation.WORKING, rt.observe()); assertFalse(rt.consumeProgressSignal()); assertEquals(1, rt.waitTicks());
        cap.add(new ItemStack(Items.DIAMOND)); assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe());
        assertEquals(ops, rt.completedOperations()); assertEquals(1, del.finishCleanups); verify(cs).drainAndClose();
        if (declared) {
            assertEquals(ops, rt.drainIncrementalOutputs().stream().mapToInt(p -> p.stack().getCount()).sum());
            assertTrue(rt.outputsComplete()); assertTrue(rt.drainIncrementalOutputs().isEmpty());
        }
    }

    @Test void incrementalPublishedOutputUpdatesReportedOperationsForBufferedMachines() {
        OutputPortId port = new OutputPortId(new NodeId(1), 0);
        var node = mock(CraftNode.class); when(node.outputs()).thenReturn(List.of(OutputDeclaration.item(port, MaterialKey.of(new ItemStack(Items.IRON_INGOT)), 52L, OutputKind.PRIMARY)));
        assertEquals(0, AsyncCraftChain.incrementalCompletedOperations(node, 52, Map.of()));
        assertEquals(14, AsyncCraftChain.incrementalCompletedOperations(node, 52, Map.of(port, 14L)));
        assertEquals(51, AsyncCraftChain.incrementalCompletedOperations(node, 52, Map.of(port, 52L)));
        assertEquals(51, AsyncCraftChain.incrementalCompletedOperations(node, 52, Map.of(port, Long.MAX_VALUE)));
    }

    private static StubDelegate bufferedDelegate(int ops, MachineOperation.CraftPhase phase) {
        return new StubDelegate(phase, "") { @Override public ExpectedProduction getExpectedProduction() { return new ExpectedProduction(new ItemStack(Items.DIAMOND), ops); } };
    }
    private static CaptureSession capture(List<ItemStack> cap) {
        CaptureSession s = mock(CaptureSession.class);
        when(s.hasCaptured()).thenAnswer(c -> !cap.isEmpty());
        when(s.snapshot()).thenAnswer(c -> List.copyOf(cap));
        when(s.drainAndClose()).thenAnswer(c -> List.copyOf(cap));
        return s;
    }

    private static class StubDelegate implements IBatchDelegate, MachineOperation {
        final CraftPhase phase; final String detail; int failureCleanups, finishCleanups, observationCalls; ServerLevel observedLevel;
        StubDelegate(CraftPhase p, String d) { phase = p; detail = d; }
        @Override public MachineOperation machineOperation() { return this; }
        @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { return true; }
        @Override public boolean start(OperationStartContext c) { return true; }
        @Override public CraftObservation observe(ServerLevel l) { observedLevel = l; observationCalls++; return new CraftObservation(phase, detail); }
        @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }
        @Override public ItemStack getExpectedOutput() { return new ItemStack(Items.DIAMOND); }
        @Override public void recover(ServerPlayer p, String r) { failureCleanups++; }
        @Override public void cleanup(ServerPlayer p) { finishCleanups++; }
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }
}
