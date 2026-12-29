package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.GraphWork;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.EdgeView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.InputView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.NodeView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.OutputView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.RootEdgeView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.RootView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.SourceView;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView.UnresolvedView;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 将内部材料流图投影为客户端可展示的协议快照。 */
public final class PlanGraphProjection {
    private PlanGraphProjection() {}

    public static PlanGraphView from(CraftPlanGraph graph) {
        return from(graph, Map.of());
    }

    public static PlanGraphView pendingRoots(List<ScaledIngredientSpec> specs) {
        var roots = new ArrayList<RootView>();
        for (var spec : specs) {
            if (spec.isEmpty()) continue;
            roots.add(pendingRoot(spec.ingredient(), spec.count(), spec.role()));
        }
        return new PlanGraphView(CraftPlanGraph.CURRENT_VERSION, List.of(), List.of(), roots, List.of(), List.of());
    }

    /** 搜索预算用完时，只展示能够重放的分配，剩余根为待规划。 */
    public static PlanGraphView fromBoundedSearch(CraftPlanGraph draft) {
        var view = from(draft);
        var roots = view.roots().stream().map(root -> root.allocations().isEmpty()
                ? new RootView(root.display(), root.quantity(), 0L, List.of(), root.roleOrdinal()) : root).toList();
        return new PlanGraphView(view.version(), view.nodes(), view.edges(), roots,
                view.unresolved(), view.topologicalOrder(), view.magicCosts());
    }

    /**
     * @param parallelPlans 计划阶段估算的节点并行分派快照；没有估算的节点为 null。
     */
    public static PlanGraphView from(CraftPlanGraph graph,
                                     Map<Integer, ParallelPlan> parallelPlans) {
        Projection work = new Projection(graph, parallelPlans);
        work.advance(Long.MAX_VALUE);
        return work.result();
    }

    public static final class Projection extends GraphWork {
        private PlanGraphView result;

        public Projection(CraftPlanGraph graph, Map<Integer, ParallelPlan> parallelPlans) {
            List<NodeView> nodes = new ArrayList<>(graph.nodes().size());
            scan(graph.nodes()::iterator, node -> {
                ItemStack primary = node.isPatternLeaf() ? node.patternLeaf().target().toStack().copyWithCount(node.patternLeaf().amount()) : node.outputs().stream()
                        .filter(output -> output.kind() == OutputKind.PRIMARY
                                || output.kind() == OutputKind.DYNAMIC)
                        .findFirst()
                        .map(output -> output.material().toStack(
                                Math.max(1, SaturatingLongMath.clampToInt(
                                        output.quantity() / Math.max(1, node.executions())))))
                        .orElseGet(() -> node.syntheticOutput() != null
                                ? node.syntheticOutput().copy() : ItemStack.EMPTY);
                List<InputView> inputs = node.inputs().stream()
                        .map(input -> new InputView(input.id().index(), input.displayHint(),
                                input.quantity(), input.role().ordinal()))
                        .toList();
                List<OutputView> outputs = node.outputs().stream()
                    .map(output -> new OutputView(output.id().index(),
                                node.isPatternLeaf() ? node.patternLeaf().target().toStack().copyWithCount(node.patternLeaf().amount()) : output.material().toStack(SaturatingLongMath.clampToInt(output.quantity())),
                                output.quantity(), output.kind().ordinal()))
                        .toList();
                nodes.add(new NodeView(node.id().value(), node.recipeId(), node.modTypeId(),
                        node.executions(), primary, node.alternativeIds(), node.alternativeModTypeIds(),
                        inputs, outputs, parallelPlans.get(node.id().value())));
            });

            List<EdgeView> edges = new ArrayList<>(graph.allocations().size());
            scan(graph.allocations()::iterator, allocation -> {
                SourceView source = source(allocation.source());
                edges.add(new EdgeView(allocation.consumer().nodeId().value(),
                        allocation.consumer().index(), source,
                        allocation.material().toStack(
                                SaturatingLongMath.clampToInt(allocation.quantity())),
                        allocation.quantity()));
            });

            List<RootView> roots = new ArrayList<>();
            scan(graph.rootDemands()::iterator, root -> roots.add(new RootView(root.displayHint(), root.quantity(), root.unresolvedQuantity(),
                            root.allocations().stream()
                                    .map(allocation -> new RootEdgeView(source(allocation.source()),
                                            allocation.material().toStack(
                                                    SaturatingLongMath.clampToInt(allocation.quantity())),
                                            allocation.quantity()))
                                    .toList(), root.role().ordinal())));

            List<UnresolvedView> unresolved = new ArrayList<>();
            scan(graph.unresolvedDemands()::iterator, missing -> unresolved.add(new UnresolvedView(missing.consumer().nodeId().value(),
                            missing.consumer().index(), missing.displayHint(), missing.quantity())));
            once(() -> result = new PlanGraphView(graph.version(), nodes, edges, roots, unresolved,
                    graph.topologicalOrder().stream().map(NodeId::value).toList(),
                    graph.magicCosts()));
        }

        public PlanGraphView result() {
            requireComplete();
            return result;
        }
    }

    private static SourceView source(MaterialSource source) {
        if (source instanceof MaterialSource.ProducerOutput producer) {
            return new SourceView(false, producer.outputPort().nodeId().value(),
                    producer.outputPort().index());
        }
        return new SourceView(true, -1, -1, ((MaterialSource.InitialPool) source).extensionId());
    }

    /** 失败轨迹只生成展示协议，不能传给执行或账本。 */
    @Nullable
    public static PlanGraphView fromPureDraft(PureRecipePlanner.Result plan, ImmutableRecipeGraph graph) {
        var trace = plan.previewTrace();
        if (plan.feasible() || trace == null || trace.roots() == null || trace.rootSpecs().isEmpty()
                || trace.inputs().size() != plan.steps().size()) return null;
        try {
            return projectPureDraft(plan, graph, trace);
        } catch (IllegalArgumentException mismatch) {
            // 失效的展示物品或图约束不影响原缺料判定，保留平面卡片。
            return null;
        }
    }

    @Nullable
    private static PlanGraphView projectPureDraft(PureRecipePlanner.Result plan, ImmutableRecipeGraph graph,
                                                  PureRecipePlanner.PreviewTrace trace) {
        var nodes = new ArrayList<NodeView>();
        var edges = new ArrayList<EdgeView>();
        var unresolved = new ArrayList<UnresolvedView>();
        var ports = new ArrayList<Map<MaterialRef, Integer>>();
        for (int i = 0; i < plan.steps().size(); i++) {
            var step = plan.steps().get(i);
            var node = graph.recipesById().get(step.recipeId());
            if (node == null || step.batches() > Integer.MAX_VALUE) return null;
            var material = step.demandedOutput() == null ? node.output() : step.demandedOutput();
            if (node.hasInputTransitions() || node.hasSlotBindings()) return null;
            var output = PurePlanGraphAdapter.displayStack(material);
            if (material.isItem()) output.setCount(SaturatingLongMath.clampToInt(node.outputCount()));
            var inputs = new ArrayList<InputView>();
            for (var input : trace.inputs().get(i)) {
                var item = PurePlanGraphAdapter.displayStack(input.material());
                int port = inputs.size();
                inputs.add(new InputView(port, item, input.quantity(), input.role().ordinal()));
                // 未展开的待定需求不能落入初始库存分配，遇到时直接放弃草图投影。
                if (input.pending()) return null;
                if (input.shortage()) unresolved.add(new UnresolvedView(i, port, item, input.quantity()));
                else {
                    var source = draftSource(input, ports);
                    if (source == null) return null;
                    edges.add(new EdgeView(i, port, source, item, input.quantity()));
                }
            }
            long count = SaturatingLongMath.multiply(node.outputCount(), step.batches());
            var outputs = new ArrayList<OutputView>();
            var outputPorts = new HashMap<MaterialRef, Integer>();
            outputs.add(new OutputView(0, output, count, OutputKind.PRIMARY.ordinal()));
            outputPorts.put(material, 0);
            outputPorts.put(node.output(), 0);
            for (var side : node.guaranteedOutputs().entrySet()) {
                if (side.getKey().equals(node.output()) || outputPorts.containsKey(side.getKey())) continue;
                int index = outputs.size();
                outputPorts.put(side.getKey(), index);
                outputs.add(new OutputView(index, PurePlanGraphAdapter.displayStack(side.getKey()),
                        SaturatingLongMath.multiply(side.getValue(), step.batches()), OutputKind.SECONDARY.ordinal()));
            }
            ports.add(outputPorts);
            nodes.add(new NodeView(i, node.recipeId(), node.modTypeId(), (int) step.batches(), output,
                    List.of(), List.of(), inputs, outputs, null));
        }
        var roots = new ArrayList<RootView>();
        int cursor = 0;
        for (var root : trace.rootSpecs()) {
            long remaining = root.count();
            long missing = 0;
            var allocations = new ArrayList<RootEdgeView>();
            var display = PurePlanGraphAdapter.displayStack(root.alternatives().get(0));
            while (remaining > 0) {
                if (cursor == trace.roots().size()) return null;
                var part = trace.roots().get(cursor++);
                if (part.quantity() > remaining || part.role() != root.role()) return null;
                remaining -= part.quantity();
                if (part.pending()) return null;
                if (part.shortage()) missing += part.quantity();
                else {
                    var source = draftSource(part, ports);
                    if (source == null) return null;
                    allocations.add(new RootEdgeView(source,
                            PurePlanGraphAdapter.displayStack(part.material()), part.quantity()));
                }
            }
            roots.add(new RootView(display, root.count(), missing, allocations, root.role().ordinal()));
        }
        if (cursor != trace.roots().size()) return null;
        return new PlanGraphView(CraftPlanGraph.CURRENT_VERSION, nodes, edges, roots, unresolved,
                nodes.stream().map(NodeView::nodeId).toList(), plan.magicCosts());
    }

    @Nullable
    private static SourceView draftSource(PureRecipePlanner.PreviewDemand input, List<Map<MaterialRef, Integer>> ports) {
        if (input.producer() < 0) return new SourceView(true, -1, -1, input.extensionId());
        if (input.producer() >= ports.size()) return null;
        var port = ports.get(input.producer()).get(input.material());
        return port == null ? null : new SourceView(false, input.producer(), port);
    }

    /** 已结算根按原槽位回填，尚未展开的根只进入预览。 */
    public static PlanGraphView fromDraft(CraftPlanGraph completed, List<Integer> completedOrders,
                                          Map<Integer, ScaledIngredientSpec> pendingRoots) {
        var settled = from(completed);
        var ordered = new TreeMap<Integer, RootView>();
        var roots = settled.roots().iterator();
        for (int order : completedOrders) ordered.put(order, roots.next());
        pendingRoots.forEach((order, root) ->
                ordered.put(order, pendingRoot(root.ingredient(), root.count(), root.role())));
        return new PlanGraphView(settled.version(), settled.nodes(), settled.edges(), List.copyOf(ordered.values()),
                settled.unresolved(), settled.topologicalOrder(), settled.magicCosts());
    }

    public static RootView pendingRoot(Ingredient input, long quantity, DemandRole role) {
        try {
            for (var option : input.getItems()) if (!option.isEmpty())
                return new RootView(option, quantity, 0L, List.of(), role.ordinal());
        } catch (RuntimeException | LinkageError unavailable) {
            // 动态谓词连展示变体也无法提供时，仍保留槽位数量，不伪造物品。
        }
        return new RootView(ItemStack.EMPTY, quantity, 0L, List.of(), role.ordinal());
    }
}
