package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;

import com.huanghuang.rsintegration.crafting.model.OutputKind;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingGraphConsolidatedTest {
    @Test
    void nodeAndOutputPortKeepRecordDiagnosticText() {
        NodeId zero = new NodeId(0);
        NodeId maximum = new NodeId(Integer.MAX_VALUE);
        assertEquals("NodeId[value=0]", zero.toString());
        assertEquals("NodeId[value=2147483647]", maximum.toString());
        assertEquals("OutputPortId[nodeId=NodeId[value=0], index=2147483647]",
                new OutputPortId(zero, Integer.MAX_VALUE).toString());
        assertEquals("OutputPortId[nodeId=NodeId[value=2147483647], index=0]",
                new OutputPortId(maximum, 0).toString());
    }

    @Nested
    class CraftPlanGraphMagicCostTest extends BootstrapTest {

        @Test
        void keepsOneNodeCostAboveIntAfterScaling() {
            CraftPlanGraph graph = graph(List.of(node(0, 3,
                    new MagicResourceCost(MagicResourceKind.MANA, 1_000_000_000))));

            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 3_000_000_000L)),
                    graph.magicCosts());
        }

        @Test
        void keepsMergedNodeCostsAboveInt() {
            CraftPlanGraph graph = graph(List.of(
                    node(0, 1, new MagicResourceCost(MagicResourceKind.MANA, 1_500_000_000)),
                    node(1, 1, new MagicResourceCost(MagicResourceKind.MANA, 800_000_000))));

            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 2_300_000_000L)),
                    graph.magicCosts());
        }

        @Test
        void keepsRepresentableScaledCostExact() {
            CraftPlanGraph graph = graph(List.of(node(0, 3,
                    new MagicResourceCost(MagicResourceKind.MANA, 100))));

            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 300)),
                    graph.magicCosts());
        }

        private static CraftPlanGraph graph(List<CraftNode> nodes) {
            return new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, nodes, List.of(),
                    List.of(new RootDemand(Ingredient.of(Items.STICK), 1, 1,
                            new ItemStack(Items.STICK), List.of())),
                    List.of(), nodes.stream().map(CraftNode::id).toList());
        }

        private static CraftNode node(int id, int executions, MagicResourceCost cost) {
            return new CraftNode(new NodeId(id), new ResourceLocation("test", "cost_" + id),
                    "test", null, executions, List.of(), List.of(), false, null, null,
                    List.of(), List.of(), List.of(cost));
        }
    }

    @Nested
    class GraphRuntimeStressTest extends BootstrapTest {

        @Test
        void repeatedMaterialAndOperationLifecyclesLeaveNoOwnershipBehind() {
            final int operations = 500;
            Random random = new Random(0x5EEDC0DEL);
            MaterialBroker broker = new MaterialBroker();
            MaterialKey material = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
            MaterialSource source = new MaterialSource.InitialPool(material);
            broker.publish(source, material, operations);

            MachineLeaseRegistry machines = new MachineLeaseRegistry();
            CaptureLeaseRegistry captures = new CaptureLeaseRegistry();
            OperationBudget globalBudget = new OperationBudget(8, operations);
            OperationResourceCoordinator resources = new OperationResourceCoordinator(
                    machines, captures, globalBudget);
            OperationExecutionKernel kernel = new OperationExecutionKernel(resources);
            OperationBudget craftBudget = new OperationBudget(8, operations);
            UUID craftId = UUID.randomUUID();
            NodeId owner = new NodeId(0);
            int expectedAvailable = operations;
            int expectedStarts = 0;

            for (int operation = 0; operation < operations; operation++) {
                MaterialBroker.ReservationToken token = broker.reserve(owner,
                        List.of(new MaterialBroker.Request(source, material, 1)));
                assertNotNull(token);
                expectedAvailable--;

                OperationExecutionKernel.Session session = kernel.tryPrepare(
                        craftId, owner, operation, craftBudget,
                        new MachineLeaseRegistry.MachineKey(
                                new ResourceLocation("minecraft", "overworld"),
                                new BlockPos(operation % 8, 64, operation / 8), "stress"),
                        null);
                assertNotNull(session);

                int outcome = random.nextInt(3);
                if (outcome == 0) {
                    broker.release(token);
                    expectedAvailable++;
                } else {
                    expectedStarts++;
                    assertTrue(session.commit(() -> {
                        broker.commit(token);
                        return true;
                    }));
                    assertTrue(session.tryStart(() -> true));
                    if (outcome == 1) {
                        session.complete(() -> true, () -> broker.settle(token));
                    } else {
                        broker.refund(token);
                        expectedAvailable++;
                    }
                }
                session.close();

                assertEquals(0, craftBudget.active());
                assertEquals(0, globalBudget.active());
                assertEquals(0, machines.size());
                assertEquals(0, captures.size());
                assertEquals(0, broker.heldBy(owner));
                assertEquals(expectedAvailable, broker.available(source, material));
            }

            assertEquals(expectedStarts, craftBudget.starts());
            assertEquals(expectedStarts, globalBudget.starts());
        }
    }

    @Nested
    class LongCraftChainSimulationTest extends BootstrapTest {

        @Test
        void fiveHundredTwelveMachineChainCompletesWithoutLeaksOrDeadlocks() {
            final int machineCount = 512;
            CraftPlanGraph graph = buildChain(machineCount);
            DagScheduler scheduler = new DagScheduler(graph);
            MaterialBroker broker = new MaterialBroker();
            NodeAdmissionCoordinator admissions = new NodeAdmissionCoordinator(scheduler, broker);
            MachineLeaseRegistry machines = new MachineLeaseRegistry();
            CaptureLeaseRegistry captures = new CaptureLeaseRegistry();
            OperationResourceCoordinator resources = new OperationResourceCoordinator(machines, captures,
                    new OperationBudget(4, machineCount));
            OperationExecutionKernel kernel = new OperationExecutionKernel(resources);
            OperationBudget craftBudget = new OperationBudget(4, machineCount);
            UUID craftId = UUID.randomUUID();

            MaterialKey initialMaterial = material(0);
            MaterialSource initialSource = new MaterialSource.InitialPool(initialMaterial);
            broker.publish(initialSource, initialMaterial, 1);

            List<CraftNode> nodes = graph.nodes();
            for (int index = 0; index < machineCount; index++) {
                NodeId nodeId = nodes.get(index).id();
                assertEquals(DagScheduler.NodeState.READY, scheduler.state(nodeId));
                scheduler.claim(nodeId);

                MaterialSource inputSource = index == 0
                        ? initialSource
                        : new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(index - 1), 0));
                MaterialKey inputMaterial = material(index);
                NodeAdmissionCoordinator.Admission admission = admissions.tryAdmitClaimed(
                        new NodeAdmissionCoordinator.Candidate(nodeId,
                                List.of(new MaterialBroker.Request(inputSource, inputMaterial, 1))));
                assertNotNull(admission, "machine " + index + " could not reserve its input");

                MachineLeaseRegistry.MachineKey machine = new MachineLeaseRegistry.MachineKey(
                        new ResourceLocation("minecraft", "overworld"),
                        new BlockPos(index % 32, 64, index / 32), "chain_machine_" + (index % 3));
                OperationExecutionKernel.Session session = kernel.tryPrepare(
                        craftId, nodeId, 0, craftBudget, machine, null);
                assertNotNull(session, "machine " + index + " could not acquire execution resources");
                assertTrue(session.commit(() -> {
                    admissions.commit(admission);
                    return true;
                }));
                assertTrue(session.tryStart(() -> true));
                assertEquals(OperationExecutionKernel.CompletionResult.SUCCEEDED,
                        session.complete(() -> true, () -> admissions.settleMaterial(admission)));
                session.close();

                MaterialKey outputMaterial = material(index + 1);
                MaterialSource outputSource = new MaterialSource.ProducerOutput(
                        new OutputPortId(nodeId, 0));
                broker.publish(outputSource, outputMaterial, 1);
                scheduler.succeed(nodeId, dependent -> broker.canReserve(List.of(
                        new MaterialBroker.Request(outputSource, outputMaterial, 1))));
            }

            assertTrue(scheduler.allSucceeded());
            assertTrue(scheduler.isDrained());
            assertEquals(machineCount, scheduler.countSucceeded());
            assertEquals(0, craftBudget.active());
            assertEquals(0, machines.size());
            assertEquals(0, captures.size());
            assertEquals(0, broker.heldBy(new NodeId(machineCount - 1)));
            assertEquals(1, broker.drainAvailableProducerAssets().stream()
                    .mapToInt(ItemStack::getCount).sum());
        }

        private static CraftPlanGraph buildChain(int count) {
            List<CraftNode> nodes = new ArrayList<>(count);
            List<MaterialAllocation> allocations = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                NodeId nodeId = new NodeId(index);
                InputPortId inputId = new InputPortId(nodeId, 0);
                OutputPortId outputId = new OutputPortId(nodeId, 0);
                MaterialKey input = material(index);
                MaterialKey output = material(index + 1);
                MaterialSource source = index == 0
                        ? new MaterialSource.InitialPool(input)
                        : new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(index - 1), 0));
                nodes.add(new CraftNode(nodeId, new ResourceLocation("test", "machine_" + index),
                        ModType.GENERIC.id(), new ResourceLocation("test", "machine"), 1,
                        List.of(), List.of(), false, null, null,
                        List.of(new InputDemand(inputId, Ingredient.of(input.toStack(1)), 1,
                                index % 7 == 0 ? DemandRole.CATALYST : DemandRole.CONSUMED,
                                input.toStack(1))),
                        List.of(OutputDeclaration.item(outputId, output, 1, OutputKind.PRIMARY))));
                allocations.add(new MaterialAllocation(new AllocationId(index), inputId, source, input, 1));
            }
            NodeId finalNode = new NodeId(count - 1);
            MaterialKey finalMaterial = material(count);
            MaterialSource finalSource = new MaterialSource.ProducerOutput(new OutputPortId(finalNode, 0));
            RootDemand root = new RootDemand(Ingredient.of(finalMaterial.toStack(1)), 1, 0,
                    finalMaterial.toStack(1), List.of(new RootAllocation(finalSource, finalMaterial, 1)));
            List<NodeId> order = nodes.stream().map(CraftNode::id).toList();
            return new CraftPlanGraph(1, nodes, allocations, List.of(root), List.of(), order);
        }

        private static MaterialKey material(int stage) {
            ItemStack stack = new ItemStack(Items.IRON_INGOT);
            CompoundTag tag = new CompoundTag();
            tag.putInt("chain_stage", stage);
            stack.setTag(tag);
            return MaterialKey.of(stack);
        }
    }

    @Nested
    class NodeAdmissionCoordinatorTest extends BootstrapTest {

        @Test
        void externallyMaterializedAdmissionSettlesOnlyOnce() {
            MaterialBroker broker = new MaterialBroker();
            DagScheduler scheduler = new DagScheduler(
                    independentGraph(new NodeId(0), new NodeId(1)));
            NodeAdmissionCoordinator coordinator = new NodeAdmissionCoordinator(scheduler, broker);
            NodeId node = new NodeId(0);
            scheduler.claim(node);
            NodeAdmissionCoordinator.Admission admission = coordinator.tryAdmitClaimed(
                    new NodeAdmissionCoordinator.Candidate(node, List.of()));

            assertNotNull(admission);
            coordinator.commit(admission);
            assertTrue(coordinator.settleMaterialOnce(admission));
            assertFalse(coordinator.settleMaterialOnce(admission));
            assertEquals(MaterialBroker.ReservationState.SETTLED,
                    broker.state(admission.materialToken()));
        }

        @Test
        void materialConflictRollsBackClaimWithoutOwningPhysicalResources() {
            NodeId firstId = new NodeId(0);
            NodeId secondId = new NodeId(1);
            DagScheduler scheduler = new DagScheduler(independentGraph(firstId, secondId));
            MaterialBroker broker = new MaterialBroker();
            MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
            MaterialSource source = new MaterialSource.InitialPool(iron);
            broker.publish(source, iron, 1);
            NodeAdmissionCoordinator coordinator = new NodeAdmissionCoordinator(scheduler, broker);

            List<NodeAdmissionCoordinator.Admission> admitted = coordinator.admit(List.of(
                    candidate(firstId, source, iron), candidate(secondId, source, iron)), 2);

            assertEquals(1, admitted.size());
            assertEquals(firstId, admitted.get(0).nodeId());
            assertEquals(DagScheduler.NodeState.READY, scheduler.state(secondId));
            assertEquals(0, broker.available(source, iron));
            assertEquals(0, broker.heldBy(secondId));
        }

        @Test
        void claimedNodeCanRetryAfterTransientMaterialConflict() {
            NodeId firstId = new NodeId(0);
            NodeId secondId = new NodeId(1);
            DagScheduler scheduler = new DagScheduler(independentGraph(firstId, secondId));
            MaterialBroker broker = new MaterialBroker();
            MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
            MaterialSource source = new MaterialSource.InitialPool(iron);
            broker.publish(source, iron, 1);
            NodeAdmissionCoordinator coordinator = new NodeAdmissionCoordinator(scheduler, broker);

            scheduler.claim(secondId);
            NodeAdmissionCoordinator.Admission blocker = coordinator.tryAdmitClaimed(
                    candidate(secondId, source, iron));
            assertTrue(blocker != null);
            scheduler.claim(firstId);
            assertNull(coordinator.tryAdmitClaimed(candidate(firstId, source, iron)));
            scheduler.releaseClaim(firstId);

            coordinator.releaseBeforeDispatch(blocker);
            scheduler.claim(firstId);
            NodeAdmissionCoordinator.Admission retry = coordinator.tryAdmitClaimed(
                    candidate(firstId, source, iron));

            assertTrue(retry != null);
            coordinator.releaseBeforeDispatch(retry);
            assertEquals(DagScheduler.NodeState.READY, scheduler.state(firstId));
            assertEquals(1, broker.available(source, iron));
        }

        @Test
        void twoIndependentLeavesAreAdmittedCommittedAndSettled() {
            NodeId firstId = new NodeId(0);
            NodeId secondId = new NodeId(1);
            DagScheduler scheduler = new DagScheduler(independentGraph(firstId, secondId));
            MaterialBroker broker = new MaterialBroker();
            MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
            MaterialSource source = new MaterialSource.InitialPool(iron);
            broker.publish(source, iron, 2);
            NodeAdmissionCoordinator coordinator = new NodeAdmissionCoordinator(scheduler, broker);

            List<NodeAdmissionCoordinator.Admission> admitted = coordinator.admit(List.of(
                    candidate(firstId, source, iron), candidate(secondId, source, iron)), 2);
            for (NodeAdmissionCoordinator.Admission admission : admitted) {
                coordinator.commit(admission);
                coordinator.succeed(admission);
            }

            assertEquals(2, admitted.size());
            assertTrue(scheduler.allSucceeded());
            assertEquals(0, broker.available(source, iron));
        }

        private static NodeAdmissionCoordinator.Candidate candidate(
                NodeId nodeId, MaterialSource source, MaterialKey material) {
            return new NodeAdmissionCoordinator.Candidate(nodeId,
                    List.of(new MaterialBroker.Request(source, material, 1)));
        }

        private static CraftPlanGraph independentGraph(NodeId firstId, NodeId secondId) {
            CraftNode first = node(firstId, "first");
            CraftNode second = node(secondId, "second");
            MaterialKey target = MaterialKey.of(new ItemStack(Items.STICK));
            return new CraftPlanGraph(1, List.of(first, second), List.of(),
                    List.of(new RootDemand(Ingredient.of(Items.STICK), 1, 0,
                            new ItemStack(Items.STICK), List.of(new RootAllocation(
                            new MaterialSource.InitialPool(target), target, 1)))),
                    List.of(), List.of(firstId, secondId));
        }

        private static CraftNode node(NodeId nodeId, String path) {
            return new CraftNode(nodeId, new ResourceLocation("test", path), ModType.GENERIC.id(),
                    new ResourceLocation("minecraft", "crafting"), 1, List.of(), List.of(),
                    false, null, null, List.of(), List.of());
        }
    }

    @Nested
    class OutputDeclarationTest extends BootstrapTest {
        private static final NodeId NODE = new NodeId(1);

        @Test
        void itemFactoryCreatesAnExactGuaranteedDeclaration() {
            OutputDeclaration output = OutputDeclaration.item(
                    new OutputPortId(NODE, 0), MaterialKey.of(new ItemStack(Items.DIAMOND)),
                    4, OutputKind.PRIMARY);

            assertEquals(4, output.minimumQuantity());
            assertEquals(4, output.maximumQuantity());
            assertTrue(output.probability().isGuaranteed());
        }

        @Test
        void probabilisticRangeDoesNotPromisePlannedQuantity() {
            OutputProbability probability =
                    OutputProbability.probabilistic(0.25D, 3, "diamond_bonus");
            OutputDeclaration output = OutputDeclaration.item(
                    new OutputPortId(NODE, 0), MaterialKey.of(new ItemStack(Items.DIAMOND)),
                    0, OutputKind.SECONDARY, 0, 2, probability, false, null);

            assertFalse(output.probability().isGuaranteed());
            assertEquals(0, output.quantity());
            assertEquals(2, output.maximumQuantity());
        }

        @Test
        void returnedOutputRequiresASourceInput() {
            InputPortId source = new InputPortId(NODE, 0);
            MaterialKey bucket = MaterialKey.of(new ItemStack(Items.BUCKET));

            assertThrows(IllegalArgumentException.class, () -> OutputDeclaration.item(
                    new OutputPortId(NODE, 1), bucket, 1, OutputKind.CONTAINER,
                    1, 1, OutputProbability.guaranteed(), false, null));
            OutputDeclaration.item(new OutputPortId(NODE, 1), bucket, 1, OutputKind.CONTAINER,
                    1, 1, OutputProbability.guaranteed(), false, source);
        }

        @Test
        void invalidProbabilityModelsAreRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> OutputProbability.probabilistic(0.5D, 0, "test"));
            assertThrows(IllegalArgumentException.class,
                    () -> OutputProbability.probabilistic(Double.NaN, 1, "test"));
            assertThrows(IllegalArgumentException.class,
                    () -> new OutputProbability(
                            OutputProbability.Mode.GUARANTEED, 0.5D, 1, "test"));
        }
    }

}
