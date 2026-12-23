package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.ResourceKind;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 只保存本次请求的遍历位置。世界相关回调由调用方在服务器线程推进。 */
public final class RecipeDependencyCapture {
    private record ResourceLookup(ResourceKind kind, ResourceLocation id) {}
    private record ContextInputKey(ResourceLocation recipeId, String machine, List<IngredientRef> inputs) {
        ContextInputKey(RecipeNode recipe) {
            this(recipe.recipeId(), recipe.modTypeId(), recipe.inputs());
        }
    }

    /** 只按配方 ID 分桶，避免每个候选都对完整 RecipeNode 做深哈希。 */
    private record VariantKey(RecipeNode node) {
        @Override
        public int hashCode() {
            return node.recipeId().hashCode();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof VariantKey key && node.equals(key.node);
        }
    }

    private final ImmutableRecipeGraph graph;
    private final ResourceLocation targetId;
    @Nullable private final RecipeNode dynamicRoot;
    private final List<RecipeNode> variants;
    @Nullable private final Function<RecipeNode, List<IngredientRef>> captureInputs;
    @Nullable private final Function<ResourceLocation, List<RecipeNode>> captureProducers;
    private final Runnable checkpoint;
    @Nullable private final RecipeProducerIndex published;
    private final boolean buildLocalIndex;

    private final Map<ResourceLocation, List<RecipeNode>> localProducers = new HashMap<>();
    private final Map<ResourceLocation, Set<MaterialRef>> localOutputs = new HashMap<>();
    private Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> indexBuckets;
    private Map.Entry<MaterialRef, List<RecipeNode>> indexBucket;
    private Iterator<RecipeNode> indexNodes = Collections.emptyIterator();

    private final Map<ContextInputKey, List<IngredientRef>> replacements = new HashMap<>();
    private final Map<ResourceKind, Set<ResourceLocation>> neededResources = new EnumMap<>(ResourceKind.class);
    private final ArrayDeque<ResourceLookup> pendingResources = new ArrayDeque<>();
    // 每个 ID 的首个变体随遍历顺序记录，仅碰到同 ID 的其他变体时才需要额外去重。
    private final Map<ResourceLocation, RecipeNode> visitedRecipes = new LinkedHashMap<>();
    private final Set<VariantKey> additionalVariants = new HashSet<>();
    private final Map<MaterialRef, List<RecipeNode>> captured = new LinkedHashMap<>();
    private ResourceLookup resource;
    private Iterator<RecipeNode> producers = Collections.emptyIterator();
    private Iterator<RecipeNode> frozen = Collections.emptyIterator();
    private Iterator<IngredientRef> inputs = Collections.emptyIterator();
    private List<IngredientRef> previousInputs = List.of();
    private Iterator<MaterialRef> alternatives = Collections.emptyIterator();
    private int nextVariant;
    private boolean seeded;

    private final Set<MaterialRef> selectedOutputs = new LinkedHashSet<>();
    private final Map<ResourceLocation, RecipeNode> selectedById = new LinkedHashMap<>();
    private final Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>();
    private final Map<ResourceLocation, Set<MaterialRef>> coProducts = new LinkedHashMap<>();
    private Iterator<ResourceLocation> recipeIds;
    private Iterator<MaterialRef> recipeOutputs = Collections.emptyIterator();
    private Iterator<MaterialRef> outputs;
    private Iterator<RecipeNode> outputNodes = Collections.emptyIterator();
    private MaterialRef output;
    private Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> frozenBuckets;
    private ImmutableRecipeGraph result;

    RecipeDependencyCapture(ImmutableRecipeGraph graph, ResourceLocation targetId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs, @Nullable RecipeNode dynamicRoot,
            List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers, boolean sliced) {
        this.graph = graph;
        this.targetId = targetId;
        this.captureInputs = captureInputs;
        this.dynamicRoot = dynamicRoot;
        this.variants = List.copyOf(variants);
        this.checkpoint = checkpoint;
        this.captureProducers = captureProducers;
        this.published = sliced ? PublishedProjectionStore.readyProducerIndex(graph)
                : PublishedProjectionStore.publishedProducerIndex(graph);
        this.buildLocalIndex = sliced && published == null;

        RecipeNode target = dynamicRoot == null ? graph.recipesById().get(targetId) : dynamicRoot;
        if (target == null) {
            result = graph;
        } else {
            if (buildLocalIndex) indexBuckets = graph.recipesByOutput().entrySet().iterator();
            visitedRecipes.put(targetId, target);
        }
    }

    public boolean advance(BooleanSupplier hasBudget) {
        while (result == null && hasBudget.getAsBoolean()) {
            checkpoint.run();
            if (indexBuckets != null) indexNext();
            else if (recipeIds == null) traverseNext();
            else assembleNext();
        }
        return result != null;
    }

    public ImmutableRecipeGraph result() {
        if (result == null) throw new IllegalStateException("请求依赖图尚未采集完成");
        return result;
    }

    private void indexNext() {
        if (indexNodes.hasNext()) {
            var node = indexNodes.next();
            localProducers.computeIfAbsent(node.output().resourceId(), ignored -> new ArrayList<>()).add(node);
            var canonical = graph.recipesById().get(node.recipeId());
            if (canonical == null || !canonical.output().equals(indexBucket.getKey())) {
                localOutputs.computeIfAbsent(node.recipeId(), ignored -> new LinkedHashSet<>()).add(indexBucket.getKey());
            }
        } else if (indexBuckets.hasNext()) {
            indexBucket = indexBuckets.next();
            indexNodes = indexBucket.getValue().iterator();
        } else {
            indexBuckets = null;
            indexBucket = null;
        }
    }

    private void traverseNext() {
        if (!seeded) {
            var target = dynamicRoot == null ? graph.recipesById().get(targetId) : dynamicRoot;
            inputs = inputsFor(target).iterator();
            seeded = true;
        } else if (alternatives.hasNext()) {
            enqueue(alternatives.next());
        } else if (inputs.hasNext()) {
            var input = inputs.next();
            if (input.recursive()) {
                var options = input.alternatives();
                if (options.size() == 1) enqueue(options.get(0));
                else alternatives = options.iterator();
            }
        } else if (nextVariant < variants.size()) {
            inputs = variants.get(nextVariant++).inputs().iterator();
        } else if (producers.hasNext()) {
            visitProducer(producers.next());
        } else if (frozen.hasNext()) {
            var node = frozen.next();
            if (node.recipeId().equals(targetId) || graph.recipesById().containsKey(node.recipeId())) return;
            captured.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
            visitProducer(node);
        } else if (!pendingResources.isEmpty()) {
            resource = pendingResources.removeFirst();
            var id = resource.id();
            var indexed = published != null ? published.producers(id) : buildLocalIndex
                    ? localProducers.getOrDefault(id, List.of()) : PlanningLookupCache.producers(graph, id, checkpoint);
            producers = indexed.iterator();
            frozen = captureProducers != null && resource.kind() == ResourceKind.ITEM
                    ? captureProducers.apply(id).iterator() : Collections.emptyIterator();
        } else if (dynamicRoot == null && captured.isEmpty()
                && (captureProducers != null || visitedRecipes.size() == graph.recipesById().size() && replacements.isEmpty())) {
            result = graph;
        } else {
            recipeIds = visitedRecipes.keySet().iterator();
        }
    }

    private void enqueue(MaterialRef material) {
        var kind = material.kind();
        var id = material.resourceId();
        if (neededResources.computeIfAbsent(kind, ignored -> new HashSet<>()).add(id)) {
            pendingResources.addLast(new ResourceLookup(kind, id));
        }
    }

    private void visitProducer(RecipeNode node) {
        if (node.output().kind() == resource.kind() && node.output().resourceId().equals(resource.id())
                && (dynamicRoot == null || !node.recipeId().equals(targetId))) {
            var first = visitedRecipes.putIfAbsent(node.recipeId(), node);
            if (first != null && (first.equals(node) || !additionalVariants.add(new VariantKey(node)))) return;
            // 每个候选仍独立采集上下文、保留 ID。上一组依赖已遍历完，单选端口的资源序列相同即可复用。
            var next = inputsFor(node);
            if (!sameDependencies(previousInputs, next)) inputs = next.iterator();
            previousInputs = next;
        }
    }

    private static boolean sameDependencies(List<IngredientRef> left, List<IngredientRef> right) {
        if (left == right) return true;
        // 每次分片的比较有上限；多选项和超宽配方仍逐项推进。
        if (left.size() != right.size() || left.size() > 128) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.recursive() != b.recursive() || a.alternatives().size() != 1 || b.alternatives().size() != 1
                    || !a.alternatives().get(0).equals(b.alternatives().get(0))) return false;
        }
        return true;
    }

    private void assembleNext() {
        if (recipeOutputs.hasNext()) {
            selectedOutputs.add(recipeOutputs.next());
        } else if (recipeIds.hasNext()) {
            var id = recipeIds.next();
            if (dynamicRoot != null && id.equals(targetId)) return;
            var canonical = graph.recipesById().get(id);
            if (canonical != null) selectedById.put(id, replaceInputs(canonical));
            if (published != null) {
                if (canonical != null) selectedOutputs.add(canonical.output());
                var additional = published.additionalOutputs(id);
                if (!additional.isEmpty()) recipeOutputs = additional.iterator();
            } else if (buildLocalIndex) {
                if (canonical != null) selectedOutputs.add(canonical.output());
                recipeOutputs = localOutputs.getOrDefault(id, Set.of()).iterator();
            } else {
                recipeOutputs = PlanningLookupCache.recipeOutputs(graph, id).iterator();
            }
        } else if (outputs == null) {
            outputs = selectedOutputs.iterator();
        } else if (outputNodes.hasNext()) {
            var node = outputNodes.next();
            if (frozenBuckets != null) {
                var selected = replaceInputs(node);
                addOutput(output, selected);
                selectedById.putIfAbsent(node.recipeId(), selected);
            } else if (visitedRecipes.containsKey(node.recipeId())
                    && (dynamicRoot == null || !targetId.equals(node.recipeId()))) {
                var selected = replaceInputs(node);
                addOutput(output, selected);
                selectedById.putIfAbsent(node.recipeId(), selected);
            }
        } else if (outputs.hasNext()) {
            output = outputs.next();
            outputNodes = graph.recipesByOutput().getOrDefault(output, List.of()).iterator();
        } else if (frozenBuckets == null) {
            if (dynamicRoot != null) {
                var root = replaceInputs(dynamicRoot);
                addOutput(root.output(), root);
                selectedById.put(targetId, root);
            }
            frozenBuckets = captured.entrySet().iterator();
        } else if (frozenBuckets.hasNext()) {
            var entry = frozenBuckets.next();
            output = entry.getKey();
            outputNodes = entry.getValue().iterator();
        } else {
            result = new ImmutableRecipeGraph(projected, selectedById, coProducts,
                    dynamicRoot != null || graph.requestLocal() || !captured.isEmpty(),
                    dynamicRoot == null ? graph.frozenVariants() : variants);
            checkpoint.run();
        }
    }

    private void addOutput(MaterialRef bucket, RecipeNode node) {
        projected.computeIfAbsent(bucket, ignored -> new ArrayList<>()).add(node);
        if (node.guaranteedOutputs().size() < 2) return;
        for (var side : node.guaranteedOutputs().keySet()) {
            if (!side.equals(node.output())) {
                coProducts.computeIfAbsent(side.itemId(), ignored -> new LinkedHashSet<>()).add(side);
            }
        }
    }

    private List<IngredientRef> inputsFor(RecipeNode recipe) {
        if (captureInputs == null) return recipe.inputs();
        var key = new ContextInputKey(recipe);
        var existing = replacements.get(key);
        if (existing != null) return existing;
        var result = captureInputs.apply(recipe);
        if (result == null || result.equals(recipe.inputs())) return recipe.inputs();
        result = List.copyOf(result);
        replacements.put(key, result);
        return result;
    }

    private RecipeNode replaceInputs(RecipeNode recipe) {
        if (replacements.isEmpty()) return recipe;
        var inputs = replacements.get(new ContextInputKey(recipe));
        return inputs == null ? recipe : recipe.withOutputAndInputs(recipe.output(), inputs);
    }
}
