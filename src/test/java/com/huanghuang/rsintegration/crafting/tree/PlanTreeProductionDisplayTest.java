package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanTreeProductionDisplayTest extends BootstrapTest {
    @Test
    void graphRootDisplaysOutputAboveTheIntRange() {
        ItemStack output = new ItemStack(Items.DIAMOND, 64);
        ResourceLocation recipe = new ResourceLocation("test", "bulk_output");
        PlanGraphView graph = new PlanGraphView(1, List.of(), List.of(), List.of(), List.of(), List.of());
        PlanResponse plan = new PlanResponse(true, "", output, List.of(), Map.of(), List.of(),
                recipe.toString(), null, null, 0, 0, 0, List.of(), 50_000_000,
                null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null, graph);

        assertEquals(3_200_000_000L, PlanTreeModel.from(plan).root.amount);
    }

    @Test
    void truncationPreservesRootAllocationsAndTheFullMaterialBill() {
        int count = 50000;
        List<PlanGraphView.NodeView> nodes = new ArrayList<>();
        List<PlanGraphView.EdgeView> edges = new ArrayList<>();
        List<Integer> order = new ArrayList<>();
        ItemStack previous = new ItemStack(Items.IRON_ORE);
        for (int i = 0; i < count; i++) {
            ItemStack output = new ItemStack(Items.IRON_INGOT);
            output.getOrCreateTag().putInt("stage", i);
            nodes.add(node(i, new ResourceLocation("test:deep_" + i), output, previous, 1, null));
            edges.add(new PlanGraphView.EdgeView(i, 0,
                    new PlanGraphView.SourceView(i == 0, i - 1, i == 0 ? -1 : 0), previous, 1));
            order.add(i);
            previous = output;
        }
        nodes.add(node(count, new ResourceLocation("test:unrelated"), new ItemStack(Items.GOLD_INGOT),
                new ItemStack(Items.GOLD_ORE), 1, null));
        order.add(count);
        PlanGraphView graph = new PlanGraphView(1, nodes, edges,
                List.of(new PlanGraphView.RootView(previous, 1, 0, List.of(
                        new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(false, count - 1, 0), previous, 1)))),
                List.of(), order);
        PlanTreeModel model = PlanTreeModel.from(response(graph), 8, 256);
        assertTrue(model.truncated());
        assertEquals(List.of(count - 1),
                model.root.children.stream().map(child -> child.graphNodeId).toList(),
                "显示深度之外的祖先不能变成根的直接供应者");
        Deque<PlanTreeNode> pending = new ArrayDeque<>();
        pending.add(model.root);
        int displayed = 0;
        while (!pending.isEmpty()) {
            PlanTreeNode node = pending.removeFirst();
            assertTrue(node.depth <= 8);
            assertTrue(node.graphNodeId == null || node.graphNodeId != count, "无关生产者不能被补挂到根下");
            pending.addAll(node.children);
            displayed++;
        }
        assertTrue(displayed <= 256);
        assertEquals(50001, graph.nodes().size(), "显示裁剪不改变完整执行图");
        var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(), Map.of(), previous,
                List.of(), 1, graph, false);
        assertEquals(Map.of(IngredientKey.of(new ItemStack(Items.IRON_ORE)),
                new PlanResponse.Availability(1, 0)), bill.materials());
    }

    @Test
    void eightAndOneBatchesDisplayOneNineItemProducerAcrossFourMachines() {
        ResourceLocation recipe = new ResourceLocation("test", "iron_ingot");
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);
        ItemStack ore = new ItemStack(Items.IRON_ORE);
        var initial = new PlanGraphView.SourceView(true, -1, -1);
        var first = new PlanGraphView.SourceView(false, 0, 0);
        var last = new PlanGraphView.SourceView(false, 1, 0);
        PlanGraphView graph = new PlanGraphView(1, List.of(
                node(0, recipe, ingot, ore, 8, parallel(2, 2, 2, 2)),
                node(1, recipe, ingot, ore, 1, parallel(1))),
                List.of(new PlanGraphView.EdgeView(0, 0, initial, ore, 8),
                        new PlanGraphView.EdgeView(1, 0, initial, ore, 1)),
                List.of(new PlanGraphView.RootView(ingot, 9, 0, List.of(
                        new PlanGraphView.RootEdgeView(first, ingot, 8),
                        new PlanGraphView.RootEdgeView(last, ingot, 1)))),
                List.of(), List.of(0, 1));
        PlanTreeNode root = PlanTreeModel.from(response(graph)).root;

        assertEquals(1, root.children.size());
        PlanTreeNode producer = root.children.get(0);
        assertEquals(9, producer.displayAmount());
        assertEquals(9, producer.step.batches());
        assertEquals(9, producer.children.get(0).amount);
        assertEquals(9, producer.parallelPlan.totalOperations());
        assertEquals(4, producer.parallelPlan.workerCount());
        assertEquals("3+2+2+2", producer.parallelPlan.shareSummary());
        assertEquals(Set.of(0, 1), producer.producerNodeIds);
        assertEquals(2, graph.nodes().size(), "执行图仍保留两批的真实节点");
    }

    @Test
    void sharedProducerReferencesDoNotDoubleItsProduction() {
        ResourceLocation recipe = new ResourceLocation("test", "iron_ingot");
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);
        ItemStack ore = new ItemStack(Items.IRON_ORE);
        var source = new PlanGraphView.SourceView(false, 0, 0);
        PlanGraphView graph = new PlanGraphView(1,
                List.of(node(0, recipe, ingot, ore, 9, parallel(3, 2, 2, 2))),
                List.of(new PlanGraphView.EdgeView(0, 0,
                        new PlanGraphView.SourceView(true, -1, -1), ore, 9)),
                List.of(new PlanGraphView.RootView(ingot, 9, 0, List.of(
                        new PlanGraphView.RootEdgeView(source, ingot, 8),
                        new PlanGraphView.RootEdgeView(source, ingot, 1)))),
                List.of(), List.of(0));

        PlanTreeNode produced = PlanTreeModel.from(response(graph)).root.children.get(0);
        assertEquals(9, produced.amount);
        assertEquals(9, produced.productionAmount);
        assertEquals(9, produced.step.batches());
        assertEquals(9, produced.children.get(0).amount);
    }

    private static PlanGraphView.NodeView node(int id, ResourceLocation recipe, ItemStack output,
                                               ItemStack input, int executions, ParallelPlan parallel) {
        return new PlanGraphView.NodeView(id, recipe, "generic", executions, output,
                List.of(), List.of(), List.of(new PlanGraphView.InputView(0, input, executions, 0)),
                List.of(new PlanGraphView.OutputView(0, output, executions, 0)), parallel);
    }

    private static ParallelPlan parallel(int... shares) {
        List<ParallelPlan.WorkerShare> workers = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < shares.length; i++) {
            workers.add(new ParallelPlan.WorkerShare(new BlockPos(i, 0, 0),
                    "vanilla_furnace", shares[i], 0, 0));
            total += shares[i];
        }
        return new ParallelPlan(workers, total, 0, 0, null);
    }

    private static PlanResponse response(PlanGraphView graph) {
        ItemStack output = new ItemStack(Items.DIAMOND);
        PlanStep terminal = new PlanStep(new ResourceLocation("test", "target"), output, 1,
                List.of(new ItemStack(Items.IRON_INGOT, 9)));
        return new PlanResponse(true, "", output, List.of(terminal), Map.of(), List.of(),
                terminal.recipeId().toString(), null, null, 0, 0, 0, List.of(), 1,
                null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null, graph);
    }

    @Test
    void producedNodeDisplaysRemainingProductionInsteadOfGrossDemand() {
        ResourceLocation targetRecipe = new ResourceLocation("test", "target");
        ResourceLocation ingotRecipe = new ResourceLocation("test", "iron_ingot");
        ItemStack target = new ItemStack(Items.DIAMOND);
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);

        PlanStep producer = new PlanStep(ingotRecipe, ingot, 7,
                List.of(new ItemStack(Items.IRON_ORE)));
        PlanStep terminal = new PlanStep(targetRecipe, target, 84, List.of(ingot)).withTraceInputs(List.of(
                new PlanStep.TraceInput(ingot, 7, DemandRole.CONSUMED, 0),
                new PlanStep.TraceInput(ingot, 77, DemandRole.CONSUMED, -1)));
        Map<IngredientKey, PlanResponse.Availability> materials = Map.of(
                IngredientKey.of(ingot), new PlanResponse.Availability(84, 77, 0));

        PlanResponse plan = new PlanResponse(true, "", target,
                List.of(producer, terminal), materials, List.of(),
                targetRecipe.toString(), null, null, 0, 0, 0, List.of(), 84);
        PlanTreeNode produced = PlanTreeModel.from(plan).findByKey(IngredientKey.of(ingot));

        assertEquals(84, PlanTreeModel.from(plan).root.children.stream().mapToLong(node -> node.amount).sum());
        assertEquals(7, produced.amount);
        assertEquals(7, produced.step.batches());
        assertEquals(7, produced.productionAmount);
        assertEquals(7, produced.displayAmount());
        assertEquals(0, produced.missingCount, "已经安排补做的差额不能显示为缺料");
    }

    @Test
    void leafUsesTheServerNetShortageInsteadOfGrossDemandMinusStock() {
        ResourceLocation recipe = new ResourceLocation("test", "target");
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);
        PlanStep terminal = new PlanStep(recipe, new ItemStack(Items.DIAMOND), 1, List.of(ingot));
        PlanResponse plan = new PlanResponse(false, "", terminal.output(), List.of(terminal),
                Map.of(IngredientKey.of(ingot), new PlanResponse.Availability(84, 77, 2)),
                List.of(), recipe.toString());
        PlanTreeNode leaf = PlanTreeModel.from(plan).findByKey(IngredientKey.of(ingot));
        assertEquals(84, leaf.needed);
        assertEquals(77, leaf.available);
        assertEquals(2, leaf.missingCount);
    }
}
