package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;

import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Compares a DAG with its flat projection without changing execution semantics. */
public final class ExecutionEquivalence {
    private ExecutionEquivalence() {}

    /** Projects the authoritative graph order into a diagnostic flat shape. */
    public static List<ResolutionStep> projectFlatSteps(CraftPlanGraph graph) {
        return project(graph, false);
    }

    /** 只供已显式包含原生叶的真实终端追加等价性校验，不能代替完整 DAG 执行。 */
    public static List<ResolutionStep> projectOrdinarySteps(CraftPlanGraph graph) {
        return project(graph, true);
    }

    private static List<ResolutionStep> project(CraftPlanGraph graph, boolean omitPatternLeaves) {
        Map<NodeId, CraftNode> nodes = graph.nodesById();
        List<ResolutionStep> projected = new ArrayList<>(
                graph.topologicalOrder().size());
        for (NodeId nodeId : graph.topologicalOrder()) {
            CraftNode node = nodes.get(nodeId);
            if (node == null) throw new IllegalArgumentException("missing graph node " + nodeId);
            if (omitPatternLeaves && node.isPatternLeaf()) continue;
            projected.add(projectStep(node));
        }
        return List.copyOf(projected);
    }

    /** 直接投影执行图节点，不依赖列表位置或节点编号。 */
    public static ResolutionStep projectStep(CraftNode node) {
        if (node.isPatternLeaf()) throw new IllegalArgumentException("原生委托不可投影为普通配方步骤");
        ModType modType = ModType.findById(node.modTypeId());
        if (modType == null) {
            throw new IllegalArgumentException("unknown graph mod type " + node.modTypeId());
        }
        return new ResolutionStep(node.recipeId(), modType,
                node.recipeTypeId(), node.alternativeIds(), node.alternativeModTypeIds(),
                node.inferMode(), node.executions(), node.syntheticInput(), node.syntheticOutput(),
                node.outputs().stream().filter(output -> output.kind() == OutputKind.PRIMARY)
                        .filter(output -> output.targetProducing()
                                || !output.dynamicIdentity() && output.supportsDeterministicProjection())
                        .findFirst().map(output -> ProductionTarget.of(
                                output.resource(),
                                Math.max(1L, output.quantity())))
                        .orElse(null), node.magicCosts());
    }

    public static Report compare(CraftPlanGraph graph,
                                  List<ResolutionStep> flatSteps) {
        return compare(graph, flatSteps, false);
    }

    public static Report compareOrdinarySteps(CraftPlanGraph graph, List<ResolutionStep> flatSteps) {
        return compare(graph, flatSteps, true);
    }

    private static Report compare(CraftPlanGraph graph, List<ResolutionStep> flatSteps, boolean omitPatternLeaves) {
        Map<NodeId, CraftNode> nodes = graph.nodesById();
        List<Mismatch> mismatches = new ArrayList<>();
        List<NodeId> order = omitPatternLeaves ? graph.topologicalOrder().stream()
                .filter(id -> !nodes.get(id).isPatternLeaf()).toList() : graph.topologicalOrder();
        if (order.size() != flatSteps.size()) {
            mismatches.add(new Mismatch(-1, "node count " + order.size()
                    + " != flat step count " + flatSteps.size()));
        }
        int count = Math.min(order.size(), flatSteps.size());
        for (int i = 0; i < count; i++) {
            CraftNode node = nodes.get(order.get(i));
            if (node.isPatternLeaf()) {
                mismatches.add(new Mismatch(i, "native pattern is not a flat step"));
                continue;
            }
            ResolutionStep step = flatSteps.get(i);
            if (!node.recipeId().equals(step.recipeId())) {
                mismatches.add(new Mismatch(i, "recipe " + node.recipeId() + " != " + step.recipeId()));
            }
            if (node.executions() != step.executions()) {
                mismatches.add(new Mismatch(i, "executions " + node.executions()
                        + " != " + step.executions()));
            }
            if (!node.modTypeId().equals(step.modType().id())) {
                mismatches.add(new Mismatch(i, "mod type " + node.modTypeId()
                        + " != " + step.modType().id()));
            }
            if (!node.recipeTypeId().equals(step.recipeTypeId())) {
                mismatches.add(new Mismatch(i, "recipe type " + node.recipeTypeId()
                        + " != " + step.recipeTypeId()));
            }
            if (!node.alternativeIds().equals(step.alternativeIds())) {
                mismatches.add(new Mismatch(i, "alternative recipes differ"));
            }
            if (!node.alternativeModTypeIds().equals(step.alternativeModTypes())) {
                mismatches.add(new Mismatch(i, "alternative mod types differ"));
            }
            if (node.inferMode() != step.inferMode()) {
                mismatches.add(new Mismatch(i, "infer mode differs"));
            }
            if (!sameStack(node.syntheticInput(), step.syntheticInput())) {
                mismatches.add(new Mismatch(i, "synthetic input differs"));
            }
            if (!sameStack(node.syntheticOutput(), step.syntheticOutput())) {
                mismatches.add(new Mismatch(i, "synthetic output differs"));
            }
            ProductionTarget graphTarget = node.outputs().stream()
                    .filter(output -> output.kind() == OutputKind.PRIMARY)
                    .filter(output -> output.targetProducing()
                            || !output.dynamicIdentity() && output.supportsDeterministicProjection())
                    .findFirst()
                    .map(output -> ProductionTarget.of(
                            output.resource(), output.quantity()))
                    .orElse(null);
            if (!Objects.equals(graphTarget, step.productionTarget())) {
                mismatches.add(new Mismatch(
                        i,
                        "production target " + graphTarget
                                + " != " + step.productionTarget()
                ));
            }
            if (!node.magicCosts().equals(step.magicCosts())) {
                mismatches.add(new Mismatch(
                        i,
                        "magic costs " + node.magicCosts()
                                + " != " + step.magicCosts()
                ));
            }
        }
        return new Report(mismatches.isEmpty(), List.copyOf(mismatches));
    }

    public record Report(boolean equivalent, List<Mismatch> mismatches) {
        public Report { mismatches = List.copyOf(mismatches); }
    }

    public record Mismatch(int index, String detail) {}

    private static boolean sameStack(ItemStack left,
                                     ItemStack right) {
        if (left == null || right == null) return left == right;
        return left.getCount() == right.getCount()
                && MaterialMatcher.equivalentRuntimeFragment(left, right);
    }
}
