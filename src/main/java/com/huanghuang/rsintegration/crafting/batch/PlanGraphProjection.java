package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.GraphWork;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputKind;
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
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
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
                ItemStack primary = node.outputs().stream()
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
                                output.material().toStack(SaturatingLongMath.clampToInt(output.quantity())),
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
