package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import net.minecraft.world.item.crafting.Ingredient;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.CraftingPlanningLimitException;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** 将非配方业务的材料需求冻结后交给同一个纯求解器。 */
public final class FrozenMaterialPlanning {
    private static final ResourceLocation ROOT = ResourceLocation.parse("rs_integration:internal/material_request");

    private FrozenMaterialPlanning() {}

    public record Plan(CraftPlanGraph graph, @Nullable PureRecipePlanner.Result diagnostic, PlanGraphView view) {}

    public static Plan plan(List<ScaledIngredientSpec> needs, Map<StackKey, ? extends Number> available,
                     Level level, @Nullable ServerPlayer player, int timeoutMs,
                     Map<ResourceLocation, ResourceLocation> forced, Map<String, ItemStack> locks,
                     PlanningPreferences preferences, StockSnapshot sources) {
        return plan(needs, available, level, player, timeoutMs, forced, locks, preferences, sources, null, null);
    }

    public static Plan plan(List<ScaledIngredientSpec> needs, Map<StackKey, ? extends Number> available,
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
                if (spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate) {
                    roots.add(freezeAuthoritative(spec, available, sources, graph, budget));
                } else {
                    // 准备模式不执行目标配方，无法冻结的槽位只计入缺料。
                    roots.add(excludedTerminal == null ? requireProjection(spec)
                            : ImmutableRecipeGraphProjector.projectIngredient(spec));
                }
            }
        }
        if (roots.size() != specs.size()) throw new UnsupportedInput();
        var searchable = roots.stream().filter(Objects::nonNull).toList();
        if (searchable.isEmpty()) {
            budget.checkRevision(revision);
            return withoutDraft(missingRoots(empty(List.of()), specs, new long[specs.size()], roots));
        }
        // 标记仅用于裁剪依赖，决不能作为生产候选进入搜索或执行图。
        var marker = new MaterialRef(ROOT, "");
        var root = new RecipeNode(ROOT, marker, 1, searchable);
        var captureBudget = new DynamicTargetRecipeProvider.CaptureBudget();
        var lookup = player == null ? null : CraftPlanningGraphSupport.stockDependencyLookup(player, available, captureBudget);
        var scoped = ImmutableRecipeGraphProjector.captureDynamicTarget(graph, root, List.of(), captureBudget, lookup);
        if (player != null) {
            var bound = CraftPlanningGraphSupport.scopedBindingAwareGraph(
                    player, scoped, ROOT, false, false, true);
            if (bound.hasUnfrozenInputs()) throw new UnsupportedInput();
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
        var plan = resolve(usable, stock, searchable, overrides, preferences, sources, budget, true);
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
                    var tested = resolve(usable, stock, selected, overrides, preferences, sources, budget, false);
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
        var result = missingRoots(replay, specs, quantities, roots);
        var draft = plan.previewTrace() == null || searchable.size() != roots.size()
                ? null : PlanGraphProjection.fromPureDraft(plan, usable);
        budget.checkRevision(revision);
        return new Plan(result, plan.feasible() ? null : plan, draft == null ? PlanGraphProjection.from(result) : draft);
    }

    public record CandidateEntry(ResourceLocation recipeId, ModType modType, boolean skipped, String reason) {}

    public static List<CandidateEntry> traceCandidates(
            Ingredient ingredient, Level level, ServerPlayer player) {
        var graph = ImmutableRecipeGraphProjector.capture(level);
        var wanted = requireProjection(ScaledIngredientSpec.of(new IngredientSpec(ingredient, 1), 1));
        var index = RecipeIndex.get(level);
        var indexed = new TreeMap<ResourceLocation, ModType>();
        for (ItemStack option : ingredient.getItems()) {
            for (var entry : index.getOrDefault(option.getItem(), List.of())) {
                indexed.put(entry.recipe().getId(), entry.modType());
            }
        }
        var candidates = new HashMap<ResourceLocation, List<RecipeNode>>();
        Set<ResourceLocation> itemIds = new HashSet<>();
        wanted.alternatives().forEach(material -> itemIds.add(material.itemId()));
        graph.recipesByOutput().values().forEach(nodes -> nodes.forEach(node -> {
            if (node.guaranteedOutputs().keySet().stream().noneMatch(out -> itemIds.contains(out.itemId()))) return;
            indexed.putIfAbsent(node.recipeId(), type(node));
            candidates.computeIfAbsent(node.recipeId(), ignored -> new ArrayList<>()).add(node);
        }));
        var preferred = preferredOverrides(graph, Map.of());
        var result = new ArrayList<CandidateEntry>();
        indexed.forEach((id, type) -> {
            var nodes = candidates.getOrDefault(id, List.of());
            String reason;
            if (nodes.isEmpty()) reason = "无冻结保证产物";
            else if (nodes.stream().flatMap(node -> node.guaranteedOutputs().keySet().stream())
                    .noneMatch(out -> ImmutableRecipeGraphProjector.matchesIngredient(out, wanted))) {
                reason = "产物不满足输入约束";
            } else if (nodes.stream().flatMap(node -> node.guaranteedOutputs().keySet().stream())
                    .filter(out -> ImmutableRecipeGraphProjector.matchesIngredient(out, wanted))
                    .allMatch(out -> !id.equals(preferred.getOrDefault(out.itemId(), id)))) {
                reason = "已指定其他生产配方";
            } else {
                var bound = CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, id, false);
                reason = bound.hasUnfrozenInputs() ? "上下文输入无法冻结"
                        : !bound.graph().recipesById().containsKey(id) ? "当前执行上下文或机器绑定不可用" : "";
            }
            result.add(new CandidateEntry(id, type, !reason.isEmpty(), reason));
        });
        return List.copyOf(result);
    }

    public static List<ResolutionStep> traceSteps(Ingredient ingredient, Map<StackKey, ? extends Number> available,
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, List<String> missing) {
        var root = ScaledIngredientSpec.of(new IngredientSpec(ingredient, 1), 1);
        var sources = RevalidationStock.captureRevalidationStock(player, endpoint, PlanningPreferences.empty(), null);
        var plan = plan(List.of(root), available, player.serverLevel(), player,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS),
                Map.of(), Map.of(), PlanningPreferences.empty(), sources);
        collectMissing(plan, missing);
        if (plan.diagnostic() == null) return ExecutionEquivalence.projectFlatSteps(plan.graph());
        // 失败时仅返回诊断轨迹，调试命令不执行这些步骤。
        var graph = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        return plan.diagnostic().steps().stream().map(step -> graph.recipesById().get(step.recipeId()) == null
                ? null : diagnosticStep(graph.recipesById().get(step.recipeId()), step))
                .filter(Objects::nonNull).toList();
    }

    private static ModType type(RecipeNode node) {
        return Objects.requireNonNullElse(ModType.byId(node.modTypeId()), ModType.GENERIC);
    }

    private static ResolutionStep diagnosticStep(RecipeNode node, PureRecipePlanner.PlannedStep step) {
        return new ResolutionStep(node.recipeId(), type(node), node.recipeTypeId(),
                List.of(), List.of(), false, Math.toIntExact(step.batches()));
    }

    private static Plan withoutDraft(CraftPlanGraph graph) {
        return new Plan(graph, null, PlanGraphProjection.from(graph));
    }

    public static CraftPlanGraph collectMissing(Plan plan, List<String> missing) {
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
        Set<Item> allowedTypes = spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate predicate
                ? predicate.candidateItemTypes() : null;
        if (allowedTypes != null && allowedTypes.isEmpty()) return null;
        Set<MaterialRef> accepted = new LinkedHashSet<>();
        for (var entry : available.entrySet()) {
            budget.check();
            if (entry.getValue().longValue() <= 0) continue;
            if (allowedTypes != null && !allowedTypes.contains(entry.getKey().item())) continue;
            var stack = entry.getKey().toStack();
            if (IngredientMatcher.test(spec.ingredient(), stack)) {
                accepted.add(ImmutableRecipeGraphProjector.material(stack, true));
            }
        }
        for (var key : sources.variants()) {
            budget.check();
            if (allowedTypes != null && !allowedTypes.contains(key.item())) continue;
            if (IngredientMatcher.test(spec.ingredient(), key)) {
                accepted.add(ImmutableRecipeGraphProjector.material(key.toStack(), true));
            }
        }
        // 展示列表不是证据；只接受在实际库存或确定性产物上运行任务谓词的结果。
        Set<ResourceLocation> allowedIds = allowedTypes == null ? null : allowedItemIds(allowedTypes);
        if (allowedIds == null || !allowedIds.isEmpty()) {
            collectMatchingOutputs(spec.ingredient(), graph, allowedIds, accepted, budget);
        }
        return accepted.isEmpty() ? null : new IngredientRef(List.copyOf(accepted),
                spec.count(), NbtMatchMode.STACK_IDENTITY, spec.role());
    }

    private static Set<ResourceLocation> allowedItemIds(Set<Item> allowedTypes) {
        Set<ResourceLocation> ids = new HashSet<>(Math.max(4, allowedTypes.size() * 2));
        for (Item item : allowedTypes) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
            if (id != null) ids.add(id);
        }
        return ids;
    }

    private static void collectMatchingOutputs(Ingredient ingredient, ImmutableRecipeGraph graph,
                                               @Nullable Set<ResourceLocation> allowedIds,
                                               Set<MaterialRef> accepted, Budget budget) {
        budget.check();
        if (allowedIds != null && !graph.hasTaggedOutputs()) {
            for (ResourceLocation id : allowedIds) {
                var plain = new MaterialRef(id, "");
                if (graph.recipesByOutput().containsKey(plain)) {
                    testAuthoritativeOutput(ingredient, plain, accepted, budget);
                }
                var coProducts = graph.coProductsByItem().get(id);
                if (coProducts != null) {
                    for (var output : coProducts) testAuthoritativeOutput(ingredient, output, accepted, budget);
                }
            }
            for (var node : graph.frozenVariants()) {
                for (var output : node.guaranteedOutputs().keySet()) {
                    if (allowedIds.contains(output.itemId())) {
                        testAuthoritativeOutput(ingredient, output, accepted, budget);
                    }
                }
            }
            return;
        }
        for (var output : graph.recipesByOutput().keySet()) {
            if (allowedIds == null || allowedIds.contains(output.itemId())) {
                testAuthoritativeOutput(ingredient, output, accepted, budget);
            }
        }
        if (allowedIds != null) {
            for (ResourceLocation id : allowedIds) {
                var coProducts = graph.coProductsByItem().get(id);
                if (coProducts != null) {
                    for (var output : coProducts) testAuthoritativeOutput(ingredient, output, accepted, budget);
                }
            }
        } else {
            for (var coProducts : graph.coProductsByItem().values()) {
                for (var output : coProducts) testAuthoritativeOutput(ingredient, output, accepted, budget);
            }
        }
        for (var node : graph.frozenVariants()) {
            for (var output : node.guaranteedOutputs().keySet()) {
                if (allowedIds == null || allowedIds.contains(output.itemId())) {
                    testAuthoritativeOutput(ingredient, output, accepted, budget);
                }
            }
        }
    }

    private static void testAuthoritativeOutput(Ingredient ingredient, MaterialRef output,
                                                Set<MaterialRef> accepted, Budget budget) {
        budget.check();
        if (!output.isItem() || output.runtimeNbt() || output.constrainedNbt() || accepted.contains(output)) return;
        if (IngredientMatcher.test(ingredient, PurePlanGraphAdapter.displayStack(output))) accepted.add(output);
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
            PlanningPreferences preferences, StockSnapshot sources, Budget budget, boolean preview) {
        budget.check();
        if (budget.states <= 0) throw new CraftingPlanningLimitException("材料规划搜索超限");
        var result = PureRecipePlanner.resolveWithSourceStock(graph, stock, roots, budget.maxSteps,
                budget.states, budget.config.maxMemoizedFailures(), budget.deadline, Set.of(), forced, preferences, preview, sources);
        budget.states -= Math.max(1, result.expandedStates());
        if (result.status() == PureRecipePlanner.Status.TIME_LIMIT) throw new CraftingPlanningTimeoutException();
        if (result.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN)
            throw new CraftingPlanningLimitException("材料规划搜索超限");
        return result;
    }

    private static CraftPlanGraph missingRoots(CraftPlanGraph graph, List<ScaledIngredientSpec> specs,
                                               long[] counts, List<IngredientRef> frozenRoots) {
        var secured = graph.rootDemands().iterator();
        List<RootDemand> roots = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) {
            var spec = specs.get(i);
            var root = counts[i] == 0 ? null : secured.next();
            ItemStack display;
            if (root != null) {
                display = root.displayHint();
            } else if (spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate predicate
                    && predicate.candidateItemTypes() == null
                    && i < frozenRoots.size() && frozenRoots.get(i) != null
                    && !frozenRoots.get(i).alternatives().isEmpty()) {
                display = PurePlanGraphAdapter.displayStack(frozenRoots.get(i).alternatives().get(0));
            } else {
                display = PlanGraphProjection.pendingRoot(
                        spec.ingredient(), spec.count(), spec.role()).display();
            }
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

    public static final class UnsupportedInput extends IllegalArgumentException {}

    private static final class Budget {
        public final CraftingPlanningConfig config;
        public final int maxSteps = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS);
        public final long deadline;
        public int states;

        public Budget(CraftingPlanningConfig config, int timeoutMs) {
            this.config = config;
            this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs > 0 ? timeoutMs : config.pureTimeoutMs());
            this.states = config.maxSearchStates();
        }

        public void check() {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("材料规划已取消");
            if (System.nanoTime() >= deadline) throw new CraftingPlanningTimeoutException();
        }

        public void checkRevision(long revision) {
            check();
            if (!CraftPlanningRevision.isCurrent(revision)) throw new CancellationException("配方代际已改变");
        }
    }
}
