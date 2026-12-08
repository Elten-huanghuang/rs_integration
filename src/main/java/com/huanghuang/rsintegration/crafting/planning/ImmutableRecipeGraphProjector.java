package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.google.gson.JsonElement;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.RecipeIndexDiagnostics;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.magic.MagicResourceCost;
import com.huanghuang.rsintegration.util.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.ResourceKind;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import java.util.ArrayDeque;
import java.util.function.Supplier;
import java.util.function.Function;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.CompoundIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.util.EnumSet;
import java.util.IdentityHashMap;

/** 纯图与同代配方索引一起发布。 */
public final class ImmutableRecipeGraphProjector {
    private static volatile CachedProjection cachedProjection;
    private static volatile CompiledIndexes compiledIndexes;

    private ImmutableRecipeGraphProjector() {}

    public static boolean isReady(Level level) {
        CachedProjection ready = cachedProjection;
        return ready != null && ready.matches(
                level.getRecipeManager(), CraftPlanningRevision.current());
    }

    public static ImmutableRecipeGraph capture(Level level) {
        PlanningThreadContext.requireServerThread("recipe graph projection");
        CachedProjection ready = cachedProjection;
        if (ready != null && ready.matches(
                level.getRecipeManager(), CraftPlanningRevision.current())) {
            PerformanceMonitor.recordRecipeGraphProjection(true, 0L);
            return ready.graph();
        }

        // 只读取已发布快照；目录未就绪时，由请求队列等待或返回可重试状态。
        throw new RecipeGraphUnavailableException(
                "Recipe catalog is still loading; planning requests should wait for RecipeIndex.isReady()");
    }

    public static final class RecipeGraphUnavailableException extends IllegalStateException {
        public RecipeGraphUnavailableException(String message) {
            super(message);
        }
    }

    /** 发布与配方索引在同一趟采集构建的图。 */
    public static synchronized void publishCompiled(RecipeManager source, long revision,
                                                     ImmutableRecipeGraph graph,
                                                     long buildNanos) {
        publishPrepared(source, revision, prepareCompiled(graph), buildNanos);
    }

    /** 只整理不可变配方值；不会读取世界、注册表或第三方配方。 */
    public static PreparedProjection prepareCompiled(ImmutableRecipeGraph graph) {
        return new PreparedProjection(graph, CompiledIndexes.build(graph),
                PlanningLookupCache.prepareSharedNbtCache(graph));
    }

    public static synchronized void publishPrepared(RecipeManager source, long revision,
                                                      PreparedProjection prepared,
                                                      long buildNanos) {
        compiledIndexes = prepared.indexes;
        PlanningLookupCache.publishSharedNbtCache(prepared.nbtCache);
        cachedProjection = new CachedProjection(source, revision, prepared.graph);
        PerformanceMonitor.recordRecipeGraphProjection(false, buildNanos);
    }

    public static final class PreparedProjection {
        private final ImmutableRecipeGraph graph;
        private final CompiledIndexes indexes;
        private final PlanningLookupCache.SharedNbtCache nbtCache;

        private PreparedProjection(ImmutableRecipeGraph graph, CompiledIndexes indexes,
                                   PlanningLookupCache.SharedNbtCache nbtCache) {
            this.graph = graph;
            this.indexes = indexes;
            this.nbtCache = nbtCache;
        }
    }

    /** 返回代际产出者索引；未编译的测试图返回 null。 */
    @Nullable
    static RecipeProducerIndex publishedProducerIndex(ImmutableRecipeGraph graph) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes found = indexes == null ? null : indexes.forGraph(graph);
        return found == null ? null : found.producers();
    }

    @Nullable
    static List<RecipeNode> publishedProducers(ImmutableRecipeGraph graph,
                                               ResourceLocation itemId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null
                : graphIndexes.producers().producers(itemId);
    }

    @Nullable
    static List<MaterialRef> publishedRecipeOutputs(ImmutableRecipeGraph graph,
                                                    ResourceLocation recipeId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null : graphIndexes.producers().outputs(graph, recipeId);
    }

    /** 返回代际产物变体索引；未编译的测试图返回 null。 */
    @Nullable
    static List<MaterialRef> publishedOutputVariants(ImmutableRecipeGraph graph,
                                                     ResourceLocation itemId) {
        CompiledIndexes indexes = compiledIndexes;
        GraphIndexes graphIndexes = indexes == null ? null : indexes.forGraph(graph);
        return graphIndexes == null ? null
                : graphIndexes.outputs().getOrDefault(itemId, List.of());
    }

    /** 直接采集普通工作台配方，不走通用反射解析。 */
    @Nullable
    public static RecipeNode projectCraftingRecipe(CraftingRecipe recipe, ItemStack output) {
        return projectCraftingRecipe(recipe, output,
                RecipeIngredients.extractCraftingIngredientSpecs(recipe));
    }

    @Nullable
    public static RecipeNode projectCraftingRecipe(CraftingRecipe recipe, ItemStack output,
                                                    List<IngredientSpec> specs) {
        return projectRecipe(recipe, output, specs, "generic",
                new ResourceLocation("minecraft", "crafting"));
    }

    @Nullable
    public static RecipeNode projectRecipe(ResourceLocation recipeId, ItemStack output,
                                           List<IngredientSpec> specs, String modTypeId,
                                           ResourceLocation recipeTypeId) {
        return projectRecipe(recipeId, output, specs, modTypeId, recipeTypeId, true);
    }

    @Nullable
    public static RecipeNode projectRecipe(ResourceLocation recipeId, ItemStack output,
                                           List<IngredientSpec> specs, String modTypeId,
                                           ResourceLocation recipeTypeId,
                                           boolean includeOutputNbt) {
        return projectRecipe(recipeId, output, specs, modTypeId, recipeTypeId,
                includeOutputNbt, List.of(), null);
    }

    public static RecipeNode projectRecipe(Recipe<?> recipe, ItemStack output,
                                           List<IngredientSpec> specs, String modTypeId,
                                           ResourceLocation recipeTypeId) {
        return projectRecipe(recipe, output, specs, modTypeId, recipeTypeId, true);
    }

    public static RecipeNode projectRecipe(Recipe<?> recipe, ItemStack output,
                                           List<IngredientSpec> specs, String modTypeId,
                                           ResourceLocation recipeTypeId,
                                           boolean includeOutputNbt) {
        return projectRecipe(recipe.getId(), output, specs, modTypeId, recipeTypeId,
                includeOutputNbt, MagicResourceCostCatalog.costsFor(recipe),
                recipe instanceof CraftingRecipe crafting ? crafting : null);
    }

    private static RecipeNode projectRecipe(ResourceLocation recipeId, ItemStack output,
                                            List<IngredientSpec> specs, String modTypeId,
                                            ResourceLocation recipeTypeId,
                                            boolean includeOutputNbt,
                                            List<MagicResourceCost> magicCosts, @Nullable CraftingRecipe crafting) {
        if (output.isEmpty() || crafting != null && KubeJsCraftingSemantics.hasUnfrozenResult(crafting)) return null;
        List<IngredientRef> inputs = new ArrayList<>();
        for (int slot = 0; slot < specs.size(); slot++) {
            IngredientSpec spec = specs.get(slot);
            if (spec.isEmpty()) continue;
            IngredientRef input = crafting == null ? projectIngredient(spec)
                    : CraftingInputTransitions.project(crafting, slot, spec);
            if (input == null) {
                RecipeIndexDiagnostics.unprojectedInput(recipeId, slot, spec.ingredient().getClass());
                return null;
            }
            inputs.add(input);
        }
        MaterialRef outputRef = includeOutputNbt ? material(output, output.hasTag())
                : new MaterialRef(BuiltInRegistries.ITEM.getKey(output.getItem()), "", true);
        outputRef = RecipeOutputNbtSpecializer.freezeOutput(modTypeId, outputRef, output, specs);
        if (outputRef == null) return null;
        if (outputRef.runtimeNbt() && "smithing".equals(modTypeId)
                && inputs.size() == 3 && templateProducesOutput(inputs.get(0), outputRef)) {
            ResourceLocation outputItemId = outputRef.itemId();
            outputRef = inputs.get(0).alternatives().stream()
                    .filter(material -> material.itemId().equals(outputItemId))
                    .findFirst()
                    .orElse(outputRef);
        }
        return new RecipeNode(recipeId, outputRef, Math.max(1, output.getCount()),
                inputs, modTypeId, recipeTypeId, magicCosts);
    }

    private static boolean templateProducesOutput(IngredientRef template, MaterialRef output) {
        return output.isItem() && template.alternatives().stream()
                .anyMatch(material -> material.itemId().equals(output.itemId()));
    }

    /** 根据当前机器状态替换指定配方的单次输入，不修改已发布的全局配方图。 */
    public static ImmutableRecipeGraph withRecipeInputs(
            ImmutableRecipeGraph graph, Map<ResourceLocation, List<IngredientRef>> replacements) {
        if (replacements.isEmpty()) return graph;
        Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<MaterialRef, List<RecipeNode>> entry : graph.recipesByOutput().entrySet()) {
            List<RecipeNode> recipes = new ArrayList<>(entry.getValue().size());
            for (RecipeNode recipe : entry.getValue()) {
                List<IngredientRef> inputs = replacements.get(recipe.recipeId());
                if (inputs != null && !inputs.equals(recipe.inputs())) {
                    recipes.add(recipe.withOutputAndInputs(recipe.output(), inputs));
                    changed = true;
                } else {
                    recipes.add(recipe);
                }
            }
            projected.put(entry.getKey(), recipes);
        }
        return changed ? new ImmutableRecipeGraph(projected) : graph;
    }

    public static synchronized void clearCache() {
        cachedProjection = null;
        compiledIndexes = null;
        PlanningLookupCache.clearSharedNbtCache();
    }

    private record CompiledIndexes(ImmutableRecipeGraph graph, GraphIndexes root,
                                   DependencyGraphCache dependencies) {
        private static CompiledIndexes build(ImmutableRecipeGraph graph) {
            GraphIndexes root = GraphIndexes.build(graph);
            return new CompiledIndexes(graph, root, new DependencyGraphCache(graph, root));
        }

        private GraphIndexes forGraph(ImmutableRecipeGraph candidate) {
            return candidate == graph ? root : dependencies.indexesFor(candidate);
        }
    }

    private record GraphIndexes(RecipeProducerIndex producers,
                                Map<ResourceLocation, List<MaterialRef>> outputs) {
        private static GraphIndexes build(ImmutableRecipeGraph graph) {
            Map<ResourceLocation, List<MaterialRef>> outputs = new HashMap<>();
            for (MaterialRef output : graph.recipesByOutput().keySet()) {
                outputs.computeIfAbsent(output.itemId(), ignored -> new ArrayList<>()).add(output);
            }
            outputs.replaceAll((ignored, variants) -> List.copyOf(variants));
            return new GraphIndexes(RecipeProducerIndex.build(graph), Map.copyOf(outputs));
        }
    }

    /** 当代的有界缓存，只保存不可变图及其索引。 */
    private static final class DependencyGraphCache {
        private static final int MAX_ENTRIES = 32;

        private final ImmutableRecipeGraph rootGraph;
        private final GraphIndexes rootIndexes;
        private final LinkedHashMap<ResourceLocation, DependencyEntry> entries =
                new LinkedHashMap<>(16, 0.75f, true);
        private volatile Map<ImmutableRecipeGraph, GraphIndexes> indexesByGraph =
                new IdentityHashMap<>();

        private DependencyGraphCache(ImmutableRecipeGraph rootGraph, GraphIndexes rootIndexes) {
            this.rootGraph = rootGraph;
            this.rootIndexes = rootIndexes;
        }

        private ImmutableRecipeGraph getOrBuild(
                ResourceLocation recipeId,
                Supplier<ImmutableRecipeGraph> builder) {
            synchronized (this) {
                DependencyEntry cached = entries.get(recipeId);
                if (cached != null) return cached.graph();
            }

            ImmutableRecipeGraph graph = builder.get();
            GraphIndexes indexes = graph == rootGraph ? rootIndexes : GraphIndexes.build(graph);
            synchronized (this) {
                DependencyEntry concurrent = entries.get(recipeId);
                if (concurrent != null) return concurrent.graph();
                entries.put(recipeId, new DependencyEntry(graph, indexes));
                if (entries.size() > MAX_ENTRIES) {
                    var eldest = entries.entrySet().iterator();
                    eldest.next();
                    eldest.remove();
                }
                IdentityHashMap<ImmutableRecipeGraph, GraphIndexes> snapshot =
                        new IdentityHashMap<>();
                for (DependencyEntry entry : entries.values()) {
                    snapshot.put(entry.graph(), entry.indexes());
                }
                indexesByGraph = snapshot;
                return graph;
            }
        }

        private GraphIndexes indexesFor(ImmutableRecipeGraph graph) {
            return indexesByGraph.get(graph);
        }
    }

    private record DependencyEntry(ImmutableRecipeGraph graph, GraphIndexes indexes) {}

    private record ResourceLookup(ResourceKind kind, ResourceLocation id) {
        private static ResourceLookup of(MaterialRef material) {
            return new ResourceLookup(
                    material.kind(), material.resourceId());
        }
    }

    public static Map<MaterialRef, Long> projectAvailability(
            Map<StackKey, ? extends Number> available) {
        Map<MaterialRef, Long> projected = new HashMap<>();
        for (Map.Entry<StackKey, ? extends Number> entry : available.entrySet()) {
            long count = entry.getValue() == null ? 0L : entry.getValue().longValue();
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(entry.getKey().item());
            if (itemId == null || count <= 0L) continue;
            String nbt = entry.getKey().tag() == null ? "" : entry.getKey().tag();
            MaterialRef material = entry.getKey().item() instanceof FluidTokenItem
                    ? material(entry.getKey().toStack(), true) : new MaterialRef(itemId, nbt);
            projected.merge(material, count, ImmutableRecipeGraphProjector::saturatedAdd);
        }
        return Map.copyOf(projected);
    }

    /** 复制已按资源类型区分的不可变库存快照。 */
    public static Map<MaterialRef, Long> copyAvailability(
            Map<MaterialRef, ? extends Number> available
    ) {
        Map<MaterialRef, Long> projected = new HashMap<>(available.size());
        available.forEach((material, amount) -> {
            if (material == null || amount == null) return;
            long count = Math.max(0L, amount.longValue());
            if (count > 0L) {
                projected.merge(material, count,
                        ImmutableRecipeGraphProjector::saturatedAdd);
            }
        });
        return Map.copyOf(projected);
    }

    private static long saturatedAdd(long left, long right) {
        return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right;
    }

    /** 按快照中的实际物品与 NBT 绑定谓词；同一库存不能既按精确变体、又按无标签别名计数。 */
    public static ImmutableRecipeGraph bindAvailability(
            ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> supplied) {
        return PlanningLookupCache.run(() -> PlanningLookupCache.reusePreparation(
                PlanningLookupCache.PreparationStage.INVENTORY, graph, supplied,
                () -> bindAvailabilityInScope(graph, supplied)));
    }

    /** 只保留目标可能用到的上游产出者，避免按整个整合包准备请求。 */
    public static ImmutableRecipeGraph restrictToDependencies(ImmutableRecipeGraph graph,
                                                              ResourceLocation targetRecipeId) {
        PlanningThreadContext.throwIfCancelled();
        CompiledIndexes indexes = compiledIndexes;
        if (indexes != null && indexes.graph() == graph) {
            return indexes.dependencies().getOrBuild(targetRecipeId,
                    () -> PlanningLookupCache.run(() -> restrictToDependenciesUncached(graph, targetRecipeId)));
        }
        return PlanningLookupCache.run(() -> restrictToDependenciesUncached(graph, targetRecipeId));
    }

    private static ImmutableRecipeGraph restrictToDependenciesUncached(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId) {
        return restrictToDependenciesUncached(graph, targetRecipeId, null);
    }

    /**
     * 在主线程按需采集当前输入，再沿这些输入寻找生产者。新增的催化剂及其依赖
     * 必须从完整目录查找，不能在已经裁剪过的图上只替换输入。
     * 回调仅接收相关配方，每个配方调用一次；结果不会进入共享目录缓存。
     */
    public static ImmutableRecipeGraph captureContextualDependencies(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            Function<RecipeNode, List<IngredientRef>> captureInputs) {
        PlanningThreadContext.requireServerThread("contextual recipe dependencies");
        return PlanningLookupCache.run(() -> restrictToDependenciesUncached(
                graph, targetRecipeId, captureInputs));
    }

    /** 冻结候选仅用于确定采集范围，具体可达状态由后台展开。 */
    public static ImmutableRecipeGraph captureDynamicTarget(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants) {
        return captureDynamicTarget(graph, root, variants, new DynamicTargetRecipeProvider.CaptureBudget());
    }

    public static ImmutableRecipeGraph captureDynamicTarget(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget) {
        return captureDynamicTarget(graph, root, variants, budget, null);
    }

    public static ImmutableRecipeGraph captureDynamicTarget(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        PlanningThreadContext.requireMainThread("动态目标投影");
        return PlanningLookupCache.run(() -> restrictToDependencies(
                graph, root.recipeId(), null, root, variants, budget::checkpointTraversal, captureProducers));
    }

    /** 只在遍历请求所需的材料时询问主线程目录；冻结节点可以继续引入自己的前驱。 */
    public static ImmutableRecipeGraph captureRequestDependencies(
            ImmutableRecipeGraph graph, ResourceLocation rootId,
            Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        PlanningThreadContext.requireMainThread("库存相关配方投影");
        return PlanningLookupCache.run(() -> restrictToDependencies(graph, rootId, null, null,
                List.of(), PlanningThreadContext::throwIfCancelled, captureProducers));
    }

    private static ImmutableRecipeGraph restrictToDependenciesUncached(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs) {
        return restrictToDependencies(graph, targetRecipeId, captureInputs, null, List.of(),
                PlanningThreadContext::throwIfCancelled, null);
    }

    private static ImmutableRecipeGraph restrictToDependencies(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs,
            @Nullable RecipeNode dynamicRoot, List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        RecipeNode target = dynamicRoot == null ? graph.recipesById().get(targetRecipeId) : dynamicRoot;
        if (target == null) return graph;

        Map<ContextInputKey, List<IngredientRef>> replacements = new HashMap<>();
        Set<ResourceLookup> neededResources = new LinkedHashSet<>();
        Set<ResourceLocation> visitedRecipes = new LinkedHashSet<>();
        Set<RecipeNode> visitedVariants = new LinkedHashSet<>();
        Map<MaterialRef, List<RecipeNode>> captured = new LinkedHashMap<>();
        ArrayDeque<ResourceLookup> pendingResources = new ArrayDeque<>();
        visitedRecipes.add(target.recipeId());
        visitedVariants.add(target);
        List<IngredientRef> targetInputs = new ArrayList<>(captureInputs(target, captureInputs, replacements));
        for (RecipeNode variant : variants) targetInputs.addAll(variant.inputs());
        for (IngredientRef input : targetInputs) {
            if (!input.recursive()) continue;
            for (MaterialRef alternative : input.alternatives()) {
                if (dynamicRoot != null) checkpoint.run();
                ResourceLookup key = ResourceLookup.of(alternative);
                if (neededResources.add(key)) pendingResources.addLast(key);
            }
        }

        while (!pendingResources.isEmpty()) {
            checkpoint.run();
            ResourceLookup resource = pendingResources.removeFirst();
            List<RecipeNode> producers = PlanningLookupCache.producers(graph, resource.id(), checkpoint);
            if (captureProducers != null && resource.kind() == ResourceKind.ITEM) {
                var frozen = captureProducers.apply(resource.id()).stream()
                        .filter(node -> !node.recipeId().equals(targetRecipeId)
                                && !graph.recipesById().containsKey(node.recipeId())).toList();
                if (!frozen.isEmpty()) {
                    List<RecipeNode> combined = new ArrayList<>(producers);
                    combined.addAll(frozen);
                    producers = combined;
                    for (var node : frozen) captured.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
                }
            }
            for (RecipeNode producer : producers) {
                if (producer.output().kind() != resource.kind()
                        || !producer.output().resourceId().equals(resource.id())
                        || dynamicRoot != null && producer.recipeId().equals(targetRecipeId)
                        || !visitedVariants.add(producer)) continue;
                visitedRecipes.add(producer.recipeId());
                for (IngredientRef input : captureInputs(producer, captureInputs, replacements)) {
                    if (!input.recursive()) continue;
                    for (MaterialRef alternative : input.alternatives()) {
                        if (dynamicRoot != null) checkpoint.run();
                        ResourceLookup key = ResourceLookup.of(alternative);
                        if (neededResources.add(key)) {
                            pendingResources.addLast(key);
                        }
                    }
                }
            }
        }

        if (dynamicRoot == null && captureProducers != null && captured.isEmpty()) return graph;
        if (dynamicRoot == null && visitedRecipes.size() == graph.recipesById().size()
                && replacements.isEmpty() && captured.isEmpty()) return graph;

        // 只检查命中配方的输出桶；同 ID 的 NBT/动态变体也必须完整保留。
        Set<MaterialRef> selectedOutputs = new LinkedHashSet<>();
        Map<ResourceLocation, RecipeNode> selectedById = new LinkedHashMap<>();
        for (ResourceLocation recipeId : visitedRecipes) {
            checkpoint.run();
            if (dynamicRoot != null && recipeId.equals(targetRecipeId)) continue;
            selectedOutputs.addAll(PlanningLookupCache.recipeOutputs(graph, recipeId));
            RecipeNode canonical = graph.recipesById().get(recipeId);
            if (canonical != null) selectedById.put(recipeId, replaceInputs(canonical, replacements));
        }
        Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>();
        for (MaterialRef output : selectedOutputs) {
            checkpoint.run();
            List<RecipeNode> selected = new ArrayList<>();
            for (RecipeNode recipe : graph.recipesByOutput().getOrDefault(output, List.of())) {
                if (dynamicRoot != null) checkpoint.run();
                if (visitedRecipes.contains(recipe.recipeId())
                        && (dynamicRoot == null || !targetRecipeId.equals(recipe.recipeId()))) {
                    RecipeNode contextual = replaceInputs(recipe, replacements);
                    selected.add(contextual);
                    selectedById.putIfAbsent(recipe.recipeId(), contextual);
                }
            }
            if (!selected.isEmpty()) projected.put(output, selected);
        }
        if (dynamicRoot != null) {
            List<RecipeNode> withRoot = new ArrayList<>(projected.getOrDefault(dynamicRoot.output(), List.of()));
            withRoot.add(dynamicRoot);
            projected.put(dynamicRoot.output(), withRoot);
            selectedById.put(targetRecipeId, dynamicRoot);
        }
        captured.forEach((output, nodes) -> {
            projected.computeIfAbsent(output, ignored -> new ArrayList<>()).addAll(nodes);
            nodes.forEach(node -> selectedById.putIfAbsent(node.recipeId(), node));
        });
        var result = new ImmutableRecipeGraph(projected, selectedById, ImmutableRecipeGraph.indexCoProducts(projected),
                dynamicRoot != null || graph.requestLocal() || !captured.isEmpty(),
                dynamicRoot == null ? graph.frozenVariants() : variants);
        if (dynamicRoot != null) checkpoint.run();
        return result;
    }

    private record ContextInputKey(ResourceLocation recipeId, String machine, List<IngredientRef> inputs) {
        ContextInputKey(RecipeNode recipe) {
            this(recipe.recipeId(), recipe.modTypeId(), recipe.inputs());
        }
    }

    private static List<IngredientRef> captureInputs(
            RecipeNode recipe, @Nullable Function<RecipeNode, List<IngredientRef>> capture,
            Map<ContextInputKey, List<IngredientRef>> replacements) {
        if (capture == null) return recipe.inputs();
        var key = new ContextInputKey(recipe);
        var existing = replacements.get(key);
        if (existing != null) return existing;
        List<IngredientRef> inputs = capture.apply(recipe);
        if (inputs == null || inputs.equals(recipe.inputs())) return recipe.inputs();
        inputs = List.copyOf(inputs);
        replacements.put(key, inputs);
        return inputs;
    }

    private static RecipeNode replaceInputs(
            RecipeNode recipe, Map<ContextInputKey, List<IngredientRef>> replacements) {
        List<IngredientRef> inputs = replacements.get(new ContextInputKey(recipe));
        return inputs == null ? recipe : recipe.withOutputAndInputs(recipe.output(), inputs);
    }

    private static ImmutableRecipeGraph bindAvailabilityInScope(
            ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available) {
        graph = DynamicRecipeStateClosure.bind(graph, available);
        Map<ResourceLocation, List<MaterialRef>> availableByItem = new HashMap<>();
        for (Map.Entry<MaterialRef, ? extends Number> entry : available.entrySet()) {
            if (entry.getValue() == null || entry.getValue().longValue() <= 0L) continue;
            availableByItem.computeIfAbsent(entry.getKey().itemId(), ignored -> new ArrayList<>())
                    .add(entry.getKey());
        }
        Map<IngredientRef, IngredientRef> boundIngredients = new HashMap<>();
        Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>();
        Map<ResourceLocation, RecipeNode> indexed = new HashMap<>();
        boolean changed = false;
        for (Map.Entry<MaterialRef, List<RecipeNode>> entry : graph.recipesByOutput().entrySet()) {
            List<RecipeNode> recipes = null;
            int recipeIndex = 0;
            for (RecipeNode recipe : entry.getValue()) {
                List<IngredientRef> inputs = null;
                for (int inputIndex = 0; inputIndex < recipe.inputs().size(); inputIndex++) {
                    IngredientRef input = recipe.inputs().get(inputIndex);
                    IngredientRef boundInput = boundIngredients.computeIfAbsent(input,
                            key -> bindIngredientIndexed(key, availableByItem));
                    if (!boundInput.equals(input)) {
                        if (inputs == null) inputs = new ArrayList<>(recipe.inputs());
                        inputs.set(inputIndex, boundInput);
                    }
                }
                RecipeNode bound = inputs != null
                        ? recipe.withOutputAndInputs(recipe.output(), inputs)
                        : recipe;
                if (inputs != null) {
                    if (recipes == null) recipes = new ArrayList<>(entry.getValue());
                    recipes.set(recipeIndex, bound);
                    changed = true;
                }
                if (recipe.equals(graph.recipesById().get(recipe.recipeId()))) {
                    indexed.put(recipe.recipeId(), bound);
                }
                recipeIndex++;
            }
            projected.put(entry.getKey(), recipes == null ? entry.getValue() : recipes);
        }
        return changed ? new ImmutableRecipeGraph(projected, indexed, graph.requestLocal()) : graph;
    }

    static IngredientRef bindIngredient(IngredientRef ingredient,
                                        Map<MaterialRef, ? extends Number> available) {
        Map<ResourceLocation, List<MaterialRef>> availableByItem = new HashMap<>();
        for (Map.Entry<MaterialRef, ? extends Number> entry : available.entrySet()) {
            if (entry.getValue() == null || entry.getValue().longValue() <= 0L) continue;
            availableByItem.computeIfAbsent(entry.getKey().itemId(), ignored -> new ArrayList<>())
                    .add(entry.getKey());
        }
        return bindIngredientIndexed(ingredient, availableByItem);
    }

    private static IngredientRef bindIngredientIndexed(
            IngredientRef ingredient,
            Map<ResourceLocation, List<MaterialRef>> availableByItem) {
        // 这些 alternatives 保存条件，不是整份物品快照；追加库存会错误抬高门槛。
        if (ingredient.mixedModes() || ingredient.nbtMatchMode().custom()) return ingredient;
        Set<MaterialRef> alternatives = new LinkedHashSet<>(ingredient.alternatives());
        for (MaterialRef expected : ingredient.alternatives()) {
            for (MaterialRef actual : availableByItem.getOrDefault(
                    expected.itemId(), List.of())) {
                if (matchesIngredient(actual, ingredient)) {
                    alternatives.add(actual);
                }
            }
        }
        List<MaterialRef> boundAlternatives = List.copyOf(alternatives);
        if (boundAlternatives.equals(ingredient.alternatives())) return ingredient;
        return ingredient.withAlternatives(boundAlternatives);
    }

    static boolean partialNbtMatches(String expectedSnbt, String actualSnbt) {
        return PlanningLookupCache.matchesNbt(expectedSnbt, actualSnbt, true);
    }

    /** 精确匹配同时兼容原版和 CraftTweaker 未损坏耐久工具的两种标记形式。 */
    static boolean exactNbtMatches(String expectedSnbt, String actualSnbt) {
        return PlanningLookupCache.matchesNbt(expectedSnbt, actualSnbt, false);
    }

    public static boolean matchesIngredient(MaterialRef actual, IngredientRef ingredient) {
        if (ingredient.transition() != null && !ingredient.transition().accepts(actual)) return false;
        Boolean cached = PlanningLookupCache.lookupIngredientMatch(actual, ingredient);
        if (cached != null) return cached;
        boolean result = matchesIngredientUncached(actual, ingredient);
        PlanningLookupCache.recordIngredientMatch(actual, ingredient, result);
        return result;
    }

    private static boolean matchesIngredientUncached(MaterialRef actual, IngredientRef ingredient) {
        for (int i = 0; i < ingredient.alternatives().size(); i++) {
            if (matchesAlternative(actual, ingredient.alternatives().get(i), ingredient.modeAt(i))) return true;
        }
        return false;
    }

    /** 单个替代项的相同匹配语义，供可暂停探测逐项计费。 */
    static boolean matchesAlternative(MaterialRef actual, MaterialRef expected, NbtMatchMode mode) {
        if (actual.kind() != expected.kind()
                || !actual.resourceId().equals(expected.resourceId())) return false;
        if (mode == NbtMatchMode.ANY) return true;
        if (mode == NbtMatchMode.STACK_IDENTITY) {
            return !actual.runtimeNbt() && !actual.constrainedNbt() && actual.equals(expected);
        }
        if (actual.runtimeNbt()) return false;
        if (mode.custom()) return CustomNbtMatcher.matches(mode, expected, actual);
        // 继承数值的下限不能冒充实际输出的完整 NBT。
        if (actual.constrainedNbt()) return false;
        if (mode == NbtMatchMode.EXACT
                ? exactNbtMatches(expected.nbt(), actual.nbt())
                : partialNbtMatches(expected.nbt(), actual.nbt())) return true;
        if (CustomNbtMatcher.equivalent(expected, actual)) return true;
        // Purity 只补偿普通 NBT 精确比较无法表达的元数据差异，必须放在
        // 普通比较之后，避免为完全相同的药水重复构建和解析状态。
        if (mode == NbtMatchMode.EXACT
                && matchesPotionPuritySemantics(expected, actual)) return true;

        return false;
    }

    private static boolean matchesPotionPuritySemantics(MaterialRef expected, MaterialRef actual) {
        if (!expected.isItem() || !actual.isItem()
                || expected.runtimeNbt() || actual.runtimeNbt()
                || !isVanillaPotionId(expected.itemId())
                || !expected.itemId().equals(actual.itemId())) return false;
        return IngredientMatcher.matchesPotionPurityBridge(
                PlanningLookupCache.readOnlyTag(expected.nbt()),
                PlanningLookupCache.readOnlyTag(actual.nbt()));
    }

    private static boolean isVanillaPotionId(ResourceLocation itemId) {
        return "minecraft".equals(itemId.getNamespace())
                && ("potion".equals(itemId.getPath())
                || "splash_potion".equals(itemId.getPath())
                || "lingering_potion".equals(itemId.getPath()));
    }

    static List<RecipeNode> candidates(ImmutableRecipeGraph graph, MaterialRef wanted,
                                       NbtMatchMode mode) {
        if (mode == NbtMatchMode.STACK_IDENTITY && (wanted.runtimeNbt() || wanted.constrainedNbt())) return List.of();
        if ((mode == NbtMatchMode.EXACT || mode == NbtMatchMode.STACK_IDENTITY) && wanted.nbt().isEmpty()) {
            if (wanted.runtimeNbt()) return List.of();
            List<RecipeNode> direct = graph.recipesByOutput().getOrDefault(wanted, List.of());
            List<RecipeNode> combined = null;
            // 无 NBT 查询走常量时间路径。锻造可通过约束底材证明无标签产物。
            for (RecipeNode recipe : graph.recipesByOutput().getOrDefault(
                    new MaterialRef(wanted.kind(), wanted.resourceId(),
                            "", true, false), List.of())) {
                RecipeNode specialized = RecipeOutputNbtSpecializer.bindDemand(recipe, wanted,
                        mode == NbtMatchMode.STACK_IDENTITY ? NbtMatchMode.EXACT : mode);
                if (specialized == null || specialized.output().runtimeNbt()
                        || mode == NbtMatchMode.STACK_IDENTITY && !wanted.equals(specialized.output())) continue;
                if (combined == null) combined = new ArrayList<>(direct);
                combined.add(specialized);
            }
            return combined == null ? direct : combined;
        }
        IngredientRef demand = new IngredientRef(List.of(wanted), 1, mode);
        List<RecipeNode> candidates = new ArrayList<>();
        for (MaterialRef output : PlanningLookupCache.outputVariants(graph, wanted.itemId())) {
            List<RecipeNode> producers = graph.recipesByOutput().get(output);
            // 桶键包含完整产物身份。只有不直接匹配时才逐配方验证动态或继承产物。
            if (matchesIngredient(output, demand)) {
                candidates.addAll(producers);
                continue;
            }
            for (RecipeNode recipe : producers) {
                if (RecipeOutputNbtSpecializer.canBind(recipe, mode)) {
                    RecipeNode specialized = RecipeOutputNbtSpecializer.bindDemand(recipe, wanted, mode);
                    if (specialized != null && matchesIngredient(specialized.output(), demand)) {
                        candidates.add(specialized);
                    }
                } else if (recipe.output().runtimeNbt()) {
                    RecipeNode specialized =
                            withRuntimeOutput(recipe, wanted);
                    if (specialized != null
                            && matchesIngredient(specialized.output(), demand)) {
                        candidates.add(specialized);
                    }
                }
            }
        }
        return candidates;
    }

    @Nullable
    private static RecipeNode withRuntimeOutput(
            RecipeNode recipe,
            MaterialRef wanted
    ) {
        if (!recipe.dynamicIdentityTargetable()
                || !recipe.output().runtimeNbt()
                || recipe.output().kind() != wanted.kind()
                || !recipe.output().resourceId().equals(wanted.resourceId())
                || wanted.runtimeNbt()) {
            return null;
        }
        return recipe.withOutputAndInputs(wanted, recipe.inputs());
    }

    public static IngredientRef projectIngredient(IngredientSpec spec) {
        return simpleIngredient(spec.ingredient(), spec.count(), spec.role());
    }

    /** 只有发料端能移交实际磨损余物的机器才能调用；带耐久附魔的随机余物不参加递归。 */
    @Nullable
    public static IngredientRef projectFixedMachineWear(IngredientSpec spec) {
        return CraftingInputTransitions.projectFixedWear(spec, false, true);
    }

    public static IngredientRef projectIngredient(ScaledIngredientSpec spec) {
        return simpleIngredient(spec.ingredient(), spec.count(), spec.role());
    }

    /** 在主线程验证实际实物；未知谓词不能成为全局目录的物品通配。 */
    @Nullable
    public static IngredientRef freezeRequestIngredient(ScaledIngredientSpec spec, Iterable<StackKey> inventory,
            Iterable<StackKey> sources, ImmutableRecipeGraph graph, Runnable checkpoint) {
        if (spec.role() != DemandRole.CONSUMED && spec.role() != DemandRole.CATALYST) return null;
        Set<MaterialRef> accepted = new LinkedHashSet<>();
        for (var stock : List.of(inventory, sources)) {
            for (StackKey key : stock) {
                checkpoint.run();
                if (spec.ingredient().test(key.toStack())) accepted.add(material(key.toStack(), true));
            }
        }
        Set<MaterialRef> outputs = new LinkedHashSet<>(graph.recipesByOutput().keySet());
        graph.coProductsByItem().values().forEach(outputs::addAll);
        graph.frozenVariants().forEach(node -> outputs.addAll(node.guaranteedOutputs().keySet()));
        for (MaterialRef output : outputs) {
            checkpoint.run();
            if (!output.isItem() || output.runtimeNbt() || output.constrainedNbt()) continue;
            if (spec.ingredient().test(PurePlanGraphAdapter.displayStack(output))) {
                accepted.add(output);
            }
        }
        return accepted.isEmpty() ? null : new IngredientRef(List.copyOf(accepted),
                spec.count(), NbtMatchMode.STACK_IDENTITY, spec.role());
    }

    @Nullable
    public static IngredientRef projectMaterialPredicate(Ingredient ingredient) {
        return projectIngredient(ingredient, 1, DemandRole.CONSUMED);
    }

    /** 材料锁是服务端候选生成的物品或精确 NBT；已冻结的具体绑定仍须满足它。 */
    @Nullable
    public static IngredientRef narrowFrozenInput(IngredientRef original, IngredientRef lock) {
        var alternatives = new ArrayList<MaterialRef>();
        var modes = new ArrayList<NbtMatchMode>();
        for (int i = 0; i < original.alternatives().size(); i++) {
            var existing = original.alternatives().get(i);
            var mode = original.modeAt(i);
            for (int j = 0; j < lock.alternatives().size(); j++) {
                var chosen = lock.alternatives().get(j);
                var chosenMode = lock.modeAt(j);
                if (!existing.resourceId().equals(chosen.resourceId()) || existing.kind() != chosen.kind()) continue;
                if (chosenMode == NbtMatchMode.ANY || mode == NbtMatchMode.STACK_IDENTITY
                        && matchesAlternative(existing, chosen, chosenMode)) {
                    alternatives.add(existing);
                    modes.add(mode);
                } else if (mode != NbtMatchMode.STACK_IDENTITY && matchesAlternative(chosen, existing, mode)) {
                    alternatives.add(chosen);
                    modes.add(chosenMode);
                }
            }
        }
        return alternatives.isEmpty() ? null : original.withPredicate(
                new IngredientRef(alternatives, 1, modes.get(0), DemandRole.CONSUMED, true, null, modes));
    }

    private static IngredientRef simpleIngredient(Ingredient ingredient, long count, DemandRole role) {
        return switch (role) {
            case CONSUMED, CONTAINER_RETURNING, CATALYST -> projectIngredient(ingredient, count, role);
            default -> null;
        };
    }

    static IngredientRef projectIngredient(
            Ingredient ingredient, long count, DemandRole role) {

        if (ingredient instanceof CompoundIngredient compound) {
            // OR 材料必须逐个冻结子条件。直接展开 getItems 会把部分 NBT 当成
            // 精确匹配，或因某个普通物品分支而丢掉其他分支的 NBT 约束。
            Map<MaterialRef, Set<NbtMatchMode>> branches = new LinkedHashMap<>();
            for (Ingredient child : compound.getChildren()) {
                IngredientRef projected = projectIngredient(child, count, role);
                if (projected == null) return null;
                for (int i = 0; i < projected.alternatives().size(); i++) {
                    branches.computeIfAbsent(projected.alternatives().get(i),
                            ignored -> EnumSet.noneOf(NbtMatchMode.class)).add(projected.modeAt(i));
                }
            }
            if (branches.isEmpty()) return null;
            List<MaterialRef> alternatives = new ArrayList<>();
            List<NbtMatchMode> modes = new ArrayList<>();
            branches.forEach((material, branchModes) -> {
                for (NbtMatchMode mode : branchModes) {
                    alternatives.add(material);
                    modes.add(mode);
                }
            });
            return new IngredientRef(alternatives, count, modes.get(0), role, true, null, modes);
        }
        var custom = CustomNbtMatcher.ruleFor(ingredient);
        if (custom != null) {
            CompoundTag requirement = custom.requirement().freeze(ingredient);
            if (requirement == null) return null;
            Set<MaterialRef> alternatives = new LinkedHashSet<>();
            String nbt = requirement.toString();
            for (ItemStack candidate : ingredient.getItems()) {
                if (!candidate.isEmpty()) alternatives.add(new MaterialRef(
                        BuiltInRegistries.ITEM.getKey(candidate.getItem()), nbt));
            }
            return alternatives.isEmpty() ? null : new IngredientRef(List.copyOf(alternatives),
                    count, custom.mode(), role);
        }
        boolean strictNbt = IngredientMatcher.requiresNbt(ingredient);
        NbtMatchMode matchMode = vanillaNbtMatchMode(ingredient);
        Set<MaterialRef> alternatives = new LinkedHashSet<>();
        for (ItemStack candidate : ingredient.getItems()) {
            if (!candidate.isEmpty()) alternatives.add(material(candidate, strictNbt));
        }
        return alternatives.isEmpty() ? null
                : new IngredientRef(List.copyOf(alternatives), count, matchMode, role);
    }

    private static boolean isPartialNbtIngredient(Ingredient ingredient) {
        if (ingredient instanceof PartialNBTIngredient) return true;
        for (Class<?> type = ingredient.getClass(); type != null; type = type.getSuperclass()) {
            if (isPartialNbtIngredientClass(type.getName())) return true;
        }
        try {
            return containsPartialTagType(ingredient.toJson());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 把实物配料的 NBT 匹配语义冻结到图中。 */
    public static NbtMatchMode nbtMatchMode(Ingredient ingredient) {
        var custom = CustomNbtMatcher.ruleFor(ingredient);
        if (custom != null && custom.requirement().freeze(ingredient) != null) return custom.mode();
        return vanillaNbtMatchMode(ingredient);
    }

    private static NbtMatchMode vanillaNbtMatchMode(Ingredient ingredient) {
        if (!IngredientMatcher.requiresNbt(ingredient)) return NbtMatchMode.ANY;
        return isPartialNbtIngredient(ingredient) ? NbtMatchMode.PARTIAL : NbtMatchMode.EXACT;
    }

    static boolean containsPartialTagType(JsonElement json) {
        if (json == null || json.isJsonNull()) return false;
        if (json.isJsonPrimitive()) {
            return json.getAsJsonPrimitive().isString()
                    && "crafttweaker:partial_tag".equals(json.getAsString());
        }
        if (json.isJsonArray()) {
            for (JsonElement child : json.getAsJsonArray()) {
                if (containsPartialTagType(child)) return true;
            }
            return false;
        }
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
            if (containsPartialTagType(entry.getValue())) return true;
        }
        return false;
    }

    static boolean isPartialNbtIngredientClass(String className) {
        return "com.blamejared.crafttweaker.api.ingredient.type.IngredientPartialTag"
                .equals(className);
    }

    public static MaterialRef material(ItemStack stack, boolean includeNbt) {
        var fluid = FluidTokenItem.resource(stack);
        if (fluid != null) {
            return MaterialRef.fluid(fluid.id(), includeNbt ? CanonicalNbt.exactSnbt(fluid.identity()) : "");
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) throw new IllegalArgumentException("Unregistered item in planning snapshot");
        String nbt = includeNbt ? CanonicalNbt.exactSnbt(stack.getTag()) : null;
        return new MaterialRef(id, nbt == null ? "" : nbt);
    }

    private record CachedProjection(RecipeManager source, long revision,
                                    ImmutableRecipeGraph graph) {
        private boolean matches(RecipeManager currentSource, long currentRevision) {
            return source == currentSource && revision == currentRevision;
        }
    }
}
