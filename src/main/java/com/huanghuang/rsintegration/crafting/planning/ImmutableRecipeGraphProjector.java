package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.google.gson.JsonElement;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.RecipeIndexDiagnostics;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.ResourceKind;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import java.util.function.Function;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;

/** 纯图与同代配方索引一起发布。 */
public final class ImmutableRecipeGraphProjector {
    private static volatile CachedProjection cachedProjection;
    // 未发布图（派生图、测试图）的依赖裁剪按图身份复用；源图弱引用，目录重载时整体清理。
    private static final int MAX_SHARED_DEPENDENCIES = 8;
    private static final List<SharedDependency> SHARED_DEPENDENCIES = new ArrayList<>();
    private record SharedDependency(WeakReference<ImmutableRecipeGraph> source,
                                    ResourceLocation targetId,
                                    @Nullable ImmutableRecipeGraph result) {}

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
        return new PreparedProjection(graph, PublishedProjectionStore.build(graph),
                PlanningLookupCache.prepareSharedNbtCache(graph));
    }

    public static synchronized void publishPrepared(RecipeManager source, long revision,
                                                      PreparedProjection prepared,
                                                      long buildNanos) {
        PublishedProjectionStore.publish(prepared.indexes);
        PlanningLookupCache.publishSharedNbtCache(prepared.nbtCache);
        cachedProjection = new CachedProjection(source, revision, prepared.graph);
        PerformanceMonitor.recordRecipeGraphProjection(false, buildNanos);
    }

    public static final class PreparedProjection {
        private final ImmutableRecipeGraph graph;
        private final PublishedProjectionStore.CompiledIndexes indexes;
        private final PlanningLookupCache.SharedNbtCache nbtCache;

        private PreparedProjection(ImmutableRecipeGraph graph, PublishedProjectionStore.CompiledIndexes indexes,
                                   PlanningLookupCache.SharedNbtCache nbtCache) {
            this.graph = graph;
            this.indexes = indexes;
            this.nbtCache = nbtCache;
        }
    }

    /** 返回代际产出者索引；未编译的测试图返回 null。 */
    @Nullable
    static RecipeProducerIndex publishedProducerIndex(ImmutableRecipeGraph graph) {
        return PublishedProjectionStore.publishedProducerIndex(graph);
    }

    @Nullable
    static List<RecipeNode> publishedProducers(ImmutableRecipeGraph graph,
                                               ResourceLocation itemId) {
        return PublishedProjectionStore.publishedProducers(graph, itemId);
    }

    @Nullable
    static List<MaterialRef> publishedRecipeOutputs(ImmutableRecipeGraph graph,
                                                    ResourceLocation recipeId) {
        return PublishedProjectionStore.publishedRecipeOutputs(graph, recipeId);
    }

    /** 返回代际产物变体索引；未编译的测试图返回 null。 */
    @Nullable
    static List<MaterialRef> publishedOutputVariants(ImmutableRecipeGraph graph,
                                                     ResourceLocation itemId) {
        return PublishedProjectionStore.publishedOutputVariants(graph, itemId);
    }

    static ItemStack displayStack(MaterialRef material) {
        if (material.isFluid()) {
            CompoundTag tag = material.nbt() == null || material.nbt().isEmpty()
                    ? new CompoundTag()
                    : CanonicalNbt.copyParsedTag(material.nbt());
            if (tag == null) tag = new CompoundTag();
            ItemStack token = FluidTokenItem.tokenFor(
                    new IntegrationResourceKey(
                            IntegrationResourceKey.ResourceKind.FLUID,
                            material.resourceId(), tag), 1);
            if (token.isEmpty()) throw new IllegalArgumentException("Unavailable fluid token");
            return token;
        }
        ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(material.itemId()));
        if (stack.isEmpty()) throw new IllegalArgumentException("Unknown planned item " + material);
        if (!material.nbt().isEmpty()) {
            CompoundTag tag = CanonicalNbt.copyParsedTag(material.nbt());
            if (tag != null) stack.setTag(tag);
        }
        return stack;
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
        // 既无物品/流体输入又无魔法资源消耗的配方不得进入纯图，避免规划成无限免费来源。
        if (inputs.isEmpty() && magicCosts.isEmpty()) return null;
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
                if (inputs != null && inputs != recipe.inputs()) {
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
        PublishedProjectionStore.clear();
        PlanningLookupCache.clearSharedNbtCache();
        synchronized (SHARED_DEPENDENCIES) {
            SHARED_DEPENDENCIES.clear();
        }
    }

    public static Map<MaterialRef, Long> projectAvailability(
            Map<StackKey, ? extends Number> available) {
        return projectAvailability(available, PlanningThreadContext::throwIfCancelled);
    }

    static Map<MaterialRef, Long> projectAvailability(
            Map<StackKey, ? extends Number> available, Runnable budgetCheck) {
        if (available.isEmpty()) return Map.of();
        Map<MaterialRef, Long> projected = new LinkedHashMap<>(Math.max(4, available.size() * 4 / 3 + 1));
        for (Map.Entry<StackKey, ? extends Number> entry : available.entrySet()) {
            budgetCheck.run();
            Number rawCount = entry.getValue();
            if (rawCount == null) continue;
            long count = rawCount.longValue();
            if (count <= 0L) continue;
            StackKey key = entry.getKey();
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(key.item());
            if (itemId == null) continue;
            String nbt = key.tag();
            MaterialRef material;
            if (key.item() instanceof FluidTokenItem) {
                material = material(key.toStack(), true);
            } else if (nbt == null || nbt.isEmpty()) {
                material = new MaterialRef(itemId, "");
            } else {
                // StackKey.tag() 构造时已完成规范化，直接信任避免 10 万项重复运行 TagParser。
                material = new MaterialRef(itemId, CanonicalNbt.trustCanonical(nbt));
            }
            projected.merge(material, count, ImmutableRecipeGraphProjector::saturatedAdd);
        }
        return new StockViews.IndexedStockMap(projected, available);
    }

    /** 复制已按资源类型区分的不可变库存快照。 */
    public static Map<MaterialRef, Long> copyAvailability(
            Map<MaterialRef, ? extends Number> available
    ) {
        if (available instanceof StockViews.FrozenStockMap frozen) return frozen;
        if (available.isEmpty()) return Map.of();
        Map<MaterialRef, Long> projected = new LinkedHashMap<>(Math.max(4, available.size() * 4 / 3 + 1));
        available.forEach((material, amount) -> {
            if (material == null || amount == null) return;
            long count = Math.max(0L, amount.longValue());
            if (count > 0L) {
                projected.merge(material, count,
                        ImmutableRecipeGraphProjector::saturatedAdd);
            }
        });
        return new StockViews.IndexedStockMap(projected, null);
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
        PublishedProjectionStore.CompiledIndexes indexes = PublishedProjectionStore.current();
        if (indexes != null && indexes.graph() == graph) {
            return indexes.dependencies().getOrBuild(targetRecipeId,
                    () -> PlanningLookupCache.run(() -> restrictToDependenciesUncached(graph, targetRecipeId)));
        }
        ImmutableRecipeGraph shared = sharedDependency(graph, targetRecipeId);
        if (shared != null) return shared;
        return PlanningLookupCache.run(() -> {
            ImmutableRecipeGraph result = restrictToDependenciesUncached(graph, targetRecipeId);
            retainSharedDependency(graph, targetRecipeId, result);
            return result;
        });
    }

    @Nullable
    private static ImmutableRecipeGraph sharedDependency(ImmutableRecipeGraph graph,
                                                          ResourceLocation targetRecipeId) {
        if (graph.requestLocal()) return null;
        synchronized (SHARED_DEPENDENCIES) {
            for (int i = SHARED_DEPENDENCIES.size() - 1; i >= 0; i--) {
                SharedDependency entry = SHARED_DEPENDENCIES.get(i);
                ImmutableRecipeGraph source = entry.source().get();
                if (source == null) {
                    SHARED_DEPENDENCIES.remove(i);
                } else if (source == graph && entry.targetId().equals(targetRecipeId)) {
                    // null 表示裁剪结果就是源图，避免缓存值强引用键导致弱键永不释放。
                    return entry.result() == null ? source : entry.result();
                }
            }
            return null;
        }
    }

    private static void retainSharedDependency(ImmutableRecipeGraph graph,
                                               ResourceLocation targetRecipeId,
                                               ImmutableRecipeGraph result) {
        if (graph.requestLocal()) return;
        synchronized (SHARED_DEPENDENCIES) {
            if (SHARED_DEPENDENCIES.size() >= MAX_SHARED_DEPENDENCIES) {
                SHARED_DEPENDENCIES.remove(0);
            }
            SHARED_DEPENDENCIES.add(new SharedDependency(
                    new WeakReference<>(graph), targetRecipeId, result == graph ? null : result));
        }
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
        return captureContextualDependencies(graph, targetRecipeId, captureInputs, null);
    }

    public static ImmutableRecipeGraph captureContextualDependencies(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            Function<RecipeNode, List<IngredientRef>> captureInputs,
            @Nullable RecipeDependencyCapture.BoundaryResolver resolver) {
        PlanningThreadContext.requireServerThread("contextual recipe dependencies");
        return PlanningLookupCache.run(() -> restrictToDependencies(
                graph, targetRecipeId, captureInputs, null, List.of(),
                PlanningThreadContext::throwIfCancelled, null, resolver));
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
        return captureDynamicTarget(graph, root, variants, budget, captureProducers, null);
    }

    public static ImmutableRecipeGraph captureDynamicTarget(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs) {
        return captureDynamicTarget(graph, root, variants, budget, captureProducers, captureInputs, null);
    }

    public static ImmutableRecipeGraph captureDynamicTarget(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs,
            @Nullable RecipeDependencyCapture.BoundaryResolver resolver) {
        PlanningThreadContext.requireMainThread("动态目标投影");
        return PlanningLookupCache.run(() -> restrictToDependencies(
                graph, root.recipeId(), captureInputs, root, variants, budget::checkpointTraversal, captureProducers, resolver));
    }

    /** 只在遍历请求所需的材料时询问主线程目录；冻结节点可以继续引入自己的前驱。 */
    public static ImmutableRecipeGraph captureRequestDependencies(
            ImmutableRecipeGraph graph, ResourceLocation rootId,
            Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        return captureRequestDependencies(graph, rootId, captureProducers, null);
    }

    public static ImmutableRecipeGraph captureRequestDependencies(
            ImmutableRecipeGraph graph, ResourceLocation rootId,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable RecipeDependencyCapture.BoundaryResolver resolver) {
        PlanningThreadContext.requireMainThread("库存相关配方投影");
        return PlanningLookupCache.run(() -> restrictToDependencies(graph, rootId, null, null,
                List.of(), PlanningThreadContext::throwIfCancelled, captureProducers, resolver));
    }

    private static ImmutableRecipeGraph restrictToDependenciesUncached(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs) {
        return restrictToDependencies(graph, targetRecipeId, captureInputs, null, List.of(),
                PlanningThreadContext::throwIfCancelled, null);
    }

    /** 在主线程分片采集请求根的上游；动态生产者只在首次访问对应材料时调用。 */
    public static RecipeDependencyCapture startDynamicTargetCapture(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        return startDynamicTargetCapture(graph, root, variants, budget, captureProducers, null);
    }

    public static RecipeDependencyCapture startDynamicTargetCapture(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs) {
        PlanningThreadContext.requireMainThread("动态目标投影");
        budget.allowSlicing();
        return startDynamicTargetCapture(graph, root, variants, budget, captureProducers, captureInputs, null);
    }

    public static RecipeDependencyCapture startDynamicTargetCapture(
            ImmutableRecipeGraph graph, RecipeNode root, List<RecipeNode> variants,
            DynamicTargetRecipeProvider.CaptureBudget budget,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs,
            @Nullable RecipeDependencyCapture.BoundaryResolver resolver) {
        PlanningThreadContext.requireMainThread("动态目标投影");
        budget.allowSlicing();
        return new RecipeDependencyCapture(graph, root.recipeId(), captureInputs, root, variants,
                budget::checkpointTraversal,
                captureProducers == null ? null : id -> budget.runNative(() -> captureProducers.apply(id)), true, resolver);
    }

    private static ImmutableRecipeGraph restrictToDependencies(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs,
            @Nullable RecipeNode dynamicRoot, List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers) {
        return restrictToDependencies(graph, targetRecipeId, captureInputs, dynamicRoot, variants,
                checkpoint, captureProducers, null);
    }

    private static ImmutableRecipeGraph restrictToDependencies(
            ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            @Nullable Function<RecipeNode, List<IngredientRef>> captureInputs, @Nullable RecipeNode dynamicRoot,
            List<RecipeNode> variants, Runnable checkpoint,
            @Nullable Function<ResourceLocation, List<RecipeNode>> captureProducers,
            @Nullable RecipeDependencyCapture.BoundaryResolver resolver) {
        var capture = new RecipeDependencyCapture(graph, targetRecipeId, captureInputs, dynamicRoot, variants,
                checkpoint, captureProducers, false, resolver);
        capture.advance(() -> true);
        return capture.result();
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
        return RecipeMaterialProjection.partialNbtMatches(expectedSnbt, actualSnbt);
    }

    /** 精确匹配同时兼容原版和 CraftTweaker 未损坏耐久工具的两种标记形式。 */
    static boolean exactNbtMatches(String expectedSnbt, String actualSnbt) {
        return RecipeMaterialProjection.exactNbtMatches(expectedSnbt, actualSnbt);
    }

    public static boolean matchesIngredient(MaterialRef actual, IngredientRef ingredient) {
        return RecipeMaterialProjection.matchesIngredient(actual, ingredient);
    }

    /** 单个替代项的相同匹配语义，供可暂停探测逐项计费。 */
    static boolean matchesAlternative(MaterialRef actual, MaterialRef expected, NbtMatchMode mode) {
        return RecipeMaterialProjection.matchesAlternative(actual, expected, mode);
    }

    static boolean isVanillaPotionId(ResourceLocation itemId) {
        return RecipeMaterialProjection.isVanillaPotionId(itemId);
    }

    static List<RecipeNode> candidates(ImmutableRecipeGraph graph, MaterialRef wanted,
                                       NbtMatchMode mode) {
        if (mode == NbtMatchMode.STACK_IDENTITY && (wanted.runtimeNbt() || wanted.constrainedNbt())) return List.of();
        // 图中所有产物键均无 NBT/runtimeNbt/constrainedNbt 时，任何非自定义模式查询纯物品直接 O(1) 命中输出桶。
        if (!graph.hasTaggedOutputs() && !mode.custom() && !wanted.runtimeNbt() && !wanted.constrainedNbt()) {
            if (mode == NbtMatchMode.ANY) {
                MaterialRef plain = wanted.nbt().isEmpty() ? wanted
                        : new MaterialRef(wanted.kind(), wanted.resourceId(), "", false, false);
                return graph.recipesByOutput().getOrDefault(plain, List.of());
            }
            if (wanted.nbt().isEmpty()) {
                return graph.recipesByOutput().getOrDefault(wanted, List.of());
            }
        }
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
        return RecipeMaterialProjection.projectIngredient(spec);
    }

    /** 机器必须能移交工具余物；无耐久值的工具原样返还，随机磨损的工具不参加递归。 */
    @Nullable
    public static IngredientRef projectFixedMachineWear(IngredientSpec spec) {
        return CraftingInputTransitions.projectFixedWear(spec, false, true);
    }

    public static IngredientRef projectIngredient(ScaledIngredientSpec spec) {
        return RecipeMaterialProjection.projectIngredient(spec);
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
            if (spec.ingredient().test(displayStack(output))) {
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
                new IngredientRef(alternatives, 1, modes.get(0), DemandRole.CONSUMED, true, null, modes)
                        .withRawTagIdentity(alternatives.equals(lock.alternatives()) && lock.rawTagIdentity() != null
                                ? lock.rawTagIdentity() : alternatives.equals(original.alternatives())
                                ? original.rawTagIdentity() : null));
    }

    static IngredientRef projectIngredient(Ingredient ingredient, long count, DemandRole role) {
        return RecipeMaterialProjection.projectIngredient(ingredient, count, role);
    }

    /** 把实物配料的 NBT 匹配语义冻结到图中。 */
    public static NbtMatchMode nbtMatchMode(Ingredient ingredient) {
        return RecipeMaterialProjection.nbtMatchMode(ingredient);
    }

    static boolean containsPartialTagType(JsonElement json) {
        return RecipeMaterialProjection.containsPartialTagType(json);
    }

    static boolean isPartialNbtIngredientClass(String className) {
        return RecipeMaterialProjection.isPartialNbtIngredientClass(className);
    }

    public static MaterialRef material(ItemStack stack, boolean includeNbt) {
        return RecipeMaterialProjection.material(stack, includeNbt);
    }

    private record CachedProjection(RecipeManager source, long revision,
                                    ImmutableRecipeGraph graph) {
        private boolean matches(RecipeManager currentSource, long currentRevision) {
            return source == currentSource && revision == currentRevision;
        }
    }
}
