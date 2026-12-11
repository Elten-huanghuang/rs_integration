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

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DagSchedulerTest extends BootstrapTest {
    @Test
    void retryWaitsForRelocatedProducersWithoutResettingRunningSiblings() {
        CraftPlanGraph original = forkJoinGraph();
        DagScheduler scheduler = new DagScheduler(original);
        List<NodeId> running = scheduler.claimReady(2);
        NodeId target = running.get(0);
        CraftPlanGraph supplement = SupplementalGraph.relocate(original, 3);
        scheduler.appendForRetry(target, supplement);
        scheduler.releaseClaim(target);
        scheduler.refreshBlocked(id -> id.equals(target));
        assertEquals(DagScheduler.NodeState.BLOCKED, scheduler.state(target));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(running.get(1)));
        List<NodeId> leaves = scheduler.claimReady(2);
        assertEquals(List.of(new NodeId(3), new NodeId(4)), leaves);
        leaves.forEach(scheduler::succeed);
        NodeId producer = scheduler.claimReady(1).get(0);
        assertEquals(new NodeId(5), producer);
        assertEquals(new MaterialSource.ProducerOutput(new OutputPortId(producer, 0)),
                supplement.rootDemands().get(0).allocations().get(0).source());
        scheduler.succeed(producer);
        assertEquals(List.of(target), scheduler.claimReady(1));
        assertEquals(3, scheduler.countSucceeded());
        assertFalse(scheduler.allSucceeded());
    }

    @Test
    void retryRejectsIdCollisionAndCannotAppendAfterStop() {
        CraftPlanGraph graph = forkJoinGraph();
        DagScheduler scheduler = new DagScheduler(graph);
        NodeId target = scheduler.claimReady(1).get(0);
        var before = scheduler.stateSnapshot();
        assertThrows(IllegalArgumentException.class, () -> scheduler.appendForRetry(target, graph));
        assertEquals(before, scheduler.stateSnapshot());
        scheduler.stopScheduling();
        assertThrows(IllegalStateException.class, () -> scheduler.appendForRetry(target,
                SupplementalGraph.relocate(graph, 3)));
        assertEquals(graph.topologicalOrder(), scheduler.nodeOrder());
    }

    @Test
    void selectiveRefreshOnlyChecksBlockedCandidatesAndNeverRepeatsReadyNodes() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        BitSet candidates = new BitSet();
        candidates.set(0);
        List<NodeId> checked = new ArrayList<>();
        scheduler.refreshBlocked(candidates, nodeId -> {
            checked.add(nodeId);
            return true;
        });
        assertTrue(checked.isEmpty());
        assertEquals(DagScheduler.NodeState.BLOCKED, scheduler.state(new NodeId(2)));
        candidates.set(2);
        scheduler.refreshBlocked(candidates, nodeId -> {
            checked.add(nodeId);
            return true;
        });
        assertEquals(List.of(new NodeId(2)), checked);
        checked.clear();
        scheduler.refreshBlocked(candidates, nodeId -> {
            checked.add(nodeId);
            return true;
        });
        assertTrue(checked.isEmpty());
    }

    @Test
    void selectiveRefreshRejectsOutOfRangePositionsBeforeChangingState() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        BitSet candidates = new BitSet();
        candidates.set(2);
        candidates.set(3);
        assertThrows(IllegalArgumentException.class,
                () -> scheduler.refreshBlocked(candidates, ignored -> true));
        assertEquals(DagScheduler.NodeState.BLOCKED, scheduler.state(new NodeId(2)));
    }

    @Test
    void selectiveRefreshDoesNotWakeCancelledNodes() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        scheduler.stopScheduling();
        BitSet candidates = new BitSet();
        candidates.set(2);
        scheduler.refreshBlocked(candidates, ignored -> {
            throw new AssertionError("stopped scheduler must not check readiness");
        });
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
    }
    @Test
    void claimsMatchingReadyNodeBehindQueueHead() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());

        NodeId claimed = scheduler.claimFirstReady(nodeId -> nodeId.value() == 1);

        assertEquals(new NodeId(1), claimed);
        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(1)));
    }

    @Test
    void independentLeavesCanBeClaimedTogetherAndUnlockJoin() {
        CraftPlanGraph graph = forkJoinGraph();
        DagScheduler scheduler = new DagScheduler(graph);

        List<NodeId> leaves = scheduler.claimReady(2);
        assertEquals(List.of(new NodeId(0), new NodeId(1)), leaves);
        assertEquals(0, scheduler.readyCount());

        scheduler.succeed(leaves.get(0));
        assertEquals(0, scheduler.readyCount());
        scheduler.succeed(leaves.get(1));
        assertEquals(1, scheduler.readyCount());
        assertEquals(List.of(new NodeId(2)), scheduler.claimReady(1));
    }

    @Test
    void materialPublicationCanUnlockDependentBeforeProducerTerminal() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        List<NodeId> producers = scheduler.claimReady(2);

        scheduler.refreshBlocked(nodeId -> nodeId.equals(new NodeId(2)));

        assertEquals(DagScheduler.NodeState.READY, scheduler.state(new NodeId(2)));
        assertEquals(List.of(new NodeId(2)), scheduler.claimReady(1));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(producers.get(0)));
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(producers.get(1)));
    }

    @Test
    void notifiesWhenBlockedNodesBecomeReadyThroughMaterialsOrDependencies() {
        CraftPlanGraph graph = forkJoinGraph();
        List<NodeId> materialTransitions = new ArrayList<>();
        DagScheduler materialScheduler = new DagScheduler(graph, materialTransitions::add);

        materialScheduler.refreshBlocked(nodeId -> nodeId.equals(new NodeId(2)));

        assertEquals(List.of(new NodeId(2)), materialTransitions);

        List<NodeId> dependencyTransitions = new ArrayList<>();
        DagScheduler dependencyScheduler = new DagScheduler(graph, dependencyTransitions::add);
        List<NodeId> producers = dependencyScheduler.claimReady(2);
        dependencyScheduler.succeed(producers.get(0));
        assertTrue(dependencyTransitions.isEmpty());
        dependencyScheduler.succeed(producers.get(1));

        assertEquals(List.of(new NodeId(2)), dependencyTransitions);
    }

    @Test
    void failureStopsDispatchButLetsRunningSiblingDrain() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        List<NodeId> running = scheduler.claimReady(2);

        scheduler.fail(running.get(0));

        assertTrue(scheduler.isStopping());
        assertFalse(scheduler.isDrained());
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(running.get(1)));
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
        scheduler.succeed(running.get(1));
        assertTrue(scheduler.isDrained());
        assertTrue(scheduler.claimReady(2).isEmpty());
    }

    @Test
    void failedReservationCanReleaseClaimBackToReady() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        NodeId leaf = scheduler.claimReady(1).get(0);

        scheduler.releaseClaim(leaf);

        assertEquals(DagScheduler.NodeState.READY, scheduler.state(leaf));
        assertEquals(2, scheduler.readyCount());
    }

    @Test
    void successfulCountIsMaintainedWithoutRescanningStateMap() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        NodeId left = scheduler.claimReady(1).get(0);

        assertEquals(0, scheduler.countSucceeded());
        scheduler.succeed(left);
        assertEquals(1, scheduler.countSucceeded());
        assertFalse(scheduler.allSucceeded());

        NodeId right = scheduler.claimReady(1).get(0);
        scheduler.succeed(right);
        assertEquals(2, scheduler.countSucceeded());

        NodeId join = scheduler.claimReady(1).get(0);
        scheduler.succeed(join);
        assertEquals(3, scheduler.countSucceeded());
        assertTrue(scheduler.allSucceeded());
    }

    @Test
    void stateSnapshotTracksLifecycleAndCannotMutateScheduler() {
        DagScheduler scheduler = new DagScheduler(forkJoinGraph());
        assertEquals(Map.of(
                new NodeId(0), DagScheduler.NodeState.READY,
                new NodeId(1), DagScheduler.NodeState.READY,
                new NodeId(2), DagScheduler.NodeState.BLOCKED), scheduler.stateSnapshot());

        NodeId left = scheduler.claimReady(1).get(0);
        assertEquals(DagScheduler.NodeState.RUNNING, scheduler.stateSnapshot().get(left));
        assertThrows(UnsupportedOperationException.class,
                () -> scheduler.stateSnapshot().put(left, DagScheduler.NodeState.FAILED));

        scheduler.succeed(left);
        NodeId right = scheduler.claimReady(1).get(0);
        scheduler.fail(right);

        assertEquals(DagScheduler.NodeState.SUCCEEDED, scheduler.state(new NodeId(0)));
        assertEquals(DagScheduler.NodeState.FAILED, scheduler.state(new NodeId(1)));
        assertEquals(DagScheduler.NodeState.CANCELLED, scheduler.state(new NodeId(2)));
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

    private static CraftNode node(NodeId id, String name, List<InputDemand> inputs,
                                  List<OutputDeclaration> outputs) {
        return new CraftNode(id, new ResourceLocation("test", name), ModType.GENERIC.id(),
                new ResourceLocation("minecraft", "crafting"), 1, List.of(), List.of(),
                false, null, null, inputs, outputs);
    }
}
