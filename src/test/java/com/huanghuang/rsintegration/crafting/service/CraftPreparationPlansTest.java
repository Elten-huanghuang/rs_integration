package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import net.minecraft.world.item.crafting.Recipe;
import java.util.concurrent.CancellationException;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.UnresolvedDemand;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verifyNoInteractions;

class CraftPreparationPlansTest extends BootstrapTest {
    @Test
    void validatedProjectionReplacesMissingRootsWithDeliverableSurplusInNodeOrder() {
        var metal = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var part = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        var rawId = new NodeId(9);
        var finishedId = new NodeId(4);
        var rawOut = new OutputPortId(rawId, 0);
        var finishedOut = new OutputPortId(finishedId, 0);
        var input = new InputPortId(finishedId, 0);
        var ingredient = Ingredient.of(Items.IRON_INGOT);
        var demand = new InputDemand(input, ingredient, 4, DemandRole.CONSUMED, metal.toStack(1));
        var raw = node(rawId, List.of(), OutputDeclaration.item(rawOut, metal, 4, OutputKind.PRIMARY));
        var finished = node(finishedId, List.of(demand),
                OutputDeclaration.item(finishedOut, part, 2, OutputKind.PRIMARY));
        var used = new MaterialAllocation(new AllocationId(0), input,
                new MaterialSource.ProducerOutput(rawOut), metal, 3);
        var missingRoot = new RootDemand(Ingredient.of(Items.DIAMOND), 1, 1, new ItemStack(Items.DIAMOND), List.of());
        var stock = new MaterialAllocation(new AllocationId(1), input,
                new MaterialSource.InitialPool(metal), metal, 1);
        var graph = new CraftPlanGraph(1, List.of(finished, raw), List.of(stock, used), List.of(missingRoot),
                List.of(), List.of(rawId, finishedId), 11);
        CraftPlanValidator.validate(graph);

        var projected = CraftPreparationPlans.pruneValidatedPlan(graph);
        assertNotNull(projected);
        assertEquals(graph.version(), projected.version());
        assertEquals(graph.planningRevision(), projected.planningRevision());
        assertEquals(graph.nodes(), projected.nodes());
        assertEquals(graph.allocations(), projected.allocations());
        assertEquals(graph.topologicalOrder(), projected.topologicalOrder());
        assertEquals(List.of(), projected.unresolvedDemands());
        assertEquals(List.of(List.of(new RootAllocation(new MaterialSource.ProducerOutput(finishedOut), part, 2)),
                        List.of(new RootAllocation(new MaterialSource.ProducerOutput(rawOut), metal, 1))),
                projected.rootDemands().stream().map(RootDemand::allocations).toList());
        CraftPlanValidator.validate(projected);
        assertEquivalent(CraftPreparationPlans.pruneBlocked(graph), projected);
    }

    @Test
    void validatedProjectionWithUnresolvedInputStillPrunesDependentPhysicalRuns() {
        var metal = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var firstId = new NodeId(2);
        var nextId = new NodeId(7);
        var independentId = new NodeId(9);
        var input = new InputPortId(firstId, 0);
        var ingredient = Ingredient.of(Items.IRON_INGOT);
        var demand = new InputDemand(input, ingredient, 1, DemandRole.CONSUMED, metal.toStack(1));
        var target = new CraftNode.MachineTarget(ResourceLocation.parse("test:dimension"),
                BlockPos.ZERO, new CraftNode.MachineState() {});
        var first = machineNode(firstId, List.of(demand), metal, new CraftNode.PhysicalRun(target, null));
        var next = machineNode(nextId, List.of(), metal, new CraftNode.PhysicalRun(target, firstId));
        var independent = node(independentId, List.of(),
                OutputDeclaration.item(new OutputPortId(independentId, 0), metal, 1, OutputKind.PRIMARY));
        var missingInput = new UnresolvedDemand(input, ingredient, 1, metal.toStack(1));
        var root = new RootDemand(ingredient, 1, 1, metal.toStack(1), List.of());
        var graph = new CraftPlanGraph(1, List.of(independent, next, first), List.of(), List.of(root),
                List.of(missingInput), List.of(firstId, nextId, independentId), 11);
        CraftPlanValidator.validate(graph);

        var projected = CraftPreparationPlans.pruneValidatedPlan(graph);
        assertNotNull(projected);
        assertEquals(List.of(independent), projected.nodes());
        assertEquals(List.of(independentId), projected.topologicalOrder());
        assertEquals(List.of(), projected.unresolvedDemands());
        assertEquivalent(CraftPreparationPlans.pruneBlocked(graph), projected);
        CraftPlanValidator.validate(projected);
    }

    @Test
    void validatedProjectionReturnsNullWhenNothingCanBeDelivered() {
        var root = new RootDemand(Ingredient.of(Items.DIAMOND), 1, 1, new ItemStack(Items.DIAMOND), List.of());
        var empty = new CraftPlanGraph(1, List.of(), List.of(), List.of(root),
                List.of(), List.of(), 11);
        CraftPlanValidator.validate(empty);
        assertNull(CraftPreparationPlans.pruneValidatedPlan(empty));

        var terminalId = new NodeId(0);
        var terminal = new CraftNode(terminalId, ResourceLocation.parse("test:prepare"), "generic", null, 1,
                List.of(), List.of(), false, null, null, List.of(), List.of());
        var noOutputs = new CraftPlanGraph(1, List.of(terminal), List.of(), List.of(root),
                List.of(), List.of(terminalId), 11);
        CraftPlanValidator.validate(noOutputs);
        assertNull(CraftPreparationPlans.pruneValidatedPlan(noOutputs));
    }

    @Test
    void stalePatternCaptureEndsActivePreviewButOrdinaryCancellationIsSilent() {
        var recipe = mock(Recipe.class);
        var active = mock(CraftPlanResultDispatcher.Sink.class);
        assertTrue(CraftPlanningApplicationService.reportRootCaptureFailure(
                recipe, active, new PatternRequest.StaleCaptureException()));
        verify(active).error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
        verifyNoMoreInteractions(active);

        var cancelled = mock(CraftPlanResultDispatcher.Sink.class);
        assertTrue(CraftPlanningApplicationService.reportRootCaptureFailure(
                recipe, cancelled, new CancellationException()));
        verifyNoInteractions(cancelled);
    }

    private static void assertEquivalent(CraftPlanGraph expected, CraftPlanGraph actual) {
        assertNotNull(expected);
        assertEquals(expected.version(), actual.version());
        assertEquals(expected.planningRevision(), actual.planningRevision());
        assertEquals(expected.nodes(), actual.nodes());
        assertEquals(expected.allocations(), actual.allocations());
        assertEquals(expected.topologicalOrder(), actual.topologicalOrder());
        assertEquals(expected.unresolvedDemands(), actual.unresolvedDemands());
        assertEquals(expected.rootDemands().size(), actual.rootDemands().size());
        for (int i = 0; i < expected.rootDemands().size(); i++) {
            var before = expected.rootDemands().get(i);
            var after = actual.rootDemands().get(i);
            assertEquals(before.quantity(), after.quantity());
            assertEquals(before.unresolvedQuantity(), after.unresolvedQuantity());
            assertEquals(before.role(), after.role());
            assertEquals(before.slotBinding(), after.slotBinding());
            assertEquals(before.allocations(), after.allocations());
            assertEquals(MaterialKey.of(before.displayHint()), MaterialKey.of(after.displayHint()));
            assertTrue(IngredientMatcher.test(after.ingredient(), MaterialKey.of(before.displayHint())));
        }
    }

    private static CraftNode machineNode(NodeId id, List<InputDemand> inputs, MaterialKey material,
            CraftNode.PhysicalRun run) {
        return new CraftNode(id, ResourceLocation.parse("test:prepare"), "generic", null, 1,
                List.of(), List.of(), false, null, null, inputs,
                List.of(OutputDeclaration.item(new OutputPortId(id, 0), material, 1, OutputKind.PRIMARY)),
                List.of(), run);
    }

    private static CraftNode node(NodeId id, List<InputDemand> inputs, OutputDeclaration output) {
        return new CraftNode(id, ResourceLocation.parse("test:prepare"), "generic", null, 1,
                List.of(), List.of(), false, null, null, inputs, List.of(output));
    }
}
