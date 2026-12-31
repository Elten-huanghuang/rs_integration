package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.ResourceKind;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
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
    /** 已冻结的消费边在访问普通、动态生产者之前独立判断。 */
    @FunctionalInterface
    public interface BoundaryResolver {
        @Nullable PatternBoundary resolve(RecipeNode consumer, int port, IngredientRef input);

        /** 每次同步采集片段首尾复验网络；切片之间不得复用未经复验的授权。 */
        default void beginSlice() {}
        default void endSlice() {}
    }

    private record ResourceLookup(ResourceKind kind, ResourceLocation id,
                                  @Nullable MaterialRef target, @Nullable NbtMatchMode mode) {
        ResourceLookup(ResourceKind kind, ResourceLocation id) {
            this(kind, id, null, null);
        }
    }
    private record ContextInputKey(ResourceLocation recipeId, String machine, List<IngredientRef> inputs) {
        ContextInputKey(RecipeNode recipe) {
            this(recipe.recipeId(), recipe.modTypeId(), recipe.inputs());
        }
    }

    /** 只按配方 ID 分桶，避免每个候选都对完整 RecipeNode 做深哈希。 */
    private record VariantKey(RecipeNode node, boolean precise) {
        @Override
        public int hashCode() {
            return precise ? 31 * node.recipeId().hashCode() + node.output().hashCode() : node.recipeId().hashCode();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof VariantKey key && precise == key.precise
                    && sameVariant(node, key.node, precise);
        }
    }

    private static boolean sameVariant(RecipeNode left, RecipeNode right, boolean precise) {
        if (left == right) return true;
        if (!left.equals(right)) return false;
        if (precise) {
            for (int i = 0; i < left.inputs().size(); i++) {
                if (left.inputs().get(i).rawTagIdentity() != right.inputs().get(i).rawTagIdentity()) return false;
            }
        }
        return true;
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
    @Nullable private final BoundaryResolver boundaryResolver;
    private final boolean boundaryAware;
    private final Set<ResourceLookup> ordinaryLookups;
    private final Map<ResourceLocation, List<RecipeNode>> dynamicLookups;
    private final Map<VariantKey, List<IngredientRef>> boundaryInputs;
    private final Map<VariantKey, List<IngredientRef>> boundaryContextInputs;
    private boolean cutBoundary;
    private RecipeNode consumer;
    private List<IngredientRef> currentInputs = List.of();
    private int inputPort;
    private int alternativePort;

    private final Map<ResourceLocation, List<RecipeNode>> localProducers = new HashMap<>();
    private final Map<ResourceLocation, Set<MaterialRef>> localOutputs = new HashMap<>();
    private Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> indexBuckets;
    private boolean localIndexStarted;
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
    private boolean failed;

    RecipeDependencyCapture(ImmutableRecipeGraph graph, ResourceLocation targetId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs, @Nullable RecipeNode dynamicRoot,
            List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers, boolean sliced) {
        this(graph, targetId, captureInputs, dynamicRoot, variants, checkpoint, captureProducers, sliced, null);
    }

    RecipeDependencyCapture(ImmutableRecipeGraph graph, ResourceLocation targetId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs, @Nullable RecipeNode dynamicRoot,
            List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers, boolean sliced,
            @Nullable BoundaryResolver boundaryResolver) {
        this.graph = graph;
        this.boundaryResolver = boundaryResolver;
        this.boundaryAware = boundaryResolver != null || graph.hasPatternBoundaries();
        this.ordinaryLookups = boundaryAware ? new HashSet<>() : Set.of();
        this.dynamicLookups = boundaryAware ? new HashMap<>() : Map.of();
        this.boundaryInputs = boundaryAware ? new HashMap<>() : Map.of();
        this.boundaryContextInputs = boundaryAware && captureInputs != null ? new HashMap<>() : Map.of();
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
            // 已发布索引可直接使用。边界动态根若全部交出，不先构建无用临时生产者索引。
            if (buildLocalIndex && (!boundaryAware || dynamicRoot == null)) startLocalIndex();
            visitedRecipes.put(targetId, target);
        }
    }

    public boolean advance(BooleanSupplier hasBudget) {
        if (failed) throw new IllegalStateException("请求依赖图采集已失效");
        if (boundaryResolver == null) return advanceSlice(hasBudget);
        try {
            boundaryResolver.beginSlice();
        } catch (RuntimeException | Error failure) {
            failed = true;
            result = null;
            throw failure;
        }
        Throwable primary = null;
        try {
            return advanceSlice(hasBudget);
        } catch (RuntimeException | Error failure) {
            failed = true;
            result = null;
            primary = failure;
            throw failure;
        } finally {
            try {
                boundaryResolver.endSlice();
            } catch (RuntimeException | Error failure) {
                // 即使本片已完成图也不得在复验失败后返回或继续采集。
                failed = true;
                result = null;
                if (primary == null) throw failure;
                if (primary != failure) primary.addSuppressed(failure);
            }
        }
    }

    private boolean advanceSlice(BooleanSupplier hasBudget) {
        while (result == null && hasBudget.getAsBoolean()) {
            checkpoint.run();
            if (indexBuckets != null) indexNext();
            else if (recipeIds == null) traverseNext();
            else assembleNext();
        }
        return result != null;
    }

    public ImmutableRecipeGraph result() {
        if (failed || result == null) throw new IllegalStateException("请求依赖图尚未有效采集完成");
        return result;
    }

    private void startLocalIndex() {
        localIndexStarted = true;
        indexBuckets = graph.recipesByOutput().entrySet().iterator();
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
            selectInputs(target);
            seeded = true;
        } else if (alternatives.hasNext()) {
            var alternative = alternatives.next();
            enqueue(alternative, currentInputs.get(inputPort - 1).modeAt(alternativePort++));
        } else if (inputs.hasNext()) {
            var input = inputs.next();
            int port = inputPort++;
            var boundary = input.patternBoundary();
            if (boundary == null && input.recursive() && boundaryResolver != null) {
                boundary = boundaryResolver.resolve(consumer, port, input);
            }
            if (boundary != null) {
                cutBoundary = true;
                if (input.patternBoundary() == null) {
                    boundaryInputs.computeIfAbsent(new VariantKey(consumer, true), ignored -> new ArrayList<>(currentInputs))
                            .set(port, input.withPatternBoundary(boundary));
                }
                return;
            }
            if (input.recursive()) {
                var options = input.alternatives();
                if (options.size() == 1) enqueue(options.get(0), input.modeAt(0));
                else {
                    alternatives = options.iterator();
                    alternativePort = 0;
                }
            }
        } else if (nextVariant < variants.size()) {
            var variant = variants.get(nextVariant++);
            if (boundaryAware) selectInputs(variant);
            else {
                currentInputs = variant.inputs();
                inputPort = 0;
                inputs = currentInputs.iterator();
            }
        } else if (producers.hasNext()) {
            visitProducer(producers.next());
        } else if (frozen.hasNext()) {
            var node = frozen.next();
            if (node.recipeId().equals(targetId) || graph.recipesById().containsKey(node.recipeId())) return;
            if (boundaryAware && !matchesLookup(node)) return;
            if (boundaryAware && visited(node)) return;
            captured.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
            visitProducer(node);
        } else if (!pendingResources.isEmpty()) {
            if (buildLocalIndex && !localIndexStarted) {
                startLocalIndex();
                return;
            }
            resource = pendingResources.removeFirst();
            var id = resource.id();
            var indexed = published != null ? published.producers(id) : buildLocalIndex
                    ? localProducers.getOrDefault(id, List.of()) : PlanningLookupCache.producers(graph, id, checkpoint);
            producers = indexed.iterator();
            frozen = captureProducers == null || resource.kind() != ResourceKind.ITEM ? Collections.emptyIterator()
                    : boundaryAware ? dynamicLookups.computeIfAbsent(id,
                            itemId -> List.copyOf(captureProducers.apply(itemId))).iterator()
                    : captureProducers.apply(id).iterator();
        } else if (!cutBoundary && dynamicRoot == null && captured.isEmpty()
                && (captureProducers != null && (!boundaryAware || noContextChange())
                || boundaryResolver != null && !graph.hasPatternBoundaries() && noContextChange()
                || visitedRecipes.size() == graph.recipesById().size() && noContextChange())) {
            // 包括没有动态生产者回调的全未命中请求：返回已发布普通图，由调用方复用原依赖缓存。
            result = graph;
        } else {
            recipeIds = visitedRecipes.keySet().iterator();
        }
    }

    private boolean noContextChange() {
        return replacements.isEmpty() && boundaryContextInputs.isEmpty();
    }

    private void selectInputs(RecipeNode owner) {
        consumer = owner;
        currentInputs = inputsFor(owner);
        inputPort = 0;
        inputs = currentInputs.iterator();
    }

    private void enqueue(MaterialRef material, NbtMatchMode mode) {
        var kind = material.kind();
        var id = material.resourceId();
        if (boundaryAware) {
            var lookup = mode == NbtMatchMode.ANY ? new ResourceLookup(kind, id)
                    : new ResourceLookup(kind, id, material, mode);
            if (ordinaryLookups.add(lookup)) pendingResources.addLast(lookup);
        } else if (neededResources.computeIfAbsent(kind, ignored -> new HashSet<>()).add(id)) {
            pendingResources.addLast(new ResourceLookup(kind, id));
        }
    }

    private boolean matchesLookup(RecipeNode node) {
        var out = node.output();
        if (out.kind() != resource.kind() || !out.resourceId().equals(resource.id())) return false;
        if (resource.target() == null) return true;
        // 不确定产物仍交原有冻结器；已经委托的确定 NBT 变体不会因同 ID 重新展开。
        return RecipeMaterialProjection.matchesAlternative(out, resource.target(), resource.mode())
                || out.runtimeNbt() || out.constrainedNbt() || node.outputNbtCopy() != null;
    }

    private void visitProducer(RecipeNode node) {
        if (matchesLookup(node)
                && (dynamicRoot == null || !node.recipeId().equals(targetId))) {
            var first = visitedRecipes.putIfAbsent(node.recipeId(), node);
            if (first != null && (sameVariant(first, node, boundaryAware) || !additionalVariants.add(new VariantKey(node, boundaryAware)))) return;
            // 每个候选仍独立采集上下文、保留 ID。上一组依赖已遍历完，单选端口的资源序列相同即可复用。
            if (boundaryAware) {
                // 相同材料序列不代表消费约束相同。每个已去重的配方变体独立判断。
                selectInputs(node);
            } else {
                var next = inputsFor(node);
                if (!sameDependencies(previousInputs, next)) {
                    currentInputs = next;
                    inputPort = 0;
                    inputs = next.iterator();
                }
                previousInputs = next;
            }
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
            if (boundaryAware && canonical != null && !visited(canonical)) canonical = visitedRecipes.get(id);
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
            } else if ((boundaryAware ? visited(node) : visitedRecipes.containsKey(node.recipeId()))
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
            var frozenVariants = dynamicRoot == null ? graph.frozenVariants() : variants;
            if (boundaryAware && dynamicRoot != null) {
                frozenVariants = frozenVariants.stream().map(this::replaceInputs).toList();
            }
            result = new ImmutableRecipeGraph(projected, selectedById, coProducts,
                    cutBoundary || !boundaryContextInputs.isEmpty() || dynamicRoot != null || graph.requestLocal() || !captured.isEmpty(), frozenVariants);
            checkpoint.run();
        }
    }

    private boolean visited(RecipeNode node) {
        var first = visitedRecipes.get(node.recipeId());
        return first != null && (sameVariant(first, node, boundaryAware) || additionalVariants.contains(new VariantKey(node, boundaryAware)));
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
        if (boundaryAware) return contextualPatternInputs(recipe);
        var key = new ContextInputKey(recipe);
        var existing = replacements.get(key);
        if (existing != null) return existing;
        var result = captureInputs.apply(recipe);
        if (result == null || result.equals(recipe.inputs())) return recipe.inputs();
        result = List.copyOf(result);
        replacements.put(key, result);
        return result;
    }

    private List<IngredientRef> contextualPatternInputs(RecipeNode recipe) {
        var key = new VariantKey(recipe, true);
        var existing = boundaryContextInputs.get(key);
        if (existing != null) return existing;
        var previous = recipe.inputs();
        var next = captureInputs.apply(recipe);
        if (next == null) return previous;
        // 普通配料判等刻意合并无标签/空标签。在原生边界采集不能据此复用上下文。
        if (previous.equals(next) && sameRawIdentity(previous, next)) return previous;
        boolean hadBoundary = previous.stream().anyMatch(input -> input.patternBoundary() != null);
        if (hadBoundary) {
            // 已装在机器上的末尾催化剂可以省去。其余端口须原位保留，不能转移或丢弃委托证据。
            if (previous.size() != next.size() && !onlyInstalledCatalystsRemoved(previous, next)) {
                throw new IllegalArgumentException("样板委托消费端布局已改变，需重新规划");
            }
            var preserved = new ArrayList<>(next);
            for (int i = 0; i < next.size(); i++) {
                var before = previous.get(i);
                var after = next.get(i);
                if (before.patternBoundary() == null) continue;
                boolean same = before.rawTagIdentity() == after.rawTagIdentity()
                        && before.withCount(after.count()).equals(after.withPatternBoundary(before.patternBoundary()));
                // 只有本端口真实契约改变或上下文擅自替换边界才使结论未决。
                // 未改变的未知边仍可保有精确目标与原失败理由；兄弟端口锁定不应擦除它。
                var projectedBoundary = after.patternBoundary();
                if (!same || projectedBoundary != null && !projectedBoundary.equals(before.patternBoundary())) {
                    preserved.set(i, after.withPatternBoundary(new PatternBoundary(null, true)));
                } else {
                    preserved.set(i, after.withPatternBoundary(before.patternBoundary()));
                }
            }
            next = preserved;
        }
        var frozen = List.copyOf(next);
        boundaryContextInputs.put(key, frozen);
        return frozen;
    }

    private static boolean onlyInstalledCatalystsRemoved(List<IngredientRef> previous, List<IngredientRef> next) {
        if (next.isEmpty() || next.size() >= previous.size()) return false;
        for (int i = next.size(); i < previous.size(); i++) {
            var omitted = previous.get(i);
            if (omitted.role() != DemandRole.CATALYST || omitted.patternBoundary() != null
                    || omitted.transition() != null) return false;
        }
        for (int i = 0; i < next.size(); i++) {
            var before = previous.get(i);
            var after = next.get(i);
            if (before.rawTagIdentity() != after.rawTagIdentity()
                    || !before.equals(after.withPatternBoundary(before.patternBoundary()))) return false;
        }
        return true;
    }

    private static boolean sameRawIdentity(List<IngredientRef> a, List<IngredientRef> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).rawTagIdentity() != b.get(i).rawTagIdentity()) return false;
        }
        return true;
    }

    private RecipeNode replaceInputs(RecipeNode recipe) {
        if (boundaryAware) {
            if (!boundaryInputs.isEmpty()) {
                var decorated = boundaryInputs.get(new VariantKey(recipe, true));
                if (decorated != null) return recipe.withOutputAndInputs(recipe.output(), decorated);
            }
            if (!boundaryContextInputs.isEmpty()) {
                var contextual = boundaryContextInputs.get(new VariantKey(recipe, true));
                if (contextual != null) return recipe.withOutputAndInputs(recipe.output(), contextual);
            }
        }
        if (replacements.isEmpty()) return recipe;
        var inputs = replacements.get(new ContextInputKey(recipe));
        return inputs == null ? recipe : recipe.withOutputAndInputs(recipe.output(), inputs);
    }
}
