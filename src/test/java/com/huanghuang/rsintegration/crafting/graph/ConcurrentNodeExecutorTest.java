package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor.*;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler.NodeState;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.Predicate;

import static com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor.Observation.FAILED;
import static com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor.Observation.WORKING;
import static com.huanghuang.rsintegration.crafting.graph.DagScheduler.NodeState.*;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;

class ConcurrentNodeExecutorTest extends BootstrapTest {

    @Test void observesAllLeavesBeforeUnlockingJoin() {
        var s = forkJoin();
        var w = workerMap(worker(Observation.SUCCEEDED), worker(WORKING, Observation.SUCCEEDED), worker(Observation.SUCCEEDED));
        var exec = new ConcurrentNodeExecutor(s, w::get, 2);

        exec.tick();
        assertEquals(2, exec.runningCount());
        exec.tick();
        assertStates(s, NodeState.SUCCEEDED, RUNNING, BLOCKED);
        exec.tick();
        assertEquals(RUNNING, s.state(nid(2)));
        exec.tick();
        assertTrue(exec.isTerminal());
    }

    @Test void failureStopsDispatchAndLetsSiblingReachTerminalObservation() {
        var s = forkJoin();
        var failing = worker(FAILED);
        var sibling = worker(WORKING, Observation.SUCCEEDED);
        var w = Map.of(nid(0), failing, nid(1), sibling);
        var exec = new ConcurrentNodeExecutor(s, w::get, 2);

        tick(exec, 2);
        assertTrue(s.isStopping());
        assertEquals(1, sibling.stopCalls.get());
        assertEquals(CANCELLED, s.state(nid(2)));
        exec.tick();
        assertTrue(exec.isTerminal());
        assertEquals(1, failing.cleanupCalls.get());
    }

    @Test void readyNonExclusiveNodeRunsBeforeExclusiveNode() {
        var s = forkJoin();
        var w = workerMap(worker(WORKING, Observation.SUCCEEDED), worker(WORKING, Observation.SUCCEEDED));
        var exec = new ConcurrentNodeExecutor(s, w::get, 2, nid(0)::equals);

        exec.tick();
        assertEquals(1, exec.runningCount());
        assertStates(s, READY, RUNNING);
    }

    @Test void readyExclusiveNodeDoesNotHideLaterSafeNode() {
        var s = threeLeafJoin();
        var w = workerMap(worker(WORKING), worker(WORKING), worker(WORKING));
        var exec = exec(s, n -> StartResult.started(w.get(n)), 2, nid(1)::equals, (n, cw) -> CompletionStatus.SUCCEEDED, 1, 10);

        exec.tick();
        assertEquals(1, exec.runningCount());
        exec.tick();
        assertEquals(2, exec.runningCount());
        assertEquals(READY, s.state(nid(1)));
        assertEquals(RUNNING, s.state(nid(2)));
    }

    @Test void allExclusiveNodesDegradeToSerialUnderHighCap() {
        var s = forkJoin();
        var w = workerMap(worker(Observation.SUCCEEDED), worker(Observation.SUCCEEDED), worker(Observation.SUCCEEDED));
        var exec = new ConcurrentNodeExecutor(s, w::get, 2, n -> true);

        for (int i = 0; i < 3; i++) {
            exec.tick();
            assertEquals(1, exec.runningCount());
        }
        exec.tick();
        assertTrue(exec.isTerminal());
    }

    @Test void transientAdmissionConflictDoesNotBlockReadySibling() {
        var s = forkJoin();
        var starts = new AtomicInteger();
        var exec = exec(s, n -> n.equals(nid(0)) && starts.getAndIncrement() == 0
                ? StartResult.retry() : StartResult.started(worker(WORKING)), 1);

        exec.tick();
        assertStates(s, READY, RUNNING);
        assertEquals(1, exec.runningCount());
    }

    @Test void retryFactoryMustLeaveClaimOwnedByExecutor() {
        var s = forkJoin();
        var exec = exec(s, n -> { assertEquals(RUNNING, s.state(n)); return StartResult.retry(); }, 1);

        exec.tick();
        assertEquals(READY, s.state(nid(0)));
        assertEquals(0, exec.runningCount());
    }

    @Test void retryProbesAreBoundedAndRotateAcrossTicks() {
        int limit = ConcurrentNodeExecutor.MAX_DISPATCH_PROBES_PER_TICK;
        var s = indep(limit * 2);
        var attempted = new ArrayList<NodeId>();
        var exec = exec(s, n -> { attempted.add(n); return StartResult.retry(); },
                1, n -> false, (n, w) -> CompletionStatus.SUCCEEDED, 1, Integer.MAX_VALUE);

        exec.tick();
        assertEquals(limit, attempted.size());
        exec.tick();
        assertEquals(limit * 2, attempted.size());
        assertEquals(limit * 2, attempted.stream().distinct().count());
        assertEquals(limit * 2, s.readyCount());
    }

    @Test void boundedCandidateScanDoesNotStarveLaterDispatchableNodes() {
        int limit = ConcurrentNodeExecutor.MAX_DISPATCH_PROBES_PER_TICK;
        var s = indep(limit + 1);
        var last = nid(limit);
        var exec = filteredExec(s, n -> StartResult.started(worker(WORKING)), 1, 1, Integer.MAX_VALUE, last::equals);

        exec.tick();
        assertEquals(0, exec.runningCount());
        exec.tick();
        assertEquals(RUNNING, s.state(last));
    }

    @Test void timeBudgetStopsNewProbesAndDefersObservationUntilNextSlice() {
        var s = forkJoin();
        var allowed = new AtomicBoolean(true);
        AtomicInteger observations = new AtomicInteger(), starts = new AtomicInteger();
        var exec = exec(s, n -> {
            starts.incrementAndGet();
            allowed.set(false);
            return StartResult.started(() -> { observations.incrementAndGet(); return WORKING; });
        }, 2);

        exec.tick(allowed::get);
        assertEquals(1, starts.get());
        exec.tick(allowed::get);
        assertEquals(0, observations.get());
        assertEquals(1, starts.get());
        allowed.set(true);
        exec.tick(allowed::get);
        assertEquals(1, observations.get());
        assertEquals(2, starts.get());
    }

    @Test void observationResumesBeforeAnyPublicationOrCompletion() {
        var t = new RoundTracker();
        var exec = t.executor(indep(2), 2, 2, 2,
                n -> StartResult.started(() -> { t.obs.add(n.value()); if (n.value() == 0) t.allowed.set(false); return Observation.SUCCEEDED; }),
                t::recordPub, t::recordComp);
        exec.tick();
        exec.tick(t.allowed::get);
        assertEquals(List.of(0), t.obs);
        assertTrue(t.pub.isEmpty());
        assertTrue(t.comp.isEmpty());
        assertTrue(exec.hasPendingRound());

        t.resume(exec);
        assertEquals(List.of(0, 1), t.obs);
        assertEquals(List.of(0, 1), t.pub);
        assertEquals(List.of(0, 1), t.comp);
        assertTrue(exec.isTerminal());
        assertFalse(exec.hasPendingRound());
    }

    @Test void publicationResumesExactlyOnceBeforeCompletionStarts() {
        var t = new RoundTracker();
        var exec = t.executor(indep(2), 2, 2, 2, t.countingOk(),
                (n, w) -> { t.pub.add(n.value()); if (n.value() == 0) t.allowed.set(false); }, t::recordComp);
        exec.tick();
        exec.tick(t.allowed::get);
        assertEquals(2, t.obsCount.get());
        assertEquals(List.of(0), t.pub);
        assertTrue(t.comp.isEmpty());

        t.resume(exec);
        assertEquals(2, t.obsCount.get());
        assertEquals(List.of(0, 1), t.pub);
        assertEquals(List.of(0, 1), t.comp);
        assertTrue(exec.isTerminal());
    }

    @Test void pendingWorkerPublicationsMustFinishBeforeSettlement() {
        var s = single();
        AtomicInteger observed = new AtomicInteger(), published = new AtomicInteger(), completed = new AtomicInteger();
        var pending = new AtomicBoolean(true);
        Worker worker = new Worker() {
            @Override public Observation observe() { observed.incrementAndGet(); return Observation.SUCCEEDED; }
            @Override public boolean hasPendingPublications() { return pending.get(); }
        };
        var exec = roundExec(s, n -> StartResult.started(worker), 1,
                (n, w) -> { if (published.incrementAndGet() == 2) pending.set(false); },
                (n, w) -> { completed.incrementAndGet(); return CompletionStatus.SUCCEEDED; }, 1, 1);
        tick(exec, 2);
        assertTrue(exec.hasPendingRound());
        assertEquals(0, completed.get());
        assertEquals(RUNNING, s.state(nid(0)));

        exec.tick();
        assertEquals(1, observed.get());
        assertEquals(2, published.get());
        assertEquals(1, completed.get());
        assertTrue(exec.isTerminal());
    }

    @Test void completionResumesWithoutRepeatingObservationPublicationOrSettlement() {
        var t = new RoundTracker();
        var exec = t.executor(indep(2), 2, 2, 2, t.countingOk(), (n, w) -> t.pubCount.incrementAndGet(), (n, w) -> {
            t.comp.add(n.value());
            if (n.value() == 0) t.allowed.set(false);
            return CompletionStatus.SUCCEEDED;
        });
        exec.tick();
        exec.tick(t.allowed::get);
        assertEquals(1, exec.runningCount());
        assertEquals(List.of(0), t.comp);

        t.resume(exec);
        assertEquals(2, t.obsCount.get());
        assertEquals(2, t.pubCount.get());
        assertEquals(List.of(0, 1), t.comp);
        assertTrue(exec.isTerminal());
    }

    @Test void cancellationSettlesOnlyObservedResultsAndCannotUnlockDependents() {
        var s = forkJoin();
        var t = new RoundTracker();
        var exec = t.executor(s, 2, 2, 3,
                n -> StartResult.started(() -> { t.obs.add(n.value()); t.allowed.set(false); return Observation.SUCCEEDED; }),
                t::recordPub, t::recordComp);
        exec.tick();
        exec.tick(t.allowed::get);
        exec.settleObservedOnStop();
        exec.settleObservedOnStop();

        assertEquals(List.of(0), t.obs);
        assertEquals(List.of(0), t.pub);
        assertEquals(List.of(0), t.comp);
        assertStates(s, CANCELLED, RUNNING, CANCELLED);
        assertFalse(exec.hasPendingRound());
    }

    @Test void shutdownResumesPartialPublicationAndDrainsWithoutDuplicatingResults() {
        var t = new RoundTracker();
        var exec = t.executor(indep(2), 2, 2, 2, t.countingOk(),
                (n, w) -> { t.pub.add(n.value()); t.allowed.set(false); }, t::recordComp);
        exec.tick();
        exec.tick(t.allowed::get);
        exec.quiesceOnce();

        assertEquals(2, t.obsCount.get());
        assertEquals(List.of(0, 1), t.pub);
        assertEquals(List.of(0, 1), t.comp);
        assertTrue(exec.isTerminal());
    }

    @Test void shutdownReobservesWorkingResultFromPausedRoundWithoutStartingNewWork() {
        var s = indep(2);
        var t = new RoundTracker();
        var started = new AtomicInteger();
        var exec = t.executor(s, 1, 1, 2, n -> {
            started.incrementAndGet();
            return StartResult.started(() -> {
                t.allowed.set(false);
                return t.obsCount.incrementAndGet() == 1 ? WORKING : Observation.SUCCEEDED;
            });
        }, (n, w) -> {}, t::recordComp);
        exec.tick();
        exec.tick(t.allowed::get);
        assertTrue(exec.hasPendingRound());

        exec.quiesceOnce();
        assertEquals(1, started.get());
        assertEquals(2, t.obsCount.get());
        assertEquals(1, t.comp.size());
        assertTrue(exec.isTerminal());
        assertEquals(CANCELLED, s.state(nid(1)));
    }

    @Test void completionRetryReleasesAndRedispatchesTheNode() {
        var s = single();
        AtomicInteger starts = new AtomicInteger(), completions = new AtomicInteger();
        var exec = exec(s, n -> { starts.incrementAndGet(); return StartResult.started(worker(Observation.SUCCEEDED)); },
                1, n -> false, (n, w) -> completions.incrementAndGet() == 1 ? CompletionStatus.RETRY : CompletionStatus.SUCCEEDED, 1, 10);

        tick(exec, 2);
        assertEquals(2, starts.get());
        assertEquals(1, completions.get());
        assertEquals(RUNNING, s.state(nid(0)));

        exec.tick();
        assertEquals(2, completions.get());
        assertEquals(NodeState.SUCCEEDED, s.state(nid(0)));
    }

    @Test void perTickDispatchBudgetSpreadsReadyNodesAcrossTicks() {
        var w = workerMap(worker(WORKING), worker(WORKING));
        var exec = exec(forkJoin(), n -> StartResult.started(w.get(n)), 2,
                n -> false, (n, cw) -> CompletionStatus.SUCCEEDED, 1, 10);

        exec.tick();
        assertEquals(1, exec.runningCount());
        exec.tick();
        assertEquals(2, exec.runningCount());
    }

    @Test void dispatchFilterLeavesSynchronousNodeForItsOwner() {
        var s = forkJoin();
        var starts = new AtomicInteger();
        var exec = filteredExec(s, n -> { starts.incrementAndGet(); return StartResult.started(worker(WORKING)); }, 2, 2, 10, nid(1)::equals);

        exec.tick();
        assertEquals(1, starts.get());
        assertStates(s, READY, RUNNING);
    }

    @Test void exclusivityDecisionIsCachedPerNode() {
        var w = workerMap(worker(WORKING), worker(WORKING));
        var decisions = new AtomicInteger();
        var exec = new ConcurrentNodeExecutor(forkJoin(), w::get, 2, n -> { decisions.incrementAndGet(); return false; });

        tick(exec, 2);
        assertEquals(2, exec.runningCount());
        assertEquals(2, decisions.get());
    }

    @Test void perCraftDispatchBudgetStopsAdditionalStarts() {
        var s = forkJoin();
        var exec = exec(s, n -> StartResult.completed(), 2, n -> false, (n, w) -> CompletionStatus.SUCCEEDED, 2, 1);

        exec.tick();
        assertEquals(1, s.countSucceeded());
        assertEquals(1, s.readyCount());
        exec.tick();
        assertEquals(1, s.countSucceeded());
    }

    @Test void staleCompletionSettlesButCannotUnlockAfterStopEpoch() {
        var s = forkJoin();
        var w = worker(Observation.SUCCEEDED);
        var completions = new AtomicInteger();
        var exec = new ConcurrentNodeExecutor(s, (AdmissionWorkerFactory) n -> StartResult.started(w), 1, n -> false,
                (n, cw) -> { completions.incrementAndGet(); return CompletionStatus.SUCCEEDED; });

        exec.tick();
        exec.stopScheduling();
        exec.tick();
        assertEquals(1, completions.get());
        assertEquals(CANCELLED, s.state(nid(0)));
        assertEquals(CANCELLED, s.state(nid(2)));
        assertEquals(0, s.readyCount());
    }

    @Test void quiesceObservesAndSettlesWithoutDispatchingReadyNodes() {
        var s = forkJoin();
        var w = workerMap(worker(Observation.SUCCEEDED), worker(WORKING));
        var exec = new ConcurrentNodeExecutor(s, w::get, 1);

        exec.tick();
        assertStates(s, RUNNING, READY);
        exec.quiesceOnce();
        assertEquals(0, exec.runningCount());
        assertStates(s, CANCELLED, CANCELLED);
        assertTrue(exec.isTerminal());
    }

    @Test void legacyConstructorTreatsEveryNodeAsConcurrencySafe() {
        var w = workerMap(worker(WORKING), worker(WORKING));
        var exec = new ConcurrentNodeExecutor(forkJoin(), w::get, 2);
        exec.tick();
        assertEquals(2, exec.runningCount());
    }

    // ── Local Builders & Fixtures ──

    private static NodeId nid(int i) { return new NodeId(i); }
    private static FakeWorker worker(Observation... obs) { return new FakeWorker(obs); }
    private static void tick(ConcurrentNodeExecutor exec, int times) { for (int i = 0; i < times; i++) exec.tick(); }
    private static void assertStates(DagScheduler s, NodeState... expected) {
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], s.state(nid(i)));
    }

    private static Map<NodeId, FakeWorker> workerMap(FakeWorker... list) {
        var map = new HashMap<NodeId, FakeWorker>();
        for (int i = 0; i < list.length; i++) map.put(nid(i), list[i]);
        return map;
    }

    private static final class RoundTracker {
        final AtomicBoolean allowed = new AtomicBoolean(true);
        final List<Integer> obs = new ArrayList<>(), pub = new ArrayList<>(), comp = new ArrayList<>();
        final AtomicInteger obsCount = new AtomicInteger(), pubCount = new AtomicInteger();

        AdmissionWorkerFactory countingOk() {
            return n -> StartResult.started(() -> { obsCount.incrementAndGet(); return Observation.SUCCEEDED; });
        }
        void recordPub(NodeId n, Worker w) { pub.add(n.value()); }
        CompletionStatus recordComp(NodeId n, Worker w) { comp.add(n.value()); return CompletionStatus.SUCCEEDED; }
        void resume(ConcurrentNodeExecutor exec) { allowed.set(true); exec.tick(allowed::get); }
        ConcurrentNodeExecutor executor(DagScheduler s, int cap, int perTick, int perCraft,
                AdmissionWorkerFactory f, PublicationHandler p, CompletionHandler c) {
            return roundExec(s, f, cap, p, c, perTick, perCraft);
        }
    }

    private static ConcurrentNodeExecutor exec(DagScheduler s, AdmissionWorkerFactory f, int cap) {
        return new ConcurrentNodeExecutor(s, f, cap, n -> false);
    }

    private static ConcurrentNodeExecutor exec(DagScheduler s, AdmissionWorkerFactory f, int cap,
            ExclusivityOracle ex, CompletionHandler comp, int perTick, int perCraft) {
        return new ConcurrentNodeExecutor(s, f, cap, ex, comp, perTick, perCraft);
    }

    private static ConcurrentNodeExecutor roundExec(DagScheduler s, AdmissionWorkerFactory f, int cap,
            PublicationHandler pub, CompletionHandler comp, int perTick, int perCraft) {
        return new ConcurrentNodeExecutor(s, f, cap, n -> false, pub, comp, perTick, perCraft);
    }

    private static ConcurrentNodeExecutor filteredExec(DagScheduler s, AdmissionWorkerFactory f,
            int cap, int perTick, int perCraft, Predicate<NodeId> filter) {
        return new ConcurrentNodeExecutor(s, f, cap, n -> false, (n, w) -> {},
                (n, w) -> CompletionStatus.SUCCEEDED, (n, w) -> {}, perTick, perCraft, filter);
    }

    private static final class FakeWorker implements Worker {
        final Queue<Observation> observations = new ArrayDeque<>();
        final AtomicInteger stopCalls = new AtomicInteger(), cleanupCalls = new AtomicInteger();
        FakeWorker(Observation... obs) { observations.addAll(List.of(obs)); }
        @Override public Observation observe() { var o = observations.poll(); return o == null ? WORKING : o; }
        @Override public void stopDispatch() { stopCalls.incrementAndGet(); }
        @Override public void cleanupFailure() { cleanupCalls.incrementAndGet(); }
    }

    private static DagScheduler forkJoin() { return new DagScheduler(joinGraph(Items.IRON_INGOT, Items.GOLD_INGOT)); }
    private static DagScheduler threeLeafJoin() { return new DagScheduler(joinGraph(Items.IRON_INGOT, Items.GOLD_INGOT, Items.COPPER_INGOT)); }
    private static DagScheduler single() { return new DagScheduler(independentNodes(1, Items.IRON_INGOT)); }
    private static DagScheduler indep(int count) { return new DagScheduler(independentNodes(count, Items.DIAMOND)); }

    private static CraftPlanGraph joinGraph(Item... leafItems) {
        List<CraftNode> nodes = new ArrayList<>();
        List<NodeId> order = new ArrayList<>();
        List<InputDemand> joinInputs = new ArrayList<>();
        List<MaterialAllocation> allocs = new ArrayList<>();
        var joinId = nid(leafItems.length);
        for (int i = 0; i < leafItems.length; i++) {
            NodeId id = nid(i);
            OutputPortId out = new OutputPortId(id, 0);
            InputPortId in = new InputPortId(joinId, i);
            MaterialKey mat = MaterialKey.of(new ItemStack(leafItems[i]));
            nodes.add(node(id, "leaf_" + i, List.of(), out, mat));
            joinInputs.add(new InputDemand(in, Ingredient.of(leafItems[i]), 1, DemandRole.CONSUMED, new ItemStack(leafItems[i])));
            allocs.add(new MaterialAllocation(new AllocationId(i), in, new MaterialSource.ProducerOutput(out), mat, 1));
            order.add(id);
        }
        var result = MaterialKey.of(new ItemStack(Items.DIAMOND));
        var joinOut = new OutputPortId(joinId, 0);
        nodes.add(node(joinId, "join", joinInputs, joinOut, result));
        order.add(joinId);
        return new CraftPlanGraph(1, nodes, allocs, List.of(rootFor(Items.DIAMOND, joinOut, result)), List.of(), order);
    }

    private static CraftPlanGraph independentNodes(int count, Item item) {
        List<CraftNode> nodes = new ArrayList<>();
        List<NodeId> order = new ArrayList<>();
        List<RootDemand> roots = new ArrayList<>();
        var mat = MaterialKey.of(new ItemStack(item));
        for (int i = 0; i < count; i++) {
            var id = nid(i);
            var out = new OutputPortId(id, 0);
            order.add(id);
            nodes.add(node(id, "queued_" + i, List.of(), out, mat));
            roots.add(rootFor(item, out, mat));
        }
        return new CraftPlanGraph(1, nodes, List.of(), roots, List.of(), order);
    }

    private static RootDemand rootFor(Item item, OutputPortId out, MaterialKey mat) {
        return new RootDemand(Ingredient.of(item), 1, 0, new ItemStack(item),
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(out), mat, 1)));
    }

    private static CraftNode node(NodeId id, String name, List<InputDemand> inputs, OutputPortId out, MaterialKey mat) {
        return new CraftNode(id, id(name), ModType.GENERIC.id(), id("minecraft:crafting"), 1,
                List.of(), List.of(), false, null, null, inputs,
                List.of(OutputDeclaration.item(out, mat, 1, OutputKind.PRIMARY)));
    }
}
