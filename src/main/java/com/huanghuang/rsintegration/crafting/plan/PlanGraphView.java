package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ObjLongConsumer;

/** 服务端生成的材料流展示快照；客户端仅展示，提交确认时由服务端重新解析。 */
public record PlanGraphView(
        int version,
        List<NodeView> nodes,
        List<EdgeView> edges,
        List<RootView> roots,
        List<UnresolvedView> unresolved,
        List<Integer> topologicalOrder,
        List<MagicResourceCost> magicCosts,
        Map<IngredientKey, List<RecipeOption>> recipeOptions
) {
    public PlanGraphView(int version, List<NodeView> nodes, List<EdgeView> edges,
                         List<RootView> roots, List<UnresolvedView> unresolved,
                         List<Integer> topologicalOrder, List<MagicResourceCost> magicCosts) {
        this(version, nodes, edges, roots, unresolved, topologicalOrder, magicCosts, Map.of());
    }

    public PlanGraphView(int version, List<NodeView> nodes, List<EdgeView> edges,
                         List<RootView> roots, List<UnresolvedView> unresolved,
                         List<Integer> topologicalOrder) {
        this(version, nodes, edges, roots, unresolved, topologicalOrder, List.of());
    }

    public PlanGraphView {
        nodes = List.copyOf(nodes);
        edges = List.copyOf(edges);
        roots = List.copyOf(roots);
        unresolved = List.copyOf(unresolved);
        topologicalOrder = List.copyOf(topologicalOrder);
        magicCosts = MagicResourceCost.merge(magicCosts);
        Map<IngredientKey, List<RecipeOption>> detached = new LinkedHashMap<>();
        recipeOptions.forEach((material, options) -> detached.put(material, List.copyOf(options)));
        recipeOptions = Collections.unmodifiableMap(detached);
    }

    @Nullable
    public NodeView node(int nodeId) {
        for (NodeView node : nodes) if (node.nodeId() == nodeId) return node;
        return null;
    }

    /** 只枚举已经分配到初始库存的材料，包括直接供给目标配方的材料。 */
    public void visitInitialAllocations(ObjLongConsumer<ItemStack> accept) {
        for (EdgeView edge : edges) {
            if (edge.source().initial()) accept.accept(edge.material(), edge.quantity());
        }
        for (RootView root : roots) {
            for (RootEdgeView edge : root.allocations()) {
                if (edge.source().initial()) accept.accept(edge.material(), edge.quantity());
            }
        }
    }

    @FunctionalInterface
    public interface ExtensionAllocationConsumer {
        void accept(ResourceLocation sourceId, ItemStack material, long quantity);
    }

    public void visitExtensionAllocations(ExtensionAllocationConsumer accept) {
        for (EdgeView edge : edges) {
            if (edge.source().extensionId() != null) accept.accept(edge.source().extensionId(), edge.material(), edge.quantity());
        }
        for (RootView root : roots) {
            for (RootEdgeView edge : root.allocations()) {
                if (edge.source().extensionId() != null) accept.accept(edge.source().extensionId(), edge.material(), edge.quantity());
            }
        }
    }

    /** 只枚举外部承担的数量，生产者的输出不再计入初始库存。 */
    /** 初始库存中由扩展材料来源承诺提供的份额。 */
    public Map<IngredientKey, Long> extensionAmounts() {
        var counts = new LinkedHashMap<IngredientKey, Long>();
        visitExtensionAllocations((source, stack, count) -> {
            if (stack == null || stack.isEmpty() || count <= 0L) return;
            counts.merge(IngredientKey.of(stack), count, SaturatingLongMath::add);
        });
        return Collections.unmodifiableMap(counts);
    }

    public void visitExternalDemand(ObjLongConsumer<ItemStack> accept) {
        visitInitialAllocations(accept);
        visitUnresolvedDemand(accept);
    }

    /** 展示物品只是未分配需求的代表，不能据此认定现货已通过配方匹配。 */
    public void visitUnresolvedDemand(ObjLongConsumer<ItemStack> accept) {
        for (RootView root : roots) {
            if (root.unresolvedQuantity() > 0)
                accept.accept(root.display(), root.unresolvedQuantity());
        }
        for (UnresolvedView input : unresolved) accept.accept(input.display(), input.quantity());
    }

    public boolean hasUnresolvedDemands() {
        return !unresolved.isEmpty() || roots.stream().anyMatch(root -> root.unresolvedQuantity() > 0 || root.pending());
    }

    /** 卡片和递归树共用已经通过服务端可用性检查的候选，不改动执行节点或材料边。 */
    public PlanGraphView withNodePresentations(Map<Integer, PlanStep> byNode) {
        List<NodeView> enriched = nodes.stream().map(node -> {
            PlanStep step = byNode.get(node.nodeId());
            return step == null ? node : node.withPresentation(step);
        }).toList();
        return new PlanGraphView(version, enriched, edges, roots, unresolved,
                topologicalOrder, magicCosts, recipeOptions);
    }

    /** 库存材料的可选生产者独立于执行节点，不能伪造一条待生产步骤。 */
    public PlanGraphView withRecipeOptions(Map<IngredientKey, List<RecipeOption>> options) {
        return new PlanGraphView(version, nodes, edges, roots, unresolved,
                topologicalOrder, magicCosts, options);
    }

    public record RecipeOption(ResourceLocation recipeId, String modTypeId) {}

    public record NodeView(int nodeId, ResourceLocation recipeId, String modTypeId,
                           int executions, ItemStack primaryOutput,
                           List<ResourceLocation> alternativeIds,
                           List<String> alternativeModTypeIds,
                           List<InputView> inputs, List<OutputView> outputs,
                           @Nullable ParallelPlan parallelPlan, Grid grid) {
        public NodeView(int nodeId, ResourceLocation recipeId, String modTypeId,
                        int executions, ItemStack primaryOutput,
                        List<ResourceLocation> alternativeIds, List<String> alternativeModTypeIds,
                        List<InputView> inputs, List<OutputView> outputs, @Nullable ParallelPlan parallelPlan) {
            this(nodeId, recipeId, modTypeId, executions, primaryOutput, alternativeIds,
                    alternativeModTypeIds, inputs, outputs, parallelPlan, Grid.NONE);
        }
        public NodeView(int nodeId, ResourceLocation recipeId, String modTypeId,
                        int executions, ItemStack primaryOutput,
                        List<ResourceLocation> alternativeIds,
                        List<String> alternativeModTypeIds,
                        List<InputView> inputs, List<OutputView> outputs) {
            this(nodeId, recipeId, modTypeId, executions, primaryOutput,
                    alternativeIds, alternativeModTypeIds, inputs, outputs, null);
        }

        public NodeView(int nodeId, ResourceLocation recipeId, String modTypeId,
                        int executions, ItemStack primaryOutput,
                        List<InputView> inputs, List<OutputView> outputs) {
            this(nodeId, recipeId, modTypeId, executions, primaryOutput,
                    List.of(), List.of(), inputs, outputs, null);
        }

        public NodeView {
            primaryOutput = primaryOutput.copy();
            alternativeIds = List.copyOf(alternativeIds);
            alternativeModTypeIds = List.copyOf(alternativeModTypeIds);
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
            grid.validate(inputs, executions);
        }

        public NodeView withPresentation(PlanStep step) {
            if (!recipeId.equals(step.recipeId())) throw new IllegalArgumentException("配方与节点不符");
            return new NodeView(nodeId, recipeId, modTypeId, executions, primaryOutput,
                    step.alternatives(), step.alternativeModTypes(), inputs, outputs, parallelPlan,
                    Grid.bind(step, inputs, executions));
        }

        public PlanStep asPlanStep() {
            int runCount = Math.max(1, executions);
            List<ItemStack> displayInputs = inputs.stream()
                    .map(input -> input.display().copyWithCount(
                            SaturatingLongMath.clampToInt(input.perExecutionQuantity(runCount))))
                    .toList();
            List<DemandRole> inputRoles = inputs.stream().map(InputView::role).toList();
            if (!grid.slots().isEmpty()) {
                displayInputs = grid.slots().stream().map(slot -> slot.count() == 0 ? ItemStack.EMPTY
                        : inputs.get(slot.input()).display().copyWithCount(slot.count())).toList();
                inputRoles = grid.slots().stream().map(slot -> slot.count() == 0 ? DemandRole.CONSUMED
                        : inputs.get(slot.input()).role()).toList();
            }
            return new PlanStep(recipeId, primaryOutput.copy(), runCount,
                    displayInputs, alternativeIds, ModType.byId(modTypeId), grid.depth(),
                    !alternativeIds.isEmpty(), grid.width(), grid.height(), alternativeModTypeIds, inputRoles,
                    false, parallelPlan);
        }
    }

    /** 槽位只引用本节点的输入及其份额；物品、NBT 和角色不在展示协议中重复存储。 */
    public record GridSlot(int input, int count) {}

    public record Grid(int width, int height, int depth, List<GridSlot> slots) {
        static final Grid NONE = new Grid(0, 0, 0, List.of());

        public Grid {
            slots = List.copyOf(slots);
            if (depth < 0 || width < 0 || height < 0 || width > 3 || height > 3
                    || (width == 0) != (height == 0) || slots.size() > width * height
                    || slots.isEmpty() != (width == 0)) throw new IllegalArgumentException("预览网格尺寸无效");
        }

        private void validate(List<InputView> inputs, int executions) {
            if (slots.isEmpty()) return;
            long[] remaining = quantities(inputs, executions);
            for (GridSlot slot : slots) {
                if (slot.count == 0 && slot.input == -1) continue;
                if (slot.input < 0 || slot.input >= remaining.length || slot.count <= 0
                        || (remaining[slot.input] -= slot.count) < 0)
                    throw new IllegalArgumentException("预览网格引用无效");
            }
            for (long count : remaining) if (count != 0) throw new IllegalArgumentException("预览网格数量不符");
        }

        private static long[] quantities(List<InputView> inputs, int executions) {
            return inputs.stream().mapToLong(input -> input.perExecutionQuantity(Math.max(1, executions))).toArray();
        }

        private static Grid bind(PlanStep presentation, List<InputView> inputs, int executions) {
            Grid linear = presentation.depth() == 0 ? NONE : new Grid(0, 0, presentation.depth(), List.of());
            int width = presentation.recipeWidth(), height = presentation.recipeHeight();
            if (width < 1 || height < 1 || width > 3 || height > 3 || presentation.inputs().isEmpty()
                    || presentation.inputs().size() > width * height) return linear;
            long[] remaining = quantities(inputs, executions);
            List<GridSlot> slots = new ArrayList<>();
            for (int slot = 0; slot < presentation.inputs().size(); slot++) {
                ItemStack template = presentation.inputs().get(slot);
                if (template.isEmpty()) {
                    slots.add(new GridSlot(-1, 0));
                    continue;
                }
                int matched = -1;
                for (int i = 0; i < inputs.size(); i++) {
                    if (remaining[i] >= template.getCount()
                            && inputs.get(i).role() == presentation.inputRole(slot)
                            && ItemStack.isSameItemSameTags(template, inputs.get(i).display())) {
                        matched = i;
                        break;
                    }
                }
                if (matched < 0) return linear;
                slots.add(new GridSlot(matched, template.getCount()));
                remaining[matched] -= template.getCount();
            }
            for (long count : remaining) if (count != 0L) return linear;
            return new Grid(width, height, presentation.depth(), slots);
        }
    }

    public record InputView(int portIndex, ItemStack display, long quantity, int roleOrdinal) {
        public InputView { display = display.copyWithCount(1); }

        private long perExecutionQuantity(int executions) {
            if (roleOrdinal == DemandRole.CATALYST.ordinal()
                    || roleOrdinal == DemandRole.FUEL.ordinal()
                    || roleOrdinal == DemandRole.DURABILITY.ordinal()) return quantity;
            return Math.max(1L, SaturatingLongMath.ceilDiv(quantity, executions));
        }

        public DemandRole role() {
            DemandRole[] roles = DemandRole.values();
            return roleOrdinal >= 0 && roleOrdinal < roles.length
                    ? roles[roleOrdinal] : DemandRole.CONSUMED;
        }
    }

    public record OutputView(int portIndex, ItemStack display, long quantity, int kindOrdinal) {
        public OutputView { display = display.copyWithCount(1); }
        public OutputKind kind() {
            OutputKind[] values = OutputKind.values();
            return kindOrdinal >= 0 && kindOrdinal < values.length
                    ? values[kindOrdinal] : OutputKind.PRIMARY;
        }
    }

    public record SourceView(boolean initial, int producerNodeId, int producerPortIndex,
                             @Nullable ResourceLocation extensionId) {
        public SourceView(boolean initial, int producerNodeId, int producerPortIndex) {
            this(initial, producerNodeId, producerPortIndex, null);
        }

        static SourceView fromInitial() { return new SourceView(true, -1, -1); }
        static SourceView fromProducer(int nodeId, int portIndex) {
            return new SourceView(false, nodeId, portIndex);
        }
    }

    public record EdgeView(int consumerNodeId, int consumerPortIndex, SourceView source,
                           ItemStack material, long quantity) {
        public EdgeView { material = material.copyWithCount(1); }
    }

    public record RootView(ItemStack display, long quantity, long unresolvedQuantity,
                           List<RootEdgeView> allocations, int roleOrdinal) {
        /** 已结算的正数量根必有分配或明确缺口；两者都没有表示尚未展开，非执行图状态。 */
        public boolean pending() { return quantity > 0L && unresolvedQuantity == 0L && allocations.isEmpty(); }

        public RootView(ItemStack display, long quantity, long unresolvedQuantity,
                        List<RootEdgeView> allocations) {
            this(display, quantity, unresolvedQuantity, allocations, DemandRole.CONSUMED.ordinal());
        }

        public RootView {
            display = display.copyWithCount(1);
            allocations = List.copyOf(allocations);
        }

        public DemandRole role() {
            DemandRole[] roles = DemandRole.values();
            return roleOrdinal >= 0 && roleOrdinal < roles.length
                    ? roles[roleOrdinal] : DemandRole.CONSUMED;
        }
    }

    public record RootEdgeView(SourceView source, ItemStack material, long quantity) {
        public RootEdgeView { material = material.copyWithCount(1); }
    }

    public record UnresolvedView(int consumerNodeId, int consumerPortIndex,
                                 ItemStack display, long quantity) {
        public UnresolvedView { display = display.copyWithCount(1); }
    }
}
