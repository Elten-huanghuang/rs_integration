package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidateRules;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanGraphRecipePresentationTest extends BootstrapTest {
    @Test
    void nineNuggetsRestoreTheThreeByThreeGridWithoutScalingTheActualBatch() {
        ResourceLocation id = new ResourceLocation("minecraft", "iron_ingot_from_nuggets");
        PlanStep template = new PlanStep(id, new ItemStack(Items.IRON_INGOT), 7,
                Collections.nCopies(9, new ItemStack(Items.IRON_NUGGET)),
                List.of(), null, 0, false, 3, 3);
        PlanGraphView.NodeView node = new PlanGraphView.NodeView(0, id, "generic", 2,
                new ItemStack(Items.IRON_INGOT),
                List.of(new PlanGraphView.InputView(0, new ItemStack(Items.IRON_NUGGET),
                        18, DemandRole.CONSUMED.ordinal())),
                List.of(new PlanGraphView.OutputView(0, new ItemStack(Items.IRON_INGOT), 2, 0)));

        PlanStep displayed = node.withPresentation(template).asPlanStep();

        assertEquals(3, displayed.recipeWidth());
        assertEquals(3, displayed.recipeHeight());
        assertEquals(9, displayed.inputs().size());
        assertTrue(displayed.inputs().stream().allMatch(input -> input.getCount() == 1));
        assertEquals(2, displayed.batches());
        assertEquals(18, displayed.totalInputCount());
    }

    @Test
    void treeReceivesTheSameCuttingBoardAlternativeAsTheFlatPreview() {
        ResourceLocation id = new ResourceLocation("test", "amethyst_shards");
        ResourceLocation cutting = new ResourceLocation("farmersdelight", "cutting/amethyst_block");
        PlanStep template = new PlanStep(id, new ItemStack(Items.AMETHYST_SHARD), 1,
                List.of(), List.of(cutting), null, 0, true, 0, 0,
                List.of("farmersdelight_cutting_board"));
        PlanGraphView.NodeView node = new PlanGraphView.NodeView(0, id, "generic", 1,
                new ItemStack(Items.AMETHYST_SHARD), List.of(), List.of());
        PlanGraphView original = new PlanGraphView(1, List.of(node), List.of(),
                List.of(), List.of(), List.of(0));

        PlanGraphView enriched = original.withNodePresentations(Map.of(0, template));

        assertEquals(List.of(cutting), enriched.nodes().get(0).asPlanStep().alternatives());
        assertEquals(List.of("farmersdelight_cutting_board"),
                enriched.nodes().get(0).alternativeModTypeIds());
        assertTrue(original.nodes().get(0).alternativeIds().isEmpty());
        assertEquals(original.edges(), enriched.edges());
        assertEquals(original.roots(), enriched.roots());
    }

    @Test
    void gridTemplateCannotReplaceTheGraphsExactNbtState() {
        ResourceLocation id = new ResourceLocation("test", "stateful_grid");
        ItemStack actual = new ItemStack(Items.IRON_NUGGET);
        actual.getOrCreateTag().putString("variant", "actual");
        PlanGraphView.NodeView node = new PlanGraphView.NodeView(0, id, "generic", 1,
                new ItemStack(Items.IRON_INGOT),
                List.of(new PlanGraphView.InputView(0, actual, 9, 0)), List.of());
        PlanStep template = new PlanStep(id, new ItemStack(Items.IRON_INGOT), 1,
                Collections.nCopies(9, new ItemStack(Items.IRON_NUGGET)),
                List.of(), null, 0, false, 3, 3);

        PlanStep displayed = node.withPresentation(template).asPlanStep();

        assertEquals(actual.getTag(), displayed.inputs().get(0).getTag());
        assertEquals(9, displayed.inputs().get(0).getCount());
        assertEquals(0, displayed.recipeWidth());
    }

    @Test
    void stockedMaterialKeepsSelectableCuttingBoardRecipeAcrossTheWireWithoutAProductionNode() {
        ItemStack shards = new ItemStack(Items.AMETHYST_SHARD);
        IngredientKey key = IngredientKey.of(shards);
        ResourceLocation cutting = new ResourceLocation("farmersdelight", "cutting/amethyst_block");
        PlanGraphView graph = new PlanGraphView(1, List.of(), List.of(),
                List.of(new PlanGraphView.RootView(shards, 4, 0, List.of(
                        new PlanGraphView.RootEdgeView(
                                new PlanGraphView.SourceView(true, -1, -1), shards, 4)))),
                List.of(), List.of()).withRecipeOptions(Map.of(key, List.of(
                        new PlanGraphView.RecipeOption(cutting, "farmersdelight_cutting_board"))));
        PlanStep terminal = new PlanStep(new ResourceLocation("test", "target"),
                new ItemStack(Items.DIAMOND), 1, List.of(shards.copyWithCount(4)));
        PlanResponse plan = response(graph, List.of(terminal), terminal);

        PlanResponse decoded = PlanResponsePacket.decodePayload(
                PlanResponsePacket.encodePayload(plan, 7)).plan();
        PlanTreeModel tree = PlanTreeModel.from(decoded);
        PlanTreeNode stock = tree.findByKey(key);

        assertNull(stock.step, "候选元数据不应成为额外生产步骤");
        assertEquals(4, stock.amount);
        assertEquals("farmersdelight_cutting_board", RecipeCandidateRules.optionsFor(stock).get(cutting));
        assertTrue(RecipeCandidateRules.canSelect(stock, cutting));
        assertFalse(RecipeCandidateRules.canSelect(stock, new ResourceLocation("test", "unlisted")));
        assertTrue(decoded.graph().nodes().isEmpty());
        SelectedPath selected = new SelectedPath();
        selected.bindTree(tree);
        selected.selectBranch(key, 0, cutting);
        assertEquals(Map.of(key, cutting), selected.exportSelections());
    }

    @Test
    void missingRootToolsRetainTheirRoleInsteadOfMergingWithConsumedMaterials() {
        ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
        PlanGraphView graph = new PlanGraphView(1, List.of(), List.of(),
                List.of(new PlanGraphView.RootView(pickaxe, 1, 1, List.of(),
                                DemandRole.CONSUMED.ordinal()),
                        new PlanGraphView.RootView(pickaxe, 2, 2, List.of(),
                                DemandRole.DURABILITY.ordinal())),
                List.of(), List.of());
        PlanStep terminal = new PlanStep(new ResourceLocation("test", "target"),
                new ItemStack(Items.DIAMOND), 1, List.of(pickaxe));
        PlanResponse decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(
                response(graph, List.of(terminal), terminal), 9)).plan();

        List<PlanTreeNode> missing = PlanTreeModel.from(decoded).root.children;

        assertEquals(2, missing.size());
        assertEquals(DemandRole.CONSUMED, missing.get(0).demandRole);
        assertEquals(1, missing.get(0).unresolved);
        assertEquals(DemandRole.DURABILITY, missing.get(1).demandRole);
        assertEquals(2, missing.get(1).unresolved);
    }

    @Test
    void recursiveTreeRestoresNineSlotsAndRetainsTheCuttingAlternativeAfterPacketRoundTrip() {
        ResourceLocation id = new ResourceLocation("minecraft", "iron_ingot_from_nuggets");
        ResourceLocation alternative = new ResourceLocation("test", "smelt_iron");
        ItemStack nugget = new ItemStack(Items.IRON_NUGGET);
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);
        PlanStep compression = new PlanStep(id, ingot, 2,
                Collections.nCopies(9, nugget), List.of(alternative), null,
                1, true, 3, 3, List.of("vanilla_furnace"));
        PlanStep terminal = new PlanStep(new ResourceLocation("test", "target"),
                new ItemStack(Items.DIAMOND), 1, List.of(ingot.copyWithCount(2)));
        PlanGraphView graph = new PlanGraphView(1,
                List.of(new PlanGraphView.NodeView(0, id, "generic", 2, ingot,
                        List.of(new PlanGraphView.InputView(0, nugget, 18, 0)),
                        List.of(new PlanGraphView.OutputView(0, ingot, 2, 0)))),
                List.of(new PlanGraphView.EdgeView(0, 0,
                        new PlanGraphView.SourceView(true, -1, -1), nugget, 18)),
                List.of(new PlanGraphView.RootView(ingot, 2, 0, List.of(
                        new PlanGraphView.RootEdgeView(
                                new PlanGraphView.SourceView(false, 0, 0), ingot, 2)))),
                List.of(), List.of(0)).withNodePresentations(Map.of(0, compression));
        PlanResponse decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(
                response(graph, List.of(terminal), terminal), 8)).plan();

        PlanTreeNode producer = PlanTreeModel.from(decoded).findByKey(IngredientKey.of(ingot));

        assertEquals(3, producer.step.recipeWidth());
        assertEquals(3, producer.step.recipeHeight());
        assertEquals(9, producer.step.inputs().size());
        assertEquals(18, producer.children.get(0).amount);
        assertEquals(2, producer.step.batches());
        assertEquals(List.of(alternative), producer.step.alternatives());
        assertTrue(RecipeCandidateRules.canSelect(producer, alternative));
        assertEquals(List.of(id, terminal.recipeId()), decoded.steps().stream().map(PlanStep::recipeId).toList());
        assertEquals(1, decoded.standaloneSteps().size());
    }

    @Test
    void sameRecipeKeepsDistinctOptionsAndGridInCardsAndTreeAfterRoundTrip() {
        ResourceLocation id = new ResourceLocation("test:same"), alt = new ResourceLocation("test:alternate");
        ItemStack ore = new ItemStack(Items.IRON_ORE), ingot = new ItemStack(Items.IRON_INGOT);
        var input = List.of(new PlanGraphView.InputView(0, ore, 1, 0));
        var output = List.of(new PlanGraphView.OutputView(0, ingot, 1, 0));
        var nodes = List.of(new PlanGraphView.NodeView(41, id, "generic", 1, ingot, input, output),
                new PlanGraphView.NodeView(7, id, "generic", 1, ingot, input, output));
        var graph = new PlanGraphView(1, nodes, List.of(), List.of(new PlanGraphView.RootView(ingot, 2, 0,
                List.of(new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(false, 7, 0), ingot, 1),
                        new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(false, 41, 0), ingot, 1)))),
                List.of(), List.of(7, 41)).withNodePresentations(Map.of(7, new PlanStep(id, ingot, 1,
                        List.of(ItemStack.EMPTY, ore), List.of(alt), null, 2, true, 2, 1)));
        PlanStep terminal = new PlanStep(new ResourceLocation("test:terminal"), new ItemStack(Items.DIAMOND),
                1, List.of(ingot));
        var plan = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(
                response(graph, List.of(terminal), terminal), 42)).plan().withInventoryChangeNotice();
        assertEquals(3, plan.steps().size());
        assertEquals(1, plan.standaloneSteps().size());
        var children = PlanTreeModel.from(plan).root.children;
        assertEquals(List.of(7, 41), children.stream().map(child -> child.graphNodeId).toList());
        for (int i = 0; i < 2; i++) {
            assertEquals(i == 0 ? List.of(alt) : List.of(), children.get(i).step.alternatives());
            assertEquals(i == 0 ? 2 : 0, plan.steps().get(i).recipeWidth());
            assertEquals(children.get(i).step.recipeWidth(), plan.steps().get(i).recipeWidth());
            assertEquals(children.get(i).step.alternatives(), plan.steps().get(i).alternatives());
        }
    }

    @Test
    void detachedDraftPreservesEveryGraphIdentityAndDoesNotExposeItsFrozenStacks() {
        var producer = new ResourceLocation("test", "detached_producer");
        var target = new ResourceLocation("test", "detached_target");
        var input = snapshotStack(Items.IRON_NUGGET);
        var output = snapshotStack(Items.IRON_INGOT);
        var clicked = snapshotStack(Items.DIAMOND);
        var base = snapshotStack(Items.GOLD_INGOT);
        long amount = 3_000_000_000L;
        var stock = new PlanGraphView.SourceView(true, -1, -1);
        var graph = new PlanGraphView(1,
                List.of(new PlanGraphView.NodeView(0, producer, "generic", 1, output,
                        List.of(new PlanGraphView.InputView(0, input, amount, DemandRole.CONSUMED.ordinal())),
                        List.of(new PlanGraphView.OutputView(0, output, 1, 0)))),
                List.of(new PlanGraphView.EdgeView(0, 0, stock, input, amount - 1)),
                List.of(new PlanGraphView.RootView(output, 1, 0, List.of(
                        new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(false, 0, 0), output, 1)))),
                List.of(new PlanGraphView.UnresolvedView(0, 0, input, 1)), List.of(0));
        var terminal = new PlanStep(target, clicked, 1, List.of(output))
                .withTraceInputs(List.of(new PlanStep.TraceInput(input, amount, DemandRole.CONSUMED, -1,
                        PlanStep.TraceSource.MISSING, null)));
        int[] code = {2, 3};
        Component[] names = {Component.literal("before")};
        var materials = new LinkedHashMap<IngredientKey, PlanResponse.Availability>();
        var inputKey = IngredientKey.of(input);
        var outputKey = IngredientKey.of(output);
        materials.put(inputKey, new PlanResponse.Availability(amount, amount - 1, 1));
        materials.put(outputKey, new PlanResponse.Availability(1, 1, 0));
        var draft = new PlanResponseDraft(false, null, clicked, List.of(terminal), materials, List.of(),
                target.toString(), null, null, 0, 0, 0, List.of(), 0, code, names, names, 0L,
                false, false, false, base, Set.of(), Map.of(), clicked, graph, true,
                null, null, null, null, PlanOutcome.BUDGET_EXHAUSTED, null);

        // 原始值和通过防御性访问器取得的值都不能改变后续发布内容。
        graphStacks(graph).forEach(PlanGraphRecipePresentationTest::changeSnapshot);
        List.of(clicked, base, output, terminal.traceInputs().get(0).material())
                .forEach(PlanGraphRecipePresentationTest::changeSnapshot);
        code[0] = 99;
        names[0] = Component.literal("after");
        materials.clear();
        var exposedGraph = draft.graph();
        graphStacks(exposedGraph).forEach(PlanGraphRecipePresentationTest::changeSnapshot);
        var exposedStep = draft.steps().get(0);
        changeSnapshot(exposedStep.output());
        changeSnapshot(exposedStep.inputs().get(0));
        changeSnapshot(exposedStep.traceInputs().get(0).material());
        changeSnapshot(draft.targetResult());

        var first = draft.toResponse();
        var expectedPayload = PlanResponsePacket.encodePayload(first, 37L);
        assertEquals(1, draft.steps().size());
        assertEquals(List.of(producer, target), first.steps().stream().map(PlanStep::recipeId).toList());
        assertEquals(List.of(target), first.standaloneSteps().stream().map(PlanStep::recipeId).toList());
        assertEquals(amount, first.graph().nodes().get(0).inputs().get(0).quantity());
        assertEquals(amount - 1, first.graph().edges().get(0).quantity());
        assertEquals(2, first.embersCode()[0]);
        assertEquals("before", first.embersInputNames()[0].getString());
        assertEquals(amount, first.materials().values().iterator().next().needed());
        assertSame(draft.materials(), first.materials());
        assertEquals(List.of(inputKey, outputKey), List.copyOf(first.materials().keySet()));
        assertEquals("", first.targetName());
        assertEquals(1, first.repeatCount());
        assertTrue(first.machineCandidates().isEmpty());
        assertTrue(first.stepIssues().isEmpty());
        assertTrue(first.storageNetworks().isEmpty());
        assertTrue(first.diagnostics().isEmpty());
        // 图卡片只是投影；它的显示值可以被渲染代码写入，但不能污染原图。
        var card = first.steps().get(0);
        changeSnapshot(card.output());
        changeSnapshot(card.inputs().get(0));
        assertEquals("before", first.steps().get(0).output().getTag().getString("snapshot"));
        assertEquals("before", first.steps().get(0).inputs().get(0).getTag().getString("snapshot"));
        graphStacks(first.graph()).forEach(PlanGraphRecipePresentationTest::changeSnapshot);
        var standalone = first.standaloneSteps().get(0);
        List.of(first.targetResult(), first.baseItem(), first.clickedOutput(), standalone.output(),
                standalone.inputs().get(0), standalone.traceInputs().get(0).material())
                .forEach(PlanGraphRecipePresentationTest::changeSnapshot);
        first.embersCode()[0] = 55;
        first.embersInputNames()[0] = Component.literal("after");

        var second = draft.toResponse();
        for (var stack : graphStacks(second.graph())) assertEquals("before", stack.getTag().getString("snapshot"));
        assertEquals("before", second.targetResult().getTag().getString("snapshot"));
        assertEquals("before", second.baseItem().getTag().getString("snapshot"));
        assertEquals("before", second.clickedOutput().getTag().getString("snapshot"));
        assertEquals("before", second.standaloneSteps().get(0).output().getTag().getString("snapshot"));
        assertEquals("before", second.standaloneSteps().get(0).inputs().get(0).getTag().getString("snapshot"));
        assertEquals("before", second.standaloneSteps().get(0).traceInputs().get(0).material().getTag().getString("snapshot"));
        assertEquals(PlanOutcome.BUDGET_EXHAUSTED, second.outcome());
        assertFalse(second.canConfirmExecution());
        assertFalse(second.supportsLiveInventory());
        assertArrayEquals(expectedPayload, PlanResponsePacket.encodePayload(second, 37L));
    }

    @Test
    void presentationUpdatesShareTheRouteAndKeepExplicitIncompleteOutcome() {
        var recipe = new ResourceLocation("test", "incomplete_route");
        var terminal = new PlanStep(recipe, new ItemStack(Items.DIAMOND), 1, List.of());
        var graph = new PlanGraphView(1, List.of(new PlanGraphView.NodeView(0, recipe, "generic", 1,
                terminal.output(), List.of(), List.of())), List.of(), List.of(), List.of(), List.of(0));
        var plan = new PlanResponse(false, "", terminal.output(), List.of(terminal), Map.of(), List.of(),
                recipe.toString(), null, null, 0, 0, 0, List.of(), 1, null, null, null,
                0L, false, false, false, null, Set.of(), Map.of(), null, graph, true,
                List.of(), Map.of(), null, List.of(), PlanOutcome.BUDGET_EXHAUSTED, List.of());
        var changed = plan.withMaterialAvailability(Map.of(IngredientKey.of(terminal.output()),
                        new PlanResponse.Availability(1, 1, 0)))
                .withDiagnostics(List.of(IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNING_TIMEOUT)))
                .withRepeatCount(4).withInventoryChangeNotice();
        assertSame(plan.graph(), changed.graph());
        assertSame(plan.steps(), changed.steps());
        assertSame(plan.standaloneSteps(), changed.standaloneSteps());
        assertEquals(PlanOutcome.BUDGET_EXHAUSTED, changed.outcome());
        assertFalse(changed.canConfirmExecution());
        assertTrue(changed.executionBlocked());
        assertEquals(4, changed.repeatCount());
        assertEquals(1, changed.modWarnings().size());
        assertEquals(1, changed.diagnostics().size());
        assertTrue(plan.modWarnings().isEmpty());
        assertTrue(plan.diagnostics().isEmpty());
        assertTrue(plan.materials().isEmpty());
        assertEquals(1, plan.repeatCount());
    }

    private static ItemStack snapshotStack(Item item) {
        var stack = new ItemStack(item);
        stack.getOrCreateTag().putString("snapshot", "before");
        return stack;
    }

    private static void changeSnapshot(ItemStack stack) {
        stack.getOrCreateTag().putString("snapshot", "after");
    }

    private static List<ItemStack> graphStacks(PlanGraphView graph) {
        var result = new ArrayList<ItemStack>();
        graph.nodes().forEach(node -> {
            result.add(node.primaryOutput());
            node.inputs().forEach(input -> result.add(input.display()));
            node.outputs().forEach(output -> result.add(output.display()));
        });
        graph.edges().forEach(edge -> result.add(edge.material()));
        graph.roots().forEach(root -> {
            result.add(root.display());
            root.allocations().forEach(edge -> result.add(edge.material()));
        });
        graph.unresolved().forEach(input -> result.add(input.display()));
        return result;
    }

    private static PlanResponse response(PlanGraphView graph, List<PlanStep> steps,
                                         PlanStep terminal) {
        return new PlanResponse(true, "", terminal.output(), steps, Map.of(), List.of(),
                terminal.recipeId().toString(), null, null, 0, 0, 0, List.of(), 1,
                null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null, graph);
    }
}
