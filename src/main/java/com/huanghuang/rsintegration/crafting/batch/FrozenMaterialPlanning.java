package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.CraftingPlanningLimitException;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** 将非配方业务的材料需求冻结后交给同一个纯求解器。 */
final class FrozenMaterialPlanning {
    private static final ResourceLocation ROOT = ResourceLocation.parse("rs_integration:internal/material_request");

    private FrozenMaterialPlanning() {}

    record Plan(CraftPlanGraph graph, @Nullable PureRecipePlanner.Result diagnostic, PlanGraphView view) {}

    static Plan plan(List<ScaledIngredientSpec> needs, Map<StackKey, ? extends Number> available,
                     Level level, @Nullable ServerPlayer player, int timeoutMs,
                     Map<ResourceLocation, ResourceLocation> forced, Map<String, ItemStack> locks,
                     PlanningPreferences preferences, StockSnapshot sources) {
        return plan(needs, available, level, player, timeoutMs, forced, locks, preferences, sources, null, null);
    }

    static Plan plan(List<ScaledIngredientSpec> needs, Map<StackKey, ? extends Number> available,
                     Level level, @Nullable ServerPlayer player, int timeoutMs,
                     Map<ResourceLocation, ResourceLocation> forced, Map<String, ItemStack> locks,
                     PlanningPreferences preferences, StockSnapshot sources, @Nullable ResourceLocation excludedTerminal,
                     @Nullable List<IngredientRef> frozenPorts) {
        PlanningThreadContext.requireMainThread("冻结业务材料需求");
        long revision = CraftPlanningRevision.current();
        var config = CraftingPlanningConfig.load();
        var budget = new Budget(config, timeoutMs);
        var specs = needs.stream().filter(spec -> !spec.isEmpty()).toList();
        if (specs.isEmpty()) return withoutDraft(empty(List.of()));
        var graph = ImmutableRecipeGraphProjector.capture(level);
        List<IngredientRef> roots = frozenPorts == null ? new ArrayList<>() : frozenPorts;
        if (frozenPorts == null) {
            for (var spec : specs) {
                budget.check();
                roots.add(spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate
                        ? freezeAuthoritative(spec, available, sources, graph, budget)
                        : requireProjection(spec));
            }
        }
        if (roots.size() != specs.size()) throw new UnsupportedInput();
        var searchable = roots.stream().filter(Objects::nonNull).toList();
        if (searchable.isEmpty()) {
            budget.checkRevision(revision);
            return withoutDraft(missingRoots(empty(List.of()), specs, new long[specs.size()]));
        }
        // 标记仅用于裁剪依赖，决不能作为生产候选进入搜索或执行图。
        var marker = new MaterialRef(ROOT, "");
        var root = new RecipeNode(ROOT, marker, 1, searchable);
        var captureBudget = new DynamicTargetRecipeProvider.CaptureBudget();
        var scoped = ImmutableRecipeGraphProjector.captureDynamicTarget(graph, root, List.of(), captureBudget);
        if (player != null) {
            var bound = CraftPlanningApplicationService.scopedBindingAwareGraph(player, scoped, ROOT, false);
            if (bound.requiresTypedPlanning()) throw new UnsupportedInput();
            scoped = LockedRecipeProjection.freeze(player, bound.graph(), ROOT, true, locks);
        }
        var filtered = new HashMap<MaterialRef, List<RecipeNode>>();
        scoped.recipesByOutput().forEach((material, nodes) -> {
            var candidates = nodes.stream().filter(node -> !node.recipeId().equals(ROOT)
                    && !node.recipeId().equals(excludedTerminal)).toList();
            if (!candidates.isEmpty()) filtered.put(material, candidates);
        });
        var indexed = new HashMap<>(scoped.recipesById());
        indexed.remove(ROOT);
        indexed.remove(excludedTerminal);
        var usable = new ImmutableRecipeGraph(filtered, indexed, scoped.coProductsByItem(), true,
                scoped.frozenVariants().stream().filter(node -> !node.recipeId().equals(excludedTerminal)).toList());
        var stock = ImmutableRecipeGraphProjector.projectAvailability(available);
        var overrides = preferredOverrides(graph, forced);
        var plan = resolve(usable, stock, searchable, overrides, preferences, sources, budget);
        long[] quantities = new long[specs.size()];
        PureRecipePlanner.Result accepted = null;
        if (plan.feasible()) {
            for (int i = 0; i < quantities.length; i++) if (roots.get(i) != null) quantities[i] = roots.get(i).count();
            accepted = plan;
        } else {
            // 每轮都用同一份原库存求解全部已接纳需求，防止跨根重复占料。
            List<IngredientRef> selected = new ArrayList<>();
            for (int i = 0; i < quantities.length; i++) {
                var demand = roots.get(i);
                if (demand == null) continue;
                long low = 0, high = demand.count();
                while (low < high) {
                    long distance = high - low;
                    long trial = low + distance / 2 + distance % 2;
                    selected.add(demand.withCount(trial));
                    var tested = resolve(usable, stock, selected, overrides, preferences, sources, budget);
                    selected.remove(selected.size() - 1);
                    if (tested.feasible()) {
                        accepted = tested;
                        low = trial;
                    } else {
                        high = trial - 1;
                    }
                }
                if (low > 0) selected.add(demand.withCount(low));
                quantities[i] = low;
            }
        }
        budget.checkRevision(revision);
        List<ScaledIngredientSpec> secured = new ArrayList<>();
        for (int i = 0; i < quantities.length; i++) {
            var spec = specs.get(i);
            if (quantities[i] > 0) secured.add(new ScaledIngredientSpec(spec.ingredient(), quantities[i], spec.consumption()));
        }
        CraftPlanGraph replay = accepted == null ? empty(List.of())
                : PurePlanGraphAdapter.toInputGraph(accepted, available, secured);
        var result = missingRoots(replay, specs, quantities);
        var draft = plan.previewTrace() == null || searchable.size() != roots.size()
                ? null : PlanGraphProjection.fromPureDraft(plan, usable, searchable);
        budget.checkRevision(revision);
        return new Plan(result, plan.feasible() ? null : plan, draft == null ? PlanGraphProjection.from(result) : draft);
    }

    private static Plan withoutDraft(CraftPlanGraph graph) {
        return new Plan(graph, null, PlanGraphProjection.from(graph));
    }

    static CraftPlanGraph collectMissing(Plan plan, List<String> missing) {
        if (plan.diagnostic() != null) plan.diagnostic().missing().forEach(root -> missing.add(
                CraftingText.missingMaterialKey(root.alternatives().get(0).itemId())));
        if (plan.diagnostic() == null || plan.diagnostic().missing().isEmpty()) {
            plan.graph().rootDemands().stream().filter(root -> root.unresolvedQuantity() > 0)
                    .forEach(root -> missing.add(root.displayHint().getDescriptionId()));
        }
        return plan.graph();
    }

    private static IngredientRef requireProjection(ScaledIngredientSpec spec) {
        var projected = ImmutableRecipeGraphProjector.projectIngredient(spec);
        if (projected == null) throw new UnsupportedInput();
        return projected;
    }

    @Nullable
    private static IngredientRef freezeAuthoritative(ScaledIngredientSpec spec,
            Map<StackKey, ? extends Number> available, StockSnapshot sources, ImmutableRecipeGraph graph, Budget budget) {
        Set<MaterialRef> accepted = new LinkedHashSet<>();
        for (var entry : available.entrySet()) {
            budget.check();
            if (entry.getValue().longValue() <= 0) continue;
            var stack = entry.getKey().toStack();
            if (IngredientMatcher.test(spec.ingredient(), stack)) {
                accepted.add(ImmutableRecipeGraphProjector.material(stack, true));
            }
        }
        for (var key : sources.variants()) {
            budget.check();
            if (IngredientMatcher.test(spec.ingredient(), key)) {
                accepted.add(ImmutableRecipeGraphProjector.material(key.toStack(), true));
            }
        }
        // 展示列表不是证据；只接受在实际库存或确定性产物上运行任务谓词的结果。
        var outputs = new LinkedHashSet<>(graph.recipesByOutput().keySet());
        graph.coProductsByItem().values().forEach(outputs::addAll);
        graph.frozenVariants().forEach(node -> outputs.addAll(node.guaranteedOutputs().keySet()));
        for (var output : outputs) {
            budget.check();
            if (!output.isItem() || output.runtimeNbt() || output.constrainedNbt()) continue;
            if (IngredientMatcher.test(spec.ingredient(), PurePlanGraphAdapter.displayStack(output))) accepted.add(output);
        }
        return accepted.isEmpty() ? null : new IngredientRef(List.copyOf(accepted),
                spec.count(), NbtMatchMode.STACK_IDENTITY, spec.role());
    }

    private static Map<ResourceLocation, ResourceLocation> preferredOverrides(ImmutableRecipeGraph graph,
            Map<ResourceLocation, ResourceLocation> forced) {
        var overrides = new HashMap<ResourceLocation, ResourceLocation>();
        for (String name : RSIntegrationConfig.PREFERRED_RECIPES.get()) {
            var id = ResourceLocation.tryParse(name);
            if (id == null) continue;
            var recipe = graph.recipesById().get(id);
            if (recipe != null && recipe.output().isItem()) overrides.putIfAbsent(recipe.output().itemId(), id);
        }
        if (forced != null) overrides.putAll(forced);
        return overrides;
    }

    private static PureRecipePlanner.Result resolve(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, Map<ResourceLocation, ResourceLocation> forced,
            PlanningPreferences preferences, StockSnapshot sources, Budget budget) {
        budget.check();
        if (budget.states <= 0) throw new CraftingPlanningLimitException("材料规划搜索超限");
        var result = PureRecipePlanner.resolveWithSourceStock(graph, stock, roots, budget.maxSteps,
                budget.states, budget.config.maxMemoizedFailures(), budget.deadline, Set.of(), forced, preferences, true, sources);
        budget.states -= Math.max(1, result.expandedStates());
        if (result.status() == PureRecipePlanner.Status.TIME_LIMIT) throw new CraftingPlanningTimeoutException();
        if (result.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN)
            throw new CraftingPlanningLimitException("材料规划搜索超限");
        return result;
    }

    private static CraftPlanGraph missingRoots(CraftPlanGraph graph, List<ScaledIngredientSpec> specs, long[] counts) {
        var secured = graph.rootDemands().iterator();
        List<RootDemand> roots = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) {
            var spec = specs.get(i);
            var root = counts[i] == 0 ? null : secured.next();
            var display = root == null ? PlanGraphProjection.pendingRoot(
                    spec.ingredient(), spec.count(), spec.role()).display() : root.displayHint();
            roots.add(new RootDemand(root == null ? spec.ingredient() : root.ingredient(), spec.count(),
                    spec.count() - counts[i], display, root == null ? List.of() : root.allocations(),
                    spec.role(), root == null ? null : root.slotBinding()));
        }
        var result = new CraftPlanGraph(graph.version(), graph.nodes(), graph.allocations(), roots,
                graph.unresolvedDemands(), graph.topologicalOrder(), graph.planningRevision());
        CraftPlanValidator.validate(result);
        return result;
    }

    private static CraftPlanGraph empty(List<RootDemand> roots) {
        return new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION, List.of(), List.of(), roots, List.of(), List.of());
    }

    static final class UnsupportedInput extends IllegalArgumentException {}

    private static final class Budget {
        final CraftingPlanningConfig config;
        final int maxSteps = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS);
        final long deadline;
        int states;

        Budget(CraftingPlanningConfig config, int timeoutMs) {
            this.config = config;
            this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs > 0 ? timeoutMs : config.pureTimeoutMs());
            this.states = config.maxSearchStates();
        }

        void check() {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("材料规划已取消");
            if (System.nanoTime() >= deadline) throw new CraftingPlanningTimeoutException();
        }

        void checkRevision(long revision) {
            check();
            if (!CraftPlanningRevision.isCurrent(revision)) throw new CancellationException("配方代际已改变");
        }
    }
}
