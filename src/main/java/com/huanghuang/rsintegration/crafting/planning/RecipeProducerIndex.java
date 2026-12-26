package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;

/** 生产者索引及同一配方 ID 的附加输出变体，避免裁剪时重扫所有输出桶。 */
public final class RecipeProducerIndex {
    record InputRef(RecipeNode recipe, int port) {}
    private final Map<ResourceLocation, List<InputRef>> dependents;
    private final List<RecipeNode> inputFree;
    private final boolean uncertainOutputs;
    private final Set<RecipeNode> nodes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<ResourceLocation, List<RecipeNode>> byItem;
    private final Map<ResourceLocation, List<MaterialRef>> additionalOutputs;
    private final Map<ResourceLocation, List<RecipeNode>> coProductProducers;
    private final Set<ResourceLocation> transitionOutputs;
    private final Map<ResourceLocation, Set<MaterialRef>> replaceTransitionOutputs;
    private final Set<ResourceLocation> wearTransitionOutputs;
    private final boolean hasUnknownTransition;
    private final long indexedEdges;

    private RecipeProducerIndex(Map<ResourceLocation, List<RecipeNode>> byItem,
                                Map<ResourceLocation, List<MaterialRef>> additionalOutputs,
                                Map<ResourceLocation, List<RecipeNode>> coProductProducers,
                                Map<ResourceLocation, List<InputRef>> dependents,
                                List<RecipeNode> inputFree, boolean uncertainOutputs,
                                Set<ResourceLocation> transitionOutputs,
                                Map<ResourceLocation, Set<MaterialRef>> replaceTransitionOutputs,
                                Set<ResourceLocation> wearTransitionOutputs,
                                boolean hasUnknownTransition, long indexedEdges) {
        this.byItem = Map.copyOf(byItem);
        this.additionalOutputs = Map.copyOf(additionalOutputs);
        this.coProductProducers = Map.copyOf(coProductProducers);
        this.dependents = Map.copyOf(dependents);
        this.inputFree = List.copyOf(inputFree);
        this.uncertainOutputs = uncertainOutputs;
        this.transitionOutputs = Set.copyOf(transitionOutputs);
        this.replaceTransitionOutputs = Map.copyOf(replaceTransitionOutputs);
        this.wearTransitionOutputs = Set.copyOf(wearTransitionOutputs);
        this.hasUnknownTransition = hasUnknownTransition;
        this.indexedEdges = indexedEdges;
        byItem.values().forEach(nodes::addAll);
    }

    static RecipeProducerIndex build(ImmutableRecipeGraph graph) {
        return build(graph, PlanningThreadContext::throwIfCancelled);
    }

    static RecipeProducerIndex build(ImmutableRecipeGraph graph, Runnable budgetCheck) {
        Map<ResourceLocation, List<RecipeNode>> byItem = new HashMap<>();
        Map<ResourceLocation, Set<MaterialRef>> variants = new HashMap<>();
        Map<ResourceLocation, List<RecipeNode>> coProducts = new HashMap<>();
        Map<ResourceLocation, List<InputRef>> dependents = new HashMap<>();
        Set<ResourceLocation> transitionOutputs = new LinkedHashSet<>();
        Map<ResourceLocation, Set<MaterialRef>> replaceTransitionOutputs = new HashMap<>();
        Set<ResourceLocation> wearTransitionOutputs = new LinkedHashSet<>();
        boolean hasUnknownTransition = false;
        List<RecipeNode> inputFree = new ArrayList<>();
        boolean uncertainOutputs = false;
        long edges = 0;
        for (Map.Entry<MaterialRef, List<RecipeNode>> entry : graph.recipesByOutput().entrySet()) {
            budgetCheck.run();
            for (RecipeNode node : entry.getValue()) {
                byItem.computeIfAbsent(node.output().itemId(), ignored -> new ArrayList<>()).add(node);
                if (node.inputs().isEmpty()) inputFree.add(node);
                if (node.outputNbtCopy() != null) uncertainOutputs = true;
                for (int port = 0; port < node.inputs().size(); port++) {
                    var input = node.inputs().get(port);
                    var transition = input.transition();
                    if (transition instanceof FrozenInputTransition.Replace replace) {
                        if (replace.replacement() != null) {
                            MaterialRef replacement = replace.replacement().material();
                            transitionOutputs.add(replacement.resourceId());
                            replaceTransitionOutputs.computeIfAbsent(replacement.resourceId(),
                                    ignored -> new LinkedHashSet<>()).add(replacement);
                        }
                    } else if (transition != null && !(transition instanceof FrozenInputTransition.Wear)) {
                        hasUnknownTransition = true;
                    }
                    // 去重范围只在同一个端口内。单选端口无重复候选，百万目录无需为每条边分配哈希表。
                    Set<ResourceLocation> items = input.alternatives().size() > 1 ? new LinkedHashSet<>() : null;
                    for (MaterialRef alternative : input.alternatives()) {
                        budgetCheck.run();
                        if (alternative.runtimeNbt() || alternative.constrainedNbt()) uncertainOutputs = true;
                        if (transition instanceof FrozenInputTransition.Wear) {
                            transitionOutputs.add(alternative.resourceId());
                            wearTransitionOutputs.add(alternative.resourceId());
                        }
                        if (items == null || items.add(alternative.itemId())) {
                            dependents.computeIfAbsent(alternative.itemId(), ignored -> new ArrayList<>())
                                    .add(new InputRef(node, port));
                            edges++;
                        }
                    }
                }
                // 只供乐观可达性分析使用，不把保证副产物变为可直接点选的生产目标。
                Set<ResourceLocation> sideItems = null;
                for (MaterialRef output : node.guaranteedOutputs().keySet()) {
                    if (output.runtimeNbt() || output.constrainedNbt()) uncertainOutputs = true;
                    if (output.itemId().equals(node.output().itemId())) continue;
                    if (sideItems == null) sideItems = new LinkedHashSet<>();
                    if (sideItems.add(output.itemId())) {
                        coProducts.computeIfAbsent(output.itemId(), ignored -> new ArrayList<>()).add(node);
                    }
                }
                RecipeNode canonical = graph.recipesById().get(node.recipeId());
                if (canonical == null || !canonical.output().equals(entry.getKey())) {
                    variants.computeIfAbsent(node.recipeId(), ignored -> new LinkedHashSet<>())
                            .add(entry.getKey());
                }
            }
        }
        byItem.replaceAll((ignored, nodes) -> List.copyOf(nodes));
        Map<ResourceLocation, List<MaterialRef>> additionalOutputs = new HashMap<>();
        variants.forEach((recipeId, outputs) -> additionalOutputs.put(recipeId, List.copyOf(outputs)));
        coProducts.replaceAll((ignored, nodes) -> List.copyOf(nodes));
        dependents.replaceAll((ignored, refs) -> List.copyOf(refs));
        replaceTransitionOutputs.replaceAll((ignored, refs) -> Set.copyOf(refs));
        return new RecipeProducerIndex(byItem, additionalOutputs, coProducts, dependents, inputFree,
                uncertainOutputs, transitionOutputs, replaceTransitionOutputs, wearTransitionOutputs,
                hasUnknownTransition, edges);
    }

    long indexedEdges() { return indexedEdges; }

    List<RecipeNode> producers(ResourceLocation itemId) {
        return byItem.getOrDefault(itemId, List.of());
    }

    List<RecipeNode> coProductProducers(ResourceLocation itemId) {
        return coProductProducers.getOrDefault(itemId, List.of());
    }

    List<InputRef> dependents(ResourceLocation itemId) { return dependents.getOrDefault(itemId, List.of()); }
    List<RecipeNode> inputFree() { return inputFree; }
    boolean uncertainOutputs() { return uncertainOutputs; }
    boolean hasTransitionOutput(ResourceLocation id) { return transitionOutputs.contains(id); }
    Set<ResourceLocation> transitionOutputs() { return transitionOutputs; }

    /** 按 NBT 精确/部分匹配判断固定替换余物是否可能满足需求，耐久损耗或未知转换保守放行。 */
    boolean mayProduceTransitionOutput(MaterialRef wanted, NbtMatchMode mode) {
        return mayProduceTransitionOutput(wanted, mode, PlanningThreadContext::throwIfCancelled);
    }

    boolean mayProduceTransitionOutput(MaterialRef wanted, NbtMatchMode mode, Runnable budgetCheck) {
        if (hasUnknownTransition || wearTransitionOutputs.contains(wanted.resourceId())) return true;
        Set<MaterialRef> replacements = replaceTransitionOutputs.get(wanted.resourceId());
        if (replacements == null) return false;
        for (MaterialRef output : replacements) {
            budgetCheck.run();
            if (output.kind() == wanted.kind()
                    && (wanted.runtimeNbt() || wanted.constrainedNbt()
                    || output.runtimeNbt() || output.constrainedNbt()
                    || ImmutableRecipeGraphProjector.matchesAlternative(output, wanted, mode))) {
                return true;
            }
        }
        return false;
    }
    boolean contains(RecipeNode node) { return nodes.contains(node); }

    List<MaterialRef> additionalOutputs(ResourceLocation recipeId) {
        return additionalOutputs.getOrDefault(recipeId, List.of());
    }

    List<MaterialRef> outputs(ImmutableRecipeGraph graph, ResourceLocation recipeId) {
        List<MaterialRef> additional = additionalOutputs(recipeId);
        RecipeNode canonical = graph.recipesById().get(recipeId);
        if (canonical == null) return additional;
        if (additional.isEmpty()) return List.of(canonical.output());
        List<MaterialRef> result = new ArrayList<>(additional.size() + 1);
        result.add(canonical.output());
        result.addAll(additional);
        return result;
    }
}
