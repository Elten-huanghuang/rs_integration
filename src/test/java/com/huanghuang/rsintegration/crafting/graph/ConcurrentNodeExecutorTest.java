package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.model.OutputKind;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrentNodeExecutorTest extends BootstrapTest {

    @Test
    void observesAllLeavesBeforeUnlockingJoin() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING,
                ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(2), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2);

        executor.tick();
        assertEquals(2, executor.runningCount());
        executor.tick();
        assertEquals(DagScheduler.NodeState.SUCCEEDED, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
        assertEquals(DagScheduler.NodeState.BLOCKED, scheduler.state(new NodeId(2)));
        executor.tick();
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(2)));
        executor.tick();

        assertTrue(executor.isTerminal());
    }

    @Test
    void failureStopsDispatchAndLetsSiblingReachTerminalObservation() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        FakeWorker failing = new FakeWorker(ConcurrentNodeExecutor.Observation.FAILED);
        FakeWorker sibling = new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING,
                ConcurrentNodeExecutor.Observation.SUCCEEDED);
        Map<NodeId, FakeWorker> workers = Map.of(new NodeId(0), failing, new NodeId(1), sibling);
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2);

        executor.tick();
        executor.tick();

        assertTrue(scheduler.isStopping());
        assertEquals(1, sibling.stopCalls.get());
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
        executor.tick();
        assertTrue(executor.isTerminal());
        assertEquals(1, failing.cleanupCalls.get());
    }

    @Test
    void readyNonExclusiveNodeRunsBeforeExclusiveNode() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING,
                ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING,
                ConcurrentNodeExecutor.Observation.SUCCEEDED));
        // Node 0 is exclusive; node 1 is not. cap=2 would normally start both.
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2,
                nodeId -> nodeId.equals(new NodeId(0)));

        executor.tick();
        // Prefer the safe leaf so the exclusive candidate cannot split a safe batch.
        assertEquals(1, executor.runningCount());
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
    }

    @Test
    void readyExclusiveNodeDoesNotHideLaterSafeNode() {
        DagScheduler scheduler = new DagScheduler(threeLeafJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        workers.put(new NodeId(2), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        ConcurrentNodeExecutor.AdmissionWorkerFactory factory = nodeId ->
                ConcurrentNodeExecutor.StartResult.started(workers.get(nodeId));
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, factory, 2,
                nodeId -> nodeId.equals(new NodeId(1)),
                (nodeId, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                1, 10);

        executor.tick(); // Tick budget starts safe node 0 only.
        assertEquals(1, executor.runningCount());
        executor.tick(); // Skip exclusive node 1 and admit safe node 2.
        assertEquals(2, executor.runningCount());
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(1)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(2)));
    }

    @Test
    void allExclusiveNodesDegradeToSerialUnderHighCap() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(2), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        // Everything exclusive; cap=2 must still never overlap.
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2,
                nodeId -> true);

        executor.tick();
        assertEquals(1, executor.runningCount());
        executor.tick();
        assertEquals(1, executor.runningCount());
        executor.tick();
        assertEquals(1, executor.runningCount());
        executor.tick();
        assertTrue(executor.isTerminal());
    }

    @Test
    void transientAdmissionConflictDoesNotBlockReadySibling() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        AtomicInteger starts = new AtomicInteger();
        ConcurrentNodeExecutor.AdmissionWorkerFactory factory = nodeId -> {
            if (nodeId.equals(new NodeId(0)) && starts.getAndIncrement() == 0) {
                return ConcurrentNodeExecutor.StartResult.retry();
            }
            return ConcurrentNodeExecutor.StartResult.started(
                    new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        };
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler, factory, 1, nodeId -> false);

        executor.tick();
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
        assertEquals(1, executor.runningCount());
    }

    @Test
    void retryFactoryMustLeaveClaimOwnedByExecutor() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        ConcurrentNodeExecutor.AdmissionWorkerFactory factory = nodeId -> {
            assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(nodeId));
            return ConcurrentNodeExecutor.StartResult.retry();
        };
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler, factory, 1, nodeId -> false);

        executor.tick();

        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(0)));
        assertEquals(0, executor.runningCount());
    }

    @Test
    void retryProbesAreBoundedAndRotateAcrossTicks() {
        int limit = ConcurrentNodeExecutor.MAX_DISPATCH_PROBES_PER_TICK;
        DagScheduler scheduler = new DagScheduler(independentNodes(limit * 2));
        List<NodeId> attempted = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler, (ConcurrentNodeExecutor.AdmissionWorkerFactory) node -> {
                    attempted.add(node);
                    return ConcurrentNodeExecutor.StartResult.retry();
                }, 1, node -> false,
                (node, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                1, Integer.MAX_VALUE);

        executor.tick();
        assertEquals(limit, attempted.size());
        executor.tick();
        assertEquals(limit * 2, attempted.size());
        assertEquals(limit * 2, attempted.stream().distinct().count());
        assertEquals(limit * 2, scheduler.readyCount());
    }

    @Test
    void boundedCandidateScanDoesNotStarveLaterDispatchableNodes() {
        int limit = ConcurrentNodeExecutor.MAX_DISPATCH_PROBES_PER_TICK;
        DagScheduler scheduler = new DagScheduler(independentNodes(limit + 1));
        NodeId last = new NodeId(limit);
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler, (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(
                                new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING)),
                1, node -> false, (node, worker) -> { },
                (node, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                (node, worker) -> { }, 1, Integer.MAX_VALUE, last::equals);

        executor.tick();
        assertEquals(0, executor.runningCount());
        executor.tick();
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(last));
    }

    @Test
    void timeBudgetStopsNewProbesAndDefersObservationUntilNextSlice() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger observations = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler, (ConcurrentNodeExecutor.AdmissionWorkerFactory) node -> {
                    starts.incrementAndGet();
                    allowed.set(false);
                    return ConcurrentNodeExecutor.StartResult.started(() -> {
                        observations.incrementAndGet();
                        return ConcurrentNodeExecutor.Observation.WORKING;
                    });
                }, 2, node -> false);

        executor.tick(allowed::get);
        assertEquals(1, starts.get());
        executor.tick(allowed::get);
        assertEquals(0, observations.get());
        assertEquals(1, starts.get());
        allowed.set(true);
        executor.tick(allowed::get);
        assertEquals(1, observations.get());
        assertEquals(2, starts.get());
    }

    @Test
    void observationResumesBeforeAnyPublicationOrCompletion() {
        DagScheduler scheduler = new DagScheduler(independentNodes(2));
        AtomicBoolean allowed = new AtomicBoolean(true);
        List<Integer> observed = new ArrayList<>();
        List<Integer> published = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(() -> {
                            observed.add(node.value());
                            if (node.value() == 0) allowed.set(false);
                            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
                        }),
                2, node -> false,
                (node, worker) -> published.add(node.value()),
                (node, worker) -> {
                    completed.add(node.value());
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 2, 2);
        executor.tick();

        executor.tick(allowed::get);
        assertEquals(List.of(0), observed);
        assertTrue(published.isEmpty());
        assertTrue(completed.isEmpty());
        assertTrue(executor.hasPendingRound());

        allowed.set(true);
        executor.tick(allowed::get);
        assertEquals(List.of(0, 1), observed);
        assertEquals(List.of(0, 1), published);
        assertEquals(List.of(0, 1), completed);
        assertTrue(executor.isTerminal());
        assertFalse(executor.hasPendingRound());
    }

    @Test
    void publicationResumesExactlyOnceBeforeCompletionStarts() {
        DagScheduler scheduler = new DagScheduler(independentNodes(2));
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger observed = new AtomicInteger();
        List<Integer> published = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(() -> {
                            observed.incrementAndGet();
                            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
                        }),
                2, node -> false,
                (node, worker) -> {
                    published.add(node.value());
                    if (node.value() == 0) allowed.set(false);
                },
                (node, worker) -> {
                    completed.add(node.value());
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 2, 2);
        executor.tick();

        executor.tick(allowed::get);
        assertEquals(2, observed.get());
        assertEquals(List.of(0), published);
        assertTrue(completed.isEmpty());

        allowed.set(true);
        executor.tick(allowed::get);
        assertEquals(2, observed.get());
        assertEquals(List.of(0, 1), published);
        assertEquals(List.of(0, 1), completed);
        assertTrue(executor.isTerminal());
    }

    @Test
    void pendingWorkerPublicationsMustFinishBeforeSettlement() {
        DagScheduler scheduler = new DagScheduler(singleNodeGraph());
        AtomicInteger observed = new AtomicInteger();
        AtomicInteger published = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        AtomicBoolean pending = new AtomicBoolean(true);
        ConcurrentNodeExecutor.Worker worker = new ConcurrentNodeExecutor.Worker() {
            @Override
            public ConcurrentNodeExecutor.Observation observe() {
                observed.incrementAndGet();
                return ConcurrentNodeExecutor.Observation.SUCCEEDED;
            }

            @Override
            public boolean hasPendingPublications() {
                return pending.get();
            }
        };
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(worker),
                1, node -> false,
                (node, running) -> {
                    if (published.incrementAndGet() == 2) pending.set(false);
                },
                (node, running) -> {
                    completed.incrementAndGet();
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 1, 1);
        executor.tick();
        executor.tick();

        assertTrue(executor.hasPendingRound());
        assertEquals(0, completed.get());
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(0)));
        executor.tick();

        assertEquals(1, observed.get());
        assertEquals(2, published.get());
        assertEquals(1, completed.get());
        assertTrue(executor.isTerminal());
    }

    @Test
    void completionResumesWithoutRepeatingObservationPublicationOrSettlement() {
        DagScheduler scheduler = new DagScheduler(independentNodes(2));
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger observed = new AtomicInteger();
        AtomicInteger published = new AtomicInteger();
        List<Integer> completed = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(() -> {
                            observed.incrementAndGet();
                            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
                        }),
                2, node -> false, (node, worker) -> published.incrementAndGet(),
                (node, worker) -> {
                    completed.add(node.value());
                    if (node.value() == 0) allowed.set(false);
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 2, 2);
        executor.tick();

        executor.tick(allowed::get);
        assertEquals(1, executor.runningCount());
        assertEquals(List.of(0), completed);
        allowed.set(true);
        executor.tick(allowed::get);

        assertEquals(2, observed.get());
        assertEquals(2, published.get());
        assertEquals(List.of(0, 1), completed);
        assertTrue(executor.isTerminal());
    }

    @Test
    void cancellationSettlesOnlyObservedResultsAndCannotUnlockDependents() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        AtomicBoolean allowed = new AtomicBoolean(true);
        List<Integer> observed = new ArrayList<>();
        List<Integer> published = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(() -> {
                            observed.add(node.value());
                            allowed.set(false);
                            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
                        }),
                2, node -> false,
                (node, worker) -> published.add(node.value()),
                (node, worker) -> {
                    completed.add(node.value());
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 2, 3);
        executor.tick();
        executor.tick(allowed::get);

        executor.settleObservedOnStop();
        executor.settleObservedOnStop();

        assertEquals(List.of(0), observed);
        assertEquals(List.of(0), published);
        assertEquals(List.of(0), completed);
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
        assertFalse(executor.hasPendingRound());
    }

    @Test
    void shutdownResumesPartialPublicationAndDrainsWithoutDuplicatingResults() {
        DagScheduler scheduler = new DagScheduler(independentNodes(2));
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger observed = new AtomicInteger();
        List<Integer> published = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node ->
                        ConcurrentNodeExecutor.StartResult.started(() -> {
                            observed.incrementAndGet();
                            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
                        }),
                2, node -> false,
                (node, worker) -> {
                    published.add(node.value());
                    allowed.set(false);
                },
                (node, worker) -> {
                    completed.add(node.value());
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 2, 2);
        executor.tick();
        executor.tick(allowed::get);
        executor.quiesceOnce();

        assertEquals(2, observed.get());
        assertEquals(List.of(0, 1), published);
        assertEquals(List.of(0, 1), completed);
        assertTrue(executor.isTerminal());
    }

    @Test
    void shutdownReobservesWorkingResultFromPausedRoundWithoutStartingNewWork() {
        DagScheduler scheduler = new DagScheduler(independentNodes(2));
        AtomicBoolean allowed = new AtomicBoolean(true);
        AtomicInteger observed = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) node -> {
                    started.incrementAndGet();
                    return ConcurrentNodeExecutor.StartResult.started(() -> {
                        int count = observed.incrementAndGet();
                        allowed.set(false);
                        return count == 1 ? ConcurrentNodeExecutor.Observation.WORKING
                                : ConcurrentNodeExecutor.Observation.SUCCEEDED;
                    });
                }, 1, node -> false,
                (node, running) -> { },
                (node, running) -> {
                    completed.incrementAndGet();
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                }, 1, 2);
        executor.tick();
        executor.tick(allowed::get);
        assertTrue(executor.hasPendingRound());

        executor.quiesceOnce();

        assertEquals(1, started.get());
        assertEquals(2, observed.get());
        assertEquals(1, completed.get());
        assertTrue(executor.isTerminal());
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(1)));
    }

    @Test
    void completionRetryReleasesAndRedispatchesTheNode() {
        DagScheduler scheduler = new DagScheduler(singleNodeGraph());
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger completions = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) nodeId -> {
                    starts.incrementAndGet();
                    return ConcurrentNodeExecutor.StartResult.started(
                            new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
                },
                1, nodeId -> false,
                (nodeId, worker) -> completions.incrementAndGet() == 1
                        ? ConcurrentNodeExecutor.CompletionStatus.RETRY
                        : ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                1, 10);

        executor.tick();
        executor.tick();

        assertEquals(2, starts.get());
        assertEquals(1, completions.get());
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(0)));

        executor.tick();
        assertEquals(2, completions.get());
        assertEquals(DagScheduler.NodeState.SUCCEEDED, scheduler.state(new NodeId(0)));
    }

    @Test
    void perTickDispatchBudgetSpreadsReadyNodesAcrossTicks() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        ConcurrentNodeExecutor.AdmissionWorkerFactory factory = nodeId ->
                ConcurrentNodeExecutor.StartResult.started(workers.get(nodeId));
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, factory, 2,
                nodeId -> false, (nodeId, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                1, 10);

        executor.tick();
        assertEquals(1, executor.runningCount());
        executor.tick();
        assertEquals(2, executor.runningCount());
    }

    @Test
    void dispatchFilterLeavesSynchronousNodeForItsOwner() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        AtomicInteger starts = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(
                scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) nodeId -> {
                    starts.incrementAndGet();
                    return ConcurrentNodeExecutor.StartResult.started(
                            new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
                },
                2, nodeId -> false,
                (nodeId, worker) -> { },
                (nodeId, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                (nodeId, worker) -> { },
                2, 10,
                nodeId -> nodeId.equals(new NodeId(1)));

        executor.tick();

        assertEquals(1, starts.get());
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
    }

    @Test
    void exclusivityDecisionIsCachedPerNode() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        AtomicInteger decisions = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2,
                nodeId -> {
                    decisions.incrementAndGet();
                    return false;
                });

        executor.tick();
        executor.tick();

        assertEquals(2, executor.runningCount());
        assertEquals(2, decisions.get());
    }

    @Test
    void perCraftDispatchBudgetStopsAdditionalStarts() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        ConcurrentNodeExecutor.AdmissionWorkerFactory factory = nodeId ->
                ConcurrentNodeExecutor.StartResult.completed();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, factory, 2,
                nodeId -> false, (nodeId, worker) -> ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED,
                2, 1);

        executor.tick();
        assertEquals(1, scheduler.countSucceeded());
        assertEquals(1, scheduler.readyCount());
        executor.tick();
        assertEquals(1, scheduler.countSucceeded());
    }

    @Test
    void staleCompletionSettlesButCannotUnlockAfterStopEpoch() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        FakeWorker worker = new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED);
        AtomicInteger completions = new AtomicInteger();
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                (ConcurrentNodeExecutor.AdmissionWorkerFactory) nodeId ->
                        ConcurrentNodeExecutor.StartResult.started(worker),
                1, nodeId -> false,
                (nodeId, completedWorker) -> {
                    completions.incrementAndGet();
                    return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                });

        executor.tick();
        executor.stopScheduling();
        executor.tick();

        assertEquals(1, completions.get());
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
        assertEquals(0, scheduler.readyCount());
    }

    @Test
    void quiesceObservesAndSettlesWithoutDispatchingReadyNodes() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.SUCCEEDED));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 1);

        executor.tick();
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(1)));

        executor.quiesceOnce();

        assertEquals(0, executor.runningCount());
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(1)));
        assertTrue(executor.isTerminal());
    }

    @Test
    void legacyConstructorTreatsEveryNodeAsConcurrencySafe() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        Map<NodeId, FakeWorker> workers = new HashMap<>();
        workers.put(new NodeId(0), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        workers.put(new NodeId(1), new FakeWorker(ConcurrentNodeExecutor.Observation.WORKING));
        ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler, workers::get, 2);

        executor.tick();
        // Both independent leaves run together — the pre-exclusivity behaviour.
        assertEquals(2, executor.runningCount());
    }

    private static final class FakeWorker implements ConcurrentNodeExecutor.Worker {
        final Queue<ConcurrentNodeExecutor.Observation> observations = new ArrayDeque<>();
        final AtomicInteger stopCalls = new AtomicInteger();
        final AtomicInteger cleanupCalls = new AtomicInteger();

        FakeWorker(ConcurrentNodeExecutor.Observation... observations) {
            this.observations.addAll(List.of(observations));
        }

        @Override
        public ConcurrentNodeExecutor.Observation observe() {
            ConcurrentNodeExecutor.Observation observation = observations.poll();
            return observation == null ? ConcurrentNodeExecutor.Observation.WORKING : observation;
        }

        @Override
        public void stopDispatch() {
            stopCalls.incrementAndGet();
        }

        @Override
        public void cleanupFailure() {
            cleanupCalls.incrementAndGet();
        }
    }

    private static CraftPlanGraph forkJoinGraph() {
        NodeId leftId = new NodeId(0);
        NodeId rightId = new NodeId(1);
        NodeId joinId = new NodeId(2);
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        MaterialKey gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        MaterialKey result = MaterialKey.of(new ItemStack(Items.DIAMOND));
        OutputPortId leftOutput = new OutputPortId(leftId, 0);
        OutputPortId rightOutput = new OutputPortId(rightId, 0);
        OutputPortId joinOutput = new OutputPortId(joinId, 0);
        InputPortId joinLeft = new InputPortId(joinId, 0);
        InputPortId joinRight = new InputPortId(joinId, 1);
        CraftNode left = node(leftId, "left", List.of(),
                List.of(OutputDeclaration.item(leftOutput, iron, 1, OutputKind.PRIMARY)));
        CraftNode right = node(rightId, "right", List.of(),
                List.of(OutputDeclaration.item(rightOutput, gold, 1, OutputKind.PRIMARY)));
        CraftNode join = node(joinId, "join", List.of(
                new InputDemand(joinLeft, Ingredient.of(Items.IRON_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.IRON_INGOT)),
                new InputDemand(joinRight, Ingredient.of(Items.GOLD_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.GOLD_INGOT))),
                List.of(OutputDeclaration.item(joinOutput, result, 1, OutputKind.PRIMARY)));
        return new CraftPlanGraph(1, List.of(left, right, join), List.of(
                new MaterialAllocation(new AllocationId(0), joinLeft,
                        new MaterialSource.ProducerOutput(leftOutput), iron, 1),
                new MaterialAllocation(new AllocationId(1), joinRight,
                        new MaterialSource.ProducerOutput(rightOutput), gold, 1)),
                List.of(new RootDemand(Ingredient.of(Items.DIAMOND), 1, 0,
                        new ItemStack(Items.DIAMOND), List.of(new RootAllocation(
                        new MaterialSource.ProducerOutput(joinOutput), result, 1)))),
                List.of(), List.of(leftId, rightId, joinId));
    }

    private static CraftPlanGraph singleNodeGraph() {
        NodeId nodeId = new NodeId(0);
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        OutputPortId output = new OutputPortId(nodeId, 0);
        CraftNode only = node(nodeId, "only", List.of(),
                List.of(OutputDeclaration.item(output, iron, 1, OutputKind.PRIMARY)));
        return new CraftPlanGraph(1, List.of(only), List.of(),
                List.of(new RootDemand(Ingredient.of(Items.IRON_INGOT), 1, 0,
                        new ItemStack(Items.IRON_INGOT),
                        List.of(new RootAllocation(
                                new MaterialSource.ProducerOutput(output), iron, 1)))),
                List.of(), List.of(nodeId));
    }

    private static CraftPlanGraph independentNodes(int count) {
        List<CraftNode> nodes = new ArrayList<>();
        List<NodeId> order = new ArrayList<>();
        List<RootDemand> roots = new ArrayList<>();
        MaterialKey material = MaterialKey.of(new ItemStack(Items.DIAMOND));
        for (int index = 0; index < count; index++) {
            NodeId id = new NodeId(index);
            OutputPortId output = new OutputPortId(id, 0);
            order.add(id);
            nodes.add(node(id, "queued_" + index, List.of(),
                    List.of(OutputDeclaration.item(output, material, 1, OutputKind.PRIMARY))));
            roots.add(new RootDemand(Ingredient.of(Items.DIAMOND), 1, 0,
                    new ItemStack(Items.DIAMOND), List.of(new RootAllocation(
                    new MaterialSource.ProducerOutput(output), material, 1))));
        }
        return new CraftPlanGraph(1, nodes, List.of(), roots, List.of(), order);
    }

    private static CraftPlanGraph threeLeafJoinGraph() {
        NodeId firstId = new NodeId(0);
        NodeId exclusiveId = new NodeId(1);
        NodeId lastId = new NodeId(2);
        NodeId joinId = new NodeId(3);
        MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        MaterialKey gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        MaterialKey copper = MaterialKey.of(new ItemStack(Items.COPPER_INGOT));
        MaterialKey result = MaterialKey.of(new ItemStack(Items.DIAMOND));
        OutputPortId firstOutput = new OutputPortId(firstId, 0);
        OutputPortId exclusiveOutput = new OutputPortId(exclusiveId, 0);
        OutputPortId lastOutput = new OutputPortId(lastId, 0);
        OutputPortId joinOutput = new OutputPortId(joinId, 0);
        InputPortId joinFirst = new InputPortId(joinId, 0);
        InputPortId joinExclusive = new InputPortId(joinId, 1);
        InputPortId joinLast = new InputPortId(joinId, 2);
        CraftNode first = node(firstId, "first", List.of(),
                List.of(OutputDeclaration.item(firstOutput, iron, 1, OutputKind.PRIMARY)));
        CraftNode exclusive = node(exclusiveId, "exclusive", List.of(),
                List.of(OutputDeclaration.item(exclusiveOutput, gold, 1, OutputKind.PRIMARY)));
        CraftNode last = node(lastId, "last", List.of(),
                List.of(OutputDeclaration.item(lastOutput, copper, 1, OutputKind.PRIMARY)));
        CraftNode join = node(joinId, "join", List.of(
                new InputDemand(joinFirst, Ingredient.of(Items.IRON_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.IRON_INGOT)),
                new InputDemand(joinExclusive, Ingredient.of(Items.GOLD_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.GOLD_INGOT)),
                new InputDemand(joinLast, Ingredient.of(Items.COPPER_INGOT), 1,
                        DemandRole.CONSUMED, new ItemStack(Items.COPPER_INGOT))),
                List.of(OutputDeclaration.item(joinOutput, result, 1, OutputKind.PRIMARY)));
        return new CraftPlanGraph(1, List.of(first, exclusive, last, join), List.of(
                new MaterialAllocation(new AllocationId(0), joinFirst,
                        new MaterialSource.ProducerOutput(firstOutput), iron, 1),
                new MaterialAllocation(new AllocationId(1), joinExclusive,
                        new MaterialSource.ProducerOutput(exclusiveOutput), gold, 1),
                new MaterialAllocation(new AllocationId(2), joinLast,
                        new MaterialSource.ProducerOutput(lastOutput), copper, 1)),
                List.of(new RootDemand(Ingredient.of(Items.DIAMOND), 1, 0,
                        new ItemStack(Items.DIAMOND), List.of(new RootAllocation(
                        new MaterialSource.ProducerOutput(joinOutput), result, 1)))),
                List.of(), List.of(firstId, exclusiveId, lastId, joinId));
    }

    private static CraftNode node(NodeId id, String name, List<InputDemand> inputs,
                                  List<OutputDeclaration> outputs) {
        return new CraftNode(id, new ResourceLocation("test", name), ModType.GENERIC.id(),
                new ResourceLocation("minecraft", "crafting"), 1, List.of(), List.of(), false,
                null, null, inputs, outputs);
    }
}
