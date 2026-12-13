package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.runtime.*;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AsyncCraftChainMaterialRefreshTest extends BootstrapTest {
    private static final NodeId PRODUCER = new NodeId(0), CONSUMER = new NodeId(1);
    private static final MaterialKey IRON = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
    private static final OutputPortId PORT = new OutputPortId(PRODUCER, 0);
    private static final MaterialSource SOURCE = new MaterialSource.ProducerOutput(PORT);

    @BeforeAll static void initializeRuntime() { RsiTestKit.initModConfigs(); }
    private static MaterialSource src(int p) { return new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(p), 0)); }
    private static NodeOutputAccumulator.Publication ironUnit() { return new NodeOutputAccumulator.Publication(PORT, IRON, new ItemStack(Items.IRON_INGOT), IntegrationResourceKey.item(new ItemStack(Items.IRON_INGOT))); }

    @Test void emptyWorkerCallbacksDoNotRepeatScanOrSuppressProgress() throws Exception {
        var f = new Fixture(); var rt = spy(new CraftNodeRuntime(PRODUCER, "test", null, null, null));
        when(rt.drainIncrementalOutputs()).thenReturn(List.of()); f.publish(rt); clearInvocations(f.scheduler);
        for (int i = 0; i < 32; i++) f.publish(rt);
        verify(f.scheduler, times(0)).refreshBlocked(any()); verify(f.scheduler, times(0)).refreshBlocked(any(BitSet.class), any());
        ProgressWatchdog wd = RsiTestKit.getField(f.chain, "graphProgressWatchdog"); wd.tick();
        when(rt.consumeProgressSignal()).thenReturn(true); f.publish(rt);
        assertEquals(0, wd.idleTicks()); verify(f.scheduler, times(0)).refreshBlocked(any());
    }

    @Test void incrementalOutputUnlocksConsumerBeforeProducerCompletes() throws Exception {
        var f = new Fixture(); f.scheduler.claim(PRODUCER); var rt = spy(new CraftNodeRuntime(PRODUCER, "test", null, null, null));
        var u = ironUnit(); doReturn(List.of(u), List.of(u), List.of()).when(rt).drainIncrementalOutputs();
        f.publish(rt); assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(CONSUMER));
        f.publish(rt); assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(CONSUMER));
        assertEquals(DagScheduler.NodeState.RUNNING, f.scheduler.state(PRODUCER));
        BitSet cands = new BitSet(); ((GraphMaterialWakeIndex) RsiTestKit.getField(f.chain, "graphMaterialWakeIndex")).include(SOURCE, cands);
        assertEquals(new BitSet(), cands);
        f.publish(rt); verify(f.scheduler, times(1)).refreshBlocked(any()); verify(f.scheduler, times(1)).refreshBlocked(any(BitSet.class), any());
    }

    @Test void publicationBudgetKeepsUnpublishedFragmentsAndResumesWithoutDrainingTwice() throws Exception {
        var f = new Fixture(); var rt = spy(new CraftNodeRuntime(PRODUCER, "test", null, null, null));
        var u = ironUnit(); doReturn(List.of(u, u), List.of()).when(rt).drainIncrementalOutputs();
        AtomicInteger permits = new AtomicInteger(1); RsiTestKit.setField(f.chain, "dispatchAllowed", (BooleanSupplier) () -> permits.getAndDecrement() > 0);
        f.publish(rt); assertEquals(1L, f.broker.totalAvailable()); assertTrue(rt.hasPendingPublications()); verify(rt, times(1)).drainIncrementalOutputs();
        RsiTestKit.setField(f.chain, "dispatchAllowed", (BooleanSupplier) () -> true);
        f.publish(rt); assertEquals(2L, f.broker.totalAvailable()); assertFalse(rt.hasPendingPublications()); verify(rt, times(1)).drainIncrementalOutputs();
        f.publish(rt); assertEquals(2L, f.broker.totalAvailable());
    }

    @Test @SuppressWarnings("unchecked")
    void cancellationAfterPhysicalCollectionPublishesAndDeliversExactlyOnce() {
        var f = new Fixture(); MinecraftServer srv = RsiTestKit.getField(f.chain, "server");
        ServerPlayer player = srv.getPlayerList().getPlayer(f.chain.getPlayerId()); ServerLevel lvl = mock(ServerLevel.class);
        when(player.getServer()).thenReturn(srv); when(player.serverLevel()).thenReturn(lvl);
        List<ItemStack> delivered = new ArrayList<>(); CraftStorageEndpoint ep = mock(CraftStorageEndpoint.class);
        when(ep.insert(eq(player), any(), eq(false))).thenAnswer(c -> { ItemStack s = c.getArgument(1); delivered.add(s.copy()); return StorageOperationResult.inserted(StorageOperationMode.PERFORM, s, ItemStack.EMPTY); });
        RsiTestKit.setField(f.chain, "storageEndpoint", ep);
        IBatchDelegate del = mock(IBatchDelegate.class, CALLS_REAL_METHODS);
        when(del.machineOperation()).thenReturn(mock(MachineOperation.class));
        when(del.machineOperation().observe(lvl)).thenReturn(new MachineOperation.CraftObservation(MachineOperation.CraftPhase.DONE));
        when(del.outputSource()).thenReturn(OperationOutputSource.single(p -> new ItemStack(Items.IRON_INGOT, 2), null));
        AtomicBoolean allowed = new AtomicBoolean(true);
        NodeAdmissionCoordinator adm = RsiTestKit.getField(f.chain, "graphAdmissions");
        Map<NodeId, CraftNodeRuntime> chainRts = RsiTestKit.getField(f.chain, "nodeRuntimes");
        List<CraftNodeRuntime> rts = new ArrayList<>();
        ConcurrentNodeExecutor exec = new ConcurrentNodeExecutor(f.scheduler, (ConcurrentNodeExecutor.AdmissionWorkerFactory) node -> {
            var ad = adm.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(node, List.of())); adm.commit(ad);
            CraftNodeRuntime rt = spy(new CraftNodeRuntime(node, "test", del, null, ad, null));
            rt.setChainContext(new ArrayList<>(), player);
            rt.attachOutputs(new NodeOutputAccumulator(List.of(OutputDeclaration.item(PORT, IRON, 2, OutputKind.PRIMARY))));
            doAnswer(c -> { Object o = c.callRealMethod(); allowed.set(false); return o; }).when(rt).observe();
            rts.add(rt); chainRts.put(node, rt); return ConcurrentNodeExecutor.StartResult.started(rt);
        }, 1, n -> false, (n, w) -> { try { f.publish((CraftNodeRuntime) w); } catch (Exception e) { throw new IllegalStateException(e); } },
                (n, w) -> RsiTestKit.call(f.chain, "completeGraphNode", n, w), 1, 2);
        RsiTestKit.setField(f.chain, "graphExecutor", exec);
        exec.tick(); exec.tick(allowed::get); assertTrue(exec.hasPendingRound()); assertEquals(0L, f.broker.totalAvailable());
        f.chain.abortOffline("test cancellation"); f.chain.abortOffline("test cancellation again");
        assertEquals(AsyncCraftChain.State.ABORTED, f.chain.state()); assertEquals(2, delivered.stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(0L, f.broker.totalAvailable()); assertFalse(rts.get(0).hasPendingPublications());
        assertEquals(MaterialBroker.ReservationState.SETTLED, f.broker.state(rts.get(0).admission().materialToken()));
        verify(del.machineOperation(), times(1)).cleanup(player);
    }

    @ParameterizedTest @ValueSource(strings = {"release", "refund", "unused", "committed", "recovered"})
    void materialReturnWakesConsumerOnTickWithNoRunningWorker(String path) {
        var f = new Fixture(); f.broker.publish(SOURCE, IRON, 2);
        var tok = f.broker.reserve(PRODUCER, List.of(new MaterialBroker.Request(SOURCE, IRON, 2)));
        if (List.of("refund", "committed", "recovered").contains(path)) f.broker.commit(tok);
        f.tick(); assertEquals(0, f.executor.runningCount()); assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(CONSUMER));
        switch (path) {
            case "release" -> f.broker.release(tok);
            case "refund" -> f.broker.refund(tok);
            case "unused" -> f.broker.releaseUnusedReservedFragments(tok, List.of(), List.of(new ItemStack(Items.IRON_INGOT, 2)));
            case "committed" -> f.broker.refundCommittedProducerFragments(tok, List.of(new ItemStack(Items.IRON_INGOT, 2)));
            case "recovered" -> f.broker.refundRecoveredProducerFragments(tok, List.of(new ItemStack(Items.IRON_INGOT, 2)));
        }
        f.tick(); assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(CONSUMER));
        f.tick(); verify(f.scheduler, times(1)).refreshBlocked(any()); verify(f.scheduler, times(1)).refreshBlocked(any(BitSet.class), any());
    }

    @Test void stoppingSchedulerDoesNotRefreshAfterPublication() throws Exception {
        var f = new Fixture(); f.scheduler.stopScheduling(); f.broker.publish(SOURCE, IRON, 2); f.publish(mock(CraftNodeRuntime.class));
        verify(f.scheduler, times(0)).refreshBlocked(any()); verify(f.scheduler, times(0)).refreshBlocked(any(BitSet.class), any());
        assertEquals(DagScheduler.NodeState.CANCELLED, f.scheduler.state(CONSUMER));
    }

    @Test void onlyChangedSourcesAreCheckedAndRepeatedRequestsAreDeduplicated() throws Exception {
        var f = new Fixture(true); f.refresh(); f.requests.checked.clear();
        f.broker.publish(src(10), IRON, 1); f.broker.publish(src(10), IRON, 1); f.refresh();
        assertEquals(List.of(new NodeId(30), new NodeId(40)), f.requests.checked);
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(30))); assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(40)));
        f.requests.checked.clear(); f.refresh(); assertEquals(List.of(), f.requests.checked);
        f.broker.publish(src(99), IRON, 8); f.refresh(); assertEquals(List.of(), f.requests.checked);
    }

    @Test void sharedSourceSkipsInsufficientReturnsThenChecksEveryConsumerAtTheThreshold() throws Exception {
        var f = new Fixture(true);
        f.refresh();
        f.requests.checked.clear();
        f.broker.publish(src(20), IRON, 1);
        f.refresh();
        assertTrue(f.requests.checked.isEmpty());
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(50)));
        f.broker.publish(src(20), IRON, 1);
        f.refresh();
        assertEquals(List.of(new NodeId(50), new NodeId(30)), f.requests.checked);
        assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(new NodeId(50)));
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(30)));
        f.broker.publish(src(10), IRON, 2);
        f.refresh();
        assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(new NodeId(30)));
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(40)));
    }

    @Test void wakeThresholdTracksTheSmallestRequestAndFallsBackForMixedMaterials() {
        var index = new GraphMaterialWakeIndex();
        var broker = new MaterialBroker();
        var candidates = new BitSet();
        index.subscribe(new MaterialBroker.Request(SOURCE, IRON, 8), new NodeId(1), 1);
        index.subscribe(new MaterialBroker.Request(SOURCE, IRON, 3), new NodeId(2), 2);
        broker.publish(SOURCE, IRON, 3);
        index.include(SOURCE, candidates, broker);
        assertEquals(List.of(1, 2), candidates.stream().boxed().toList());
        candidates.clear();
        var gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        index.subscribe(new MaterialBroker.Request(SOURCE, gold, 1), new NodeId(3), 3);
        broker.reserve(PRODUCER, List.of(new MaterialBroker.Request(SOURCE, IRON, 3)));
        broker.publish(SOURCE, gold, 1);
        index.include(SOURCE, candidates, broker);
        assertEquals(List.of(1, 2, 3), candidates.stream().boxed().toList());
    }

    @Test void changedSourcesMergeInTopologyOrderAndKeepCompleteMultiSourceChecks() throws Exception {
        var f = new Fixture(true); f.scheduler.claim(new NodeId(10)); f.scheduler.claim(new NodeId(20)); f.refresh(); f.requests.checked.clear();
        f.broker.publish(src(20), IRON, 4); f.broker.publish(src(10), IRON, 6); f.refresh();
        var exp = List.of(new NodeId(50), new NodeId(30), new NodeId(40));
        assertEquals(exp, f.requests.checked); assertEquals(exp, f.scheduler.peekReady(10));
        assertEquals(DagScheduler.NodeState.RUNNING, f.scheduler.state(new NodeId(10))); assertEquals(DagScheduler.NodeState.RUNNING, f.scheduler.state(new NodeId(20)));
    }

    @Test void consumerWakesWhenLastRequiredSourceArrivesAndShortagesStayAccurate() throws Exception {
        var f = new Fixture(true); f.refresh(); f.broker.publish(src(10), IRON, 6); f.refresh();
        var reqs = f.requests.get(new NodeId(30));
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(new NodeId(30)));
        assertEquals(List.of(new MaterialBroker.Request(src(20), IRON, 2)), f.broker.shortages(reqs));
        f.requests.checked.clear(); f.broker.publish(src(20), IRON, 4); f.refresh();
        assertEquals(List.of(new NodeId(50), new NodeId(30)), f.requests.checked);
        assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(new NodeId(30))); assertEquals(List.of(), f.broker.shortages(reqs));
    }

    @Test void anotherMaterialFromSameSourceDoesNotFalselyWakeConsumer() throws Exception {
        var f = new Fixture(); f.broker.publish(SOURCE, IRON, 1); f.refresh(); f.requests.checked.clear();
        f.broker.publish(SOURCE, MaterialKey.of(new ItemStack(Items.GOLD_INGOT)), 8); f.refresh();
        assertEquals(List.of(CONSUMER), f.requests.checked); assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(CONSUMER));
        var reqs = f.requests.get(CONSUMER); assertEquals(List.of(new MaterialBroker.Request(SOURCE, IRON, 1)), f.broker.shortages(reqs));
        f.broker.publish(SOURCE, IRON, 1); f.refresh();
        assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(CONSUMER)); assertEquals(List.of(), f.broker.shortages(reqs));
    }

    @Test void candidateNotificationsSurviveFailedReadinessCheck() throws Exception {
        var f = new Fixture(); f.refresh(); f.broker.publish(SOURCE, IRON, 2); f.requests.failNextCheck = true;
        assertThrows(InvocationTargetException.class, f::refresh);
        assertEquals(DagScheduler.NodeState.BLOCKED, f.scheduler.state(CONSUMER));
        f.refresh(); assertEquals(DagScheduler.NodeState.READY, f.scheduler.state(CONSUMER));
    }

    @Test void selectiveRefreshMatchesFullRefreshAcrossPublicationOrders() throws Exception {
        for (int seq = 0; seq < 32; seq++) {
            var sel = new Fixture(true); var ref = new Fixture(true); sel.refresh(); ref.refresh();
            for (int step = 0; step < 5; step++) {
                var ch = src((seq & (1 << step)) == 0 ? 10 : 20);
                sel.broker.publish(ch, IRON, 1); ref.broker.publish(ch, IRON, 1); sel.refresh();
                ref.scheduler.refreshBlocked(n -> ref.broker.canReserve(ref.requests.getOrDefault(n, List.of())));
                assertEquals(ref.scheduler.stateSnapshot(), sel.scheduler.stateSnapshot());
                assertEquals(ref.scheduler.peekReady(10), sel.scheduler.peekReady(10));
                for (NodeId n : List.of(new NodeId(50), new NodeId(30), new NodeId(40))) {
                    assertEquals(ref.broker.shortages(ref.requests.get(n)), sel.broker.shortages(sel.requests.get(n)));
                }
            }
        }
    }

    private static CraftPlanGraph branchingGraph() {
        List<NodeId> ord = List.of(new NodeId(10), new NodeId(20), new NodeId(50), new NodeId(30), new NodeId(40));
        Map<NodeId, List<MaterialSource>> srcs = Map.of(new NodeId(50), List.of(src(20)), new NodeId(30), List.of(src(10), src(20)), new NodeId(40), List.of(src(10), src(10)));
        List<CraftNode> nodes = new ArrayList<>(); List<MaterialAllocation> allocs = new ArrayList<>();
        for (NodeId n : ord) {
            List<InputDemand> ins = new ArrayList<>();
            for (MaterialSource s : srcs.getOrDefault(n, List.of())) {
                var p = new InputPortId(n, ins.size());
                ins.add(new InputDemand(p, Ingredient.of(Items.IRON_INGOT), 2, DemandRole.CONSUMED, new ItemStack(Items.IRON_INGOT)));
                allocs.add(new MaterialAllocation(new AllocationId(allocs.size()), p, s, IRON, 2));
            }
            nodes.add(new CraftNode(n, id("node_" + n.value()), ModType.CUSTOM_GUI.id(), null, 1, List.of(), List.of(), false, null, null, ins,
                    ins.isEmpty() ? List.of(OutputDeclaration.item(new OutputPortId(n, 0), IRON, 16, OutputKind.PRIMARY)) : List.of()));
        }
        return new CraftPlanGraph(1, nodes, allocs, List.of(), List.of(), ord);
    }

    private static final class CountingRequests extends HashMap<NodeId, List<MaterialBroker.Request>> {
        final List<NodeId> checked = new ArrayList<>(); boolean failNextCheck;
        @Override public List<MaterialBroker.Request> getOrDefault(Object k, List<MaterialBroker.Request> fb) {
            if (failNextCheck) { failNextCheck = false; throw new IllegalStateException("retry readiness"); }
            checked.add((NodeId) k); return super.getOrDefault(k, fb);
        }
    }

    private static final class Fixture {
        final AsyncCraftChain chain; final MaterialBroker broker; final DagScheduler scheduler;
        final ConcurrentNodeExecutor executor; final CountingRequests requests = new CountingRequests();

        Fixture() { this(false); }
        @SuppressWarnings("unchecked") Fixture(boolean branching) {
            MinecraftServer srv = mock(MinecraftServer.class); PlayerList pl = mock(PlayerList.class);
            when(srv.getPlayerList()).thenReturn(pl); when(pl.getPlayer(any())).thenReturn(mock(ServerPlayer.class));
            InputPortId in = new InputPortId(CONSUMER, 0);
            CraftPlanGraph g = branching ? branchingGraph() : new CraftPlanGraph(1,
                    List.of(new CraftNode(PRODUCER, id("producer"), ModType.CUSTOM_GUI.id(), null, 1, List.of(), List.of(), false, null, null, List.of(), List.of(OutputDeclaration.item(PORT, IRON, 2, OutputKind.PRIMARY))),
                            new CraftNode(CONSUMER, id("consumer"), ModType.CUSTOM_GUI.id(), null, 1, List.of(), List.of(), false, null, null, List.of(new InputDemand(in, Ingredient.of(Items.IRON_INGOT), 2, DemandRole.CONSUMED, new ItemStack(Items.IRON_INGOT))), List.of())),
                    List.of(new MaterialAllocation(new AllocationId(0), in, SOURCE, IRON, 2)), List.of(), List.of(), List.of(PRODUCER, CONSUMER));
            chain = new AsyncCraftChain(UUID.randomUUID(), srv, null, g);
            requests.putAll((Map<NodeId, List<MaterialBroker.Request>>) RsiTestKit.getField(chain, "graphRequests"));
            RsiTestKit.setField(chain, "graphRequests", requests);
            broker = RsiTestKit.getField(chain, "graphMaterials");
            scheduler = spy((DagScheduler) RsiTestKit.getField(chain, "graphScheduler"));
            RsiTestKit.setField(chain, "graphScheduler", scheduler);
            executor = new ConcurrentNodeExecutor(scheduler, n -> { throw new AssertionError("no dispatch"); }, 1, n -> false, (n, w) -> {}, (n, w) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED, (n, w) -> {}, 1, 1, n -> false);
            RsiTestKit.setField(chain, "graphExecutor", executor);
            RsiTestKit.setField(chain, "state", AsyncCraftChain.State.EXECUTING);
        }

        void tick() { assertFalse(chain.tick(new VanillaCraftingTickBudget(1).allowance(0))); }
        void refresh() throws Exception { publish(mock(CraftNodeRuntime.class)); }
        void publish(CraftNodeRuntime rt) throws Exception {
            Method m = AsyncCraftChain.class.getDeclaredMethod("publishIncrementalGraphOutputs", NodeId.class, ConcurrentNodeExecutor.Worker.class);
            m.setAccessible(true); m.invoke(chain, PRODUCER, rt);
        }
    }
}
