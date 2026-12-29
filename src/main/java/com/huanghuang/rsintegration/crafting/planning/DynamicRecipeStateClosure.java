package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.CooperativePlanningExecutor;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** 只在请求内展开；配方 ID 不变，输出桶按完整的冻结输入绑定保留不同节点。 */
public final class DynamicRecipeStateClosure {
    private DynamicRecipeStateClosure() {}

    static ImmutableRecipeGraph bind(
            ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> supplied) {
        return PlanningLookupCache.run(() -> PlanningLookupCache.reusePreparation(
                PlanningLookupCache.PreparationStage.SMITHING, graph, supplied,
                () -> expand(graph, supplied, null, new Budget())));
    }

    /** 只沿本次需求可达的有状态配方传播。 */
    static ImmutableRecipeGraph bind(
            ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> supplied,
            List<IngredientRef> roots) {
        return bind(graph, supplied, roots, new Budget());
    }

    static ImmutableRecipeGraph bind(ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> supplied,
                                     List<IngredientRef> roots, Budget budget) {
        return PlanningLookupCache.run(() -> {
            budget.check();
            // 图中无任何冻结变体或状态继承配方时，直接 O(1) 跳过反向遍历与生产者索引构建。
            if (graph.frozenVariants().isEmpty() && !graph.hasStatefulRecipes()) {
                PlanningThreadContext.throwIfCancelled();
                return graph;
            }
            List<IngredientRef> normalized = PureDemandNormalizer.mergeEquivalent(roots);
            if (!graph.frozenVariants().isEmpty()) {
                ImmutableRecipeGraph bound = expandFrozenVariants(graph, normalized, budget);
                return expand(bound, supplied, relevantItems(bound, normalized, budget), budget);
            }
            Set<ResourceLocation> relevantItems = relevantItems(graph, normalized, budget);
            if (relevantItems.isEmpty()) {
                // 展开结果与库存无关，无需为它采集缓存键。
                PlanningThreadContext.throwIfCancelled();
                return graph;
            }
            return PlanningLookupCache.reusePreparation(
                    PlanningLookupCache.PreparationStage.SMITHING, graph, supplied,
                    relevantItems, () -> expand(graph, supplied, relevantItems, budget));
        });
    }

    /** 从需求反向展开冻结规则，因此初始库存不必持有中间状态。 */
    private static ImmutableRecipeGraph expandFrozenVariants(
            ImmutableRecipeGraph graph, List<IngredientRef> roots, Budget budget) {
        Map<ResourceLocation, List<RecipeNode>> candidates = new HashMap<>();
        for (RecipeNode recipe : graph.frozenVariants()) {
            budget.check();
            candidates.computeIfAbsent(recipe.output().itemId(), ignored -> new ArrayList<>()).add(recipe);
        }
        Set<PlanningLookupCache.MatchKey> visited = new LinkedHashSet<>();
        Set<ResourceLocation> staticVisited = new LinkedHashSet<>();
        Set<RecipeNode> accepted = new LinkedHashSet<>();
        ArrayDeque<IngredientRef> pending = new ArrayDeque<>(roots);
        while (!pending.isEmpty()) {
            budget.check();
            IngredientRef demand = pending.removeFirst();
            if (!demand.recursive() || demand.patternBoundary() != null || !visited.add(PlanningLookupCache.MatchKey.of(demand))) continue;
            budget.state();
            for (int i = 0; i < demand.alternatives().size(); i++) {
                MaterialRef wanted = demand.alternatives().get(i);
                for (RecipeNode recipe : candidates.getOrDefault(wanted.itemId(), List.of())) {
                    budget.node();
                    if (RecipeMaterialProjection.matchesAlternative(recipe.output(), wanted, demand.modeAt(i))
                            && accepted.add(recipe)) {
                        pending.addAll(recipe.inputs());
                    }
                }
                if (!staticVisited.add(wanted.itemId())) continue;
                for (RecipeNode producer : PlanningLookupCache.producers(graph, wanted.itemId(), budget::check)) {
                    budget.node();
                    pending.addAll(producer.inputs());
                }
            }
        }
        Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>(graph.recipesByOutput());
        for (RecipeNode recipe : accepted) {
            budget.check();
            List<RecipeNode> variants = new ArrayList<>(projected.getOrDefault(recipe.output(), List.of()));
            if (!variants.contains(recipe)) variants.add(recipe);
            projected.put(recipe.output(), variants);
        }
        var result = new ImmutableRecipeGraph(projected, graph.recipesById(), true);
        budget.check();
        return result;
    }

    private static ImmutableRecipeGraph expand(
            ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available,
            @Nullable Set<ResourceLocation> relevantItems, Budget budget) {
        if (relevantItems != null && relevantItems.isEmpty()) return graph;
        Map<ResourceLocation, List<StateInput>> upgrades = new HashMap<>();
        for (RecipeNode recipe : graph.recipesById().values()) {
            budget.check();
            int port = RecipeOutputNbtSpecializer.stateInput(recipe);
            if (port < 0 || recipe.inputs().get(port).patternBoundary() != null) continue;
            if (relevantItems != null && !relevantItems.contains(recipe.output().itemId())) continue;
            Set<ResourceLocation> baseItems = new LinkedHashSet<>();
            for (MaterialRef base : recipe.inputs().get(port).alternatives()) baseItems.add(base.itemId());
            for (ResourceLocation item : baseItems) {
                upgrades.computeIfAbsent(item, ignored -> new ArrayList<>()).add(new StateInput(recipe, port));
            }
        }
        if (upgrades.isEmpty()) return graph;
        Set<MaterialRef> seen = new LinkedHashSet<>();
        available.forEach((material, count) -> {
            budget.check();
            if (count != null && count.longValue() > 0L && !material.nbt().isEmpty()
                    && upgrades.containsKey(material.itemId())
                    && (relevantItems == null || relevantItems.contains(material.itemId()))) {
                if (seen.add(material)) budget.state();
            }
        });
        ArrayDeque<MaterialRef> pending = new ArrayDeque<>(seen);
        Map<MaterialRef, Set<RecipeNode>> additions = new LinkedHashMap<>();
        while (!pending.isEmpty()) {
            budget.check();
            MaterialRef actualBase = pending.removeFirst();
            for (StateInput upgrade : upgrades.getOrDefault(actualBase.itemId(), List.of())) {
                budget.node();
                RecipeNode specialized = RecipeOutputNbtSpecializer.bindStock(upgrade.recipe(), upgrade.port(), actualBase);
                if (specialized == null) continue;
                MaterialRef output = specialized.output();
                if (!graph.recipesByOutput().getOrDefault(output, List.of()).contains(specialized)) {
                    additions.computeIfAbsent(output, ignored -> new LinkedHashSet<>()).add(specialized);
                }
                if (seen.add(output)) {
                    budget.state();
                    pending.addLast(output);
                }
            }
        }
        budget.check();
        if (additions.isEmpty()) return graph;
        Map<MaterialRef, List<RecipeNode>> projected = new LinkedHashMap<>(graph.recipesByOutput());
        additions.forEach((output, variants) -> {
            List<RecipeNode> combined = new ArrayList<>(projected.getOrDefault(output, List.of()));
            combined.addAll(variants);
            projected.put(output, combined);
        });
        return new ImmutableRecipeGraph(projected, graph.recipesById(), true);
    }

    private static Set<ResourceLocation> relevantItems(
            ImmutableRecipeGraph graph, List<IngredientRef> roots, Budget budget) {
        Set<ResourceLocation> visitedItems = new LinkedHashSet<>();
        Set<RecipeNode> visitedRecipes = new LinkedHashSet<>();
        Set<ResourceLocation> statefulDemands = new LinkedHashSet<>();
        ArrayDeque<IngredientRef> pending = new ArrayDeque<>(roots);
        while (!pending.isEmpty()) {
            budget.check();
            IngredientRef demand = pending.removeFirst();
            if (demand.patternBoundary() != null) continue;
            for (int i = 0; i < demand.alternatives().size(); i++) {
                MaterialRef material = demand.alternatives().get(i);
                if (demand.modeAt(i) != NbtMatchMode.ANY && !material.nbt().isEmpty()) {
                    statefulDemands.add(material.itemId());
                }
            }
            for (MaterialRef alternative : demand.alternatives()) {
                if (!visitedItems.add(alternative.itemId())) continue;
                for (RecipeNode producer : PlanningLookupCache.producers(
                        graph, alternative.itemId(), budget::check)) {
                    budget.node();
                    if (!visitedRecipes.add(producer)) continue;
                    pending.addAll(producer.inputs());
                }
            }
        }
        if (statefulDemands.isEmpty()) return Set.of();

        Map<ResourceLocation, List<RecipeNode>> statefulByOutput = new HashMap<>();
        for (RecipeNode recipe : graph.recipesById().values()) {
            budget.check();
            if (RecipeOutputNbtSpecializer.stateInput(recipe) >= 0) {
                statefulByOutput.computeIfAbsent(recipe.output().itemId(), ignored -> new ArrayList<>())
                        .add(recipe);
            }
        }
        Set<ResourceLocation> relevant = new LinkedHashSet<>(statefulDemands);
        ArrayDeque<ResourceLocation> pendingOutputs =
                new ArrayDeque<>(statefulDemands);
        while (!pendingOutputs.isEmpty()) {
            budget.check();
            ResourceLocation output = pendingOutputs.removeFirst();
            for (RecipeNode recipe : statefulByOutput.getOrDefault(output, List.of())) {
                budget.node();
                var stateInput = recipe.inputs().get(RecipeOutputNbtSpecializer.stateInput(recipe));
                if (stateInput.patternBoundary() != null) continue;
                for (MaterialRef base : stateInput.alternatives()) {
                    if (relevant.add(base.itemId())) pendingOutputs.addLast(base.itemId());
                }
            }
        }
        return Set.copyOf(relevant);
    }

    private record StateInput(RecipeNode recipe, int port) {}

    static final class LimitReached extends RuntimeException {
        final boolean timedOut;

        private LimitReached(boolean timedOut) {
            super(null, null, false, false);
            this.timedOut = timedOut;
        }
    }

    static final class Budget {
        private final long revision = CraftPlanningRevision.current();
        private final long deadline = Math.min(CooperativePlanningExecutor.deadline(Long.MAX_VALUE),
                System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
        private final int maxNodes;
        private final int maxStates;
        private int nodes;
        private int states;

        Budget() {
            this(200_000, 8_192);
        }

        Budget(int maxNodes, int maxStates) {
            this.maxNodes = maxNodes;
            this.maxStates = maxStates;
        }

        void node() {
            if (++nodes > maxNodes) throw new LimitReached(false);
            check();
        }

        void state() {
            if (++states > maxStates) throw new LimitReached(false);
            check();
        }

        void check() {
            PlanningThreadContext.throwIfCancelled();
            if (!CraftPlanningRevision.isCurrent(revision)) throw new CancellationException("recipe revision changed");
            if (System.nanoTime() - deadline >= 0L) throw new LimitReached(true);
        }
    }
}
