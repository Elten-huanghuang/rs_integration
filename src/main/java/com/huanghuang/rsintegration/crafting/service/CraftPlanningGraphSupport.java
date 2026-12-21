package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 规划图作用域裁剪、机器绑定过滤、槽位冻结与失败提示共享逻辑。
 * 位于各规划/执行服务之下，消除 batch 层服务之间的互相回指。
 */
public final class CraftPlanningGraphSupport {
    private CraftPlanningGraphSupport() {}

    public static final class UnsupportedSlotInput extends IllegalArgumentException {}

    @Nullable
    public static Function<ResourceLocation, List<RecipeNode>> stockDependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> available,
            DynamicTargetRecipeProvider.CaptureBudget budget) {
        return stockDependencyLookup(player, available, budget, false);
    }

    @Nullable
    public static Function<ResourceLocation, List<RecipeNode>> stockDependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> available,
            DynamicTargetRecipeProvider.CaptureBudget budget, boolean preview) {
        return !preview && (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()
                || !CraftExecutionPolicy.allowsMachineDependencies()) ? null
                : DynamicTargetRecipeProvider.dependencyLookup(player, available, budget);
    }

    public static ImmutableRecipeGraph captureStockDependencies(ServerPlayer player, ImmutableRecipeGraph graph,
            ResourceLocation recipeId, Map<StackKey, Long> available, boolean preview) {
        if (!graph.recipesById().containsKey(recipeId)) return graph;
        var lookup = stockDependencyLookup(player, available,
                new DynamicTargetRecipeProvider.CaptureBudget(), preview);
        return lookup == null ? graph
                : ImmutableRecipeGraphProjector.captureRequestDependencies(graph, recipeId, lookup);
    }

    public static BindingAwareGraph scopedBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            boolean inferMode) {
        return scopedBindingAwareGraph(player, graph, targetRecipeId, inferMode, false);
    }

    public static BindingAwareGraph scopedBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            boolean inferMode, boolean preview) {
        return scopedBindingAwareGraph(player, graph, targetRecipeId, inferMode, preview, false);
    }

    public static BindingAwareGraph scopedBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            boolean inferMode, boolean preview, boolean skipRootResolution) {
        ImmutableRecipeGraph scoped =
                ImmutableRecipeGraphProjector.restrictToDependencies(graph, targetRecipeId);
        if (scoped.recipesById().values().stream().noneMatch(
                CraftPlanningGraphSupport::hasContextualInputs)) {
            return bindingAwareGraph(player, scoped, targetRecipeId, preview, skipRootResolution);
        }
        Set<ResourceLocation> unsupported = new HashSet<>();
        ImmutableRecipeGraph contextual =
                ImmutableRecipeGraphProjector.captureContextualDependencies(
                        graph, targetRecipeId, node -> {
                            if (!hasContextualInputs(node)) return null;
                            Recipe<?> recipe = CraftRecipeResolver.resolve(
                                    player.serverLevel(), node.recipeId());
                            if (recipe == null) return null;
                            List<IngredientSpec> declared =
                                    CraftIngredientPlanMath.extractSingleOperationRecursiveIngredientSpecs(recipe);
                            if (declared == null || declared.isEmpty()) return null;
                            List<IngredientSpec> current =
                                    RecipeIngredients.applyPlanningIngredientContext(
                                            recipe, player, declared,
                                            inferMode && node.recipeId().equals(targetRecipeId));
                            if (current == null || current.equals(declared)) return null;
                            List<ImmutableRecipeGraph.IngredientRef> inputs = new ArrayList<>();
                            for (IngredientSpec spec : current) {
                                if (spec.isEmpty()) continue;
                                ImmutableRecipeGraph.IngredientRef input =
                                        ImmutableRecipeGraphProjector.projectIngredient(spec);
                                if (input == null) {
                                    unsupported.add(node.recipeId());
                                    return null;
                                }
                                inputs.add(input);
                            }
                            return List.copyOf(inputs);
                        });
        BindingAwareGraph filtered = bindingAwareGraph(player, contextual, targetRecipeId, preview,
                skipRootResolution);
        boolean requiresTyped = unsupported.stream()
                .anyMatch(filtered.graph().recipesById()::containsKey);
        return filtered.withGraph(filtered.graph(), requiresTyped);
    }

    public static BindingAwareGraph bindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation rootId, boolean preview) {
        return bindingAwareGraph(player, graph, rootId, preview, false);
    }

    private static BindingAwareGraph bindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation rootId, boolean preview,
            boolean skipRootResolution) {
        PreviewBindingCapture capture = bindingCapture(player, graph, false, rootId, preview,
                skipRootResolution);
        capture.advance(() -> true);
        return capture.result();
    }

    public static PreviewBindingCapture bindingCapture(
            ServerPlayer player, ImmutableRecipeGraph graph, boolean requireIdleMachine,
            @Nullable ResourceLocation rootId, boolean preview) {
        return bindingCapture(player, graph, requireIdleMachine, rootId, preview, false);
    }

    private static PreviewBindingCapture bindingCapture(
            ServerPlayer player, ImmutableRecipeGraph graph, boolean requireIdleMachine,
            @Nullable ResourceLocation rootId, boolean preview, boolean skipRootResolution) {
        boolean restrictIntermediates = !preview && !CraftExecutionPolicy.allowsMachineDependencies();
        Map<ResourceLocation, Optional<Recipe<?>>> recipes = new HashMap<>();
        Function<ResourceLocation, Recipe<?>> resolve = recipeId ->
                recipes.computeIfAbsent(recipeId,
                        id -> Optional.ofNullable(
                                CraftRecipeResolver.resolve(player.serverLevel(), id)))
                        .orElse(null);
        return new PreviewBindingCapture(graph, node -> {
            if (skipRootResolution && node.recipeId().equals(rootId)) return true;
            if (restrictIntermediates && !node.recipeId().equals(rootId)
                    && !ModType.GENERIC.id().equals(node.modTypeId())) return false;
            Recipe<?> recipe = resolve.apply(node.recipeId());
            if (recipe == null || CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, recipe)) {
                return true;
            }
            // 仅在预览所选目标时保留能解释阻塞原因的配方；依赖搜索和执行仍须通过准入。
            if (!preview || !node.recipeId().equals(rootId)) return false;
            var check = CraftPrerequisiteChecks.SERVER.preview(node.modTypeId(),
                    new CraftPrerequisiteChecks.Binding(player, recipe, null, null, null), List.of());
            return check.blocked() && !check.warnings().isEmpty();
        }, node -> {
            if (skipRootResolution && node.recipeId().equals(rootId)) return true;
            ModType type = ModType.byId(node.modTypeId());
            if (!CraftExecutionPolicy.requiresBoundMachine(type)) return true;
            Recipe<?> recipe = resolve.apply(node.recipeId());
            if (recipe == null
                    || !CraftExecutionPolicy.requiresBoundMachine(recipe, type)
                    || CraftExecutionPolicy.isSmithingRecipe(recipe)) {
                return true;
            }
            return requireIdleMachine
                    ? CraftMachineBindingSupport.hasIdleBindingForExecutionType(
                    player, recipe, type)
                    : CraftMachineBindingSupport.hasBindingForExecutionType(
                    player, recipe, type);
        });
    }

    public static BindingAwareGraph consumerBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph) {
        var capture = bindingCapture(player, graph, true, null, false);
        capture.advance(() -> true);
        return capture.result();
    }

    public static BindingAwareGraph filterRecipeGraph(
            ImmutableRecipeGraph graph, Predicate<ImmutableRecipeGraph.RecipeNode> allowed) {
        Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> filtered =
                new LinkedHashMap<>();
        Set<ResourceLocation> blockedOutputs = new LinkedHashSet<>();
        graph.recipesByOutput().forEach((output, candidates) -> {
            List<ImmutableRecipeGraph.RecipeNode> usable = candidates.stream()
                    .filter(allowed).toList();
            if (!usable.isEmpty()) {
                filtered.put(output, usable);
            } else if (!candidates.isEmpty()) {
                blockedOutputs.add(output.itemId());
            }
        });
        return new BindingAwareGraph(new ImmutableRecipeGraph(filtered),
                Set.copyOf(blockedOutputs));
    }

    public static BindingAwareGraph filterRecipeGraph(
            ImmutableRecipeGraph graph,
            Predicate<ImmutableRecipeGraph.RecipeNode> runtimeAvailable,
            Predicate<ImmutableRecipeGraph.RecipeNode> machineAvailable) {
        Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> filtered =
                null;
        Set<ResourceLocation> blockedOutputs = new LinkedHashSet<>();
        for (var entry : graph.recipesByOutput().entrySet()) {
            List<ImmutableRecipeGraph.RecipeNode> candidates = entry.getValue();
            List<ImmutableRecipeGraph.RecipeNode> usable = null;
            boolean hasRuntimeCandidate = false;
            for (int i = 0; i < candidates.size(); i++) {
                ImmutableRecipeGraph.RecipeNode candidate = candidates.get(i);
                boolean runtimeAllowed = runtimeAvailable.test(candidate);
                hasRuntimeCandidate |= runtimeAllowed;
                boolean allowed = runtimeAllowed && machineAvailable.test(candidate);
                if (!allowed && usable == null) {
                    usable = new ArrayList<>(candidates.size());
                    usable.addAll(candidates.subList(0, i));
                } else if (allowed && usable != null) {
                    usable.add(candidate);
                }
            }
            if (usable == null) continue;
            if (filtered == null) filtered = new LinkedHashMap<>(graph.recipesByOutput());
            if (!usable.isEmpty()) {
                filtered.put(entry.getKey(), List.copyOf(usable));
            } else {
                filtered.remove(entry.getKey());
                if (hasRuntimeCandidate) blockedOutputs.add(entry.getKey().itemId());
            }
        }
        if (filtered == null) return new BindingAwareGraph(graph, Set.of());
        filtered.values().removeIf(List::isEmpty);
        return new BindingAwareGraph(new ImmutableRecipeGraph(filtered),
                Set.copyOf(blockedOutputs));
    }

    public static boolean hasContextualInputs(ImmutableRecipeGraph.RecipeNode node) {
        return ModIds.ID_EMBERS_STAMPER.equals(node.modTypeId())
                || ModIds.ID_EMBERS_ALCHEMY.equals(node.modTypeId());
    }

    public static ImmutableRecipeGraph selectMachineRoot(
            ImmutableRecipeGraph graph, ResourceLocation recipeId, String machineType) {
        RecipeNode indexed = graph.recipesById().get(recipeId);
        if (indexed != null && machineType.equals(indexed.modTypeId())) return graph;
        for (List<RecipeNode> candidates : graph.recipesByOutput().values()) {
            for (RecipeNode candidate : candidates) {
                if (recipeId.equals(candidate.recipeId()) && machineType.equals(candidate.modTypeId())) {
                    var roots = new HashMap<>(graph.recipesById());
                    roots.put(recipeId, candidate);
                    return new ImmutableRecipeGraph(graph.recipesByOutput(), roots, graph.coProductsByItem(),
                            true, graph.frozenVariants());
                }
            }
        }
        return graph;
    }

    public static BindingAwareGraph captureSlotTarget(
            ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs, int repeatCount,
            boolean inferMode, boolean allowDependencies, Map<String, ItemStack> locks,
            @Nullable ItemStack selectedOutput, Map<StackKey, Long> available) {
        return captureSlotTarget(player, recipe, specs, repeatCount, inferMode, allowDependencies,
                locks, selectedOutput, available, false);
    }

    public static BindingAwareGraph captureSlotTarget(
            ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs, int repeatCount,
            boolean inferMode, boolean allowDependencies, Map<String, ItemStack> locks,
            @Nullable ItemStack selectedOutput, Map<StackKey, Long> available, boolean preview) {
        var graph = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        var indexed = graph.recipesById().get(recipe.getId());
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (indexed == null || handler == null) return new BindingAwareGraph(
                new ImmutableRecipeGraph(Map.of()), Set.of(), false);
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        var lookup = allowDependencies ? stockDependencyLookup(player, available, budget, preview) : null;
        if (handler.requiresFrozenPlanningRoot(recipe, selectedOutput)) {
            if (selectedOutput != null && !selectedOutput.isEmpty()) {
                var output = ImmutableRecipeGraphProjector.material(selectedOutput, true);
                indexed = graph.recipesByOutput().getOrDefault(output, List.of()).stream()
                        .filter(node -> node.recipeId().equals(recipe.getId())).findFirst()
                        .orElseThrow(UnsupportedSlotInput::new);
            }
            if (!allowDependencies) graph = new ImmutableRecipeGraph(Map.of());
            var selected = ImmutableRecipeGraphProjector.captureDynamicTarget(
                    graph, indexed, List.of(), budget, lookup);
            var scoped = scopedBindingAwareGraph(
                    player, selected, recipe.getId(), inferMode, preview);
            return scoped.withGraph(
                    LockedRecipeProjection.freeze(player, scoped.graph(), recipe.getId(), false, locks),
                    scoped.hasUnfrozenInputs());
        }
        var inputs = new ArrayList<ImmutableRecipeGraph.IngredientRef>();
        for (var spec : specs) {
            budget.checkpoint();
            if (spec.isEmpty()) continue;
            int divisor = spec.role() == DemandRole.CATALYST ? 1 : Math.max(1, repeatCount);
            if (spec.count() % divisor != 0L) {
                return new BindingAwareGraph(
                        new ImmutableRecipeGraph(Map.of()), Set.of(), false);
            }
            var input = ImmutableRecipeGraphProjector.projectIngredient(
                    new ScaledIngredientSpec(spec.ingredient(), spec.count() / divisor, spec.consumption()));
            if (input == null) return new BindingAwareGraph(
                    new ImmutableRecipeGraph(Map.of()), Set.of(), false);
            inputs.add(input);
        }
        if (inputs.size() != indexed.inputs().size()) return new BindingAwareGraph(
                new ImmutableRecipeGraph(Map.of()), Set.of(), false);
        RecipeNode root = indexed.withOutputAndInputs(indexed.output(), inputs)
                .withSlotBindings(handler.machineSlotBindings(recipe));
        if (!allowDependencies) graph = new ImmutableRecipeGraph(Map.of());
        graph = ImmutableRecipeGraphProjector.captureDynamicTarget(graph, root, List.of(), budget, lookup);
        var scoped = scopedBindingAwareGraph(
                player, graph, recipe.getId(), inferMode, preview);
        budget.checkpointTraversal();
        return withLockedDependencies(player, scoped, recipe.getId(), locks);
    }

    public static BindingAwareGraph withLockedDependencies(
            ServerPlayer player, BindingAwareGraph scoped,
            ResourceLocation id, Map<String, ItemStack> locks) {
        var frozen = LockedRecipeProjection.freeze(player, scoped.graph(), id, true, locks);
        if (!frozen.requestLocal()) {
            frozen = new ImmutableRecipeGraph(frozen.recipesByOutput(), frozen.recipesById(),
                    frozen.coProductsByItem(), true, frozen.frozenVariants());
        }
        return scoped.withGraph(frozen, scoped.hasUnfrozenInputs());
    }

    public static Map<IngredientKey, PlanResponse.Availability> directMaterialView(
            DirectMaterialAllocator.Result allocation,
            Map<StackKey, Long> available) {
        Map<IngredientKey, Long> needed = new LinkedHashMap<>();
        Map<IngredientKey, Long> stored = new LinkedHashMap<>();
        for (DirectMaterialAllocator.Allocation fragment : allocation.allocations()) {
            IngredientKey key = IngredientKey.of(fragment.material().toStack());
            needed.merge(key, fragment.count(), SaturatingLongMath::add);
        }
        for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            IngredientKey key = IngredientKey.of(entry.getKey().toStack());
            if (needed.containsKey(key)) {
                stored.merge(key, entry.getValue(), SaturatingLongMath::add);
            }
        }
        Map<IngredientKey, PlanResponse.Availability> result = new LinkedHashMap<>();
        needed.forEach((key, count) -> result.put(key,
                new PlanResponse.Availability(
                        count, stored.getOrDefault(key, 0L))));
        return result;
    }

    public static void sendPurePlanningFailure(
            ServerPlayer player,
            PureRecipePlanner.Result result,
            Map<StackKey, ? extends Number> availableItems,
            Set<ResourceLocation> blockedOutputIds) {
        String key = CraftPlanDecisionRules.allMissingRequireBlockedOutput(
                result.missing(), blockedOutputIds)
                ? "rsi.plan.failure.no_bound_machine"
                : CraftPlanDecisionRules.purePlanningFailureKey(result, availableItems);
        if (!"rsi.plan.failure.missing_materials".equals(key)) {
            CraftChatNotifier.sendError(player, key);
            return;
        }
        Component details =
                CraftFailureMessages.pureMissingSummary(result.missing());
        CraftChatNotifier.sendError(player, "rsi.generic.error.missing_materials", details);
    }

    public static ModType modTypeForCachedExecution(Recipe<?> recipe) {
        ModRecipeHandler claimed = ModRecipeHandlers.claimFor(recipe).winner();
        return modTypeForCachedExecution(
                claimed == null ? null : claimed.modType(recipe),
                ModType.classifyRecipe(recipe));
    }

    public static ModType modTypeForCachedExecution(
            @Nullable ModType claimedType, @Nullable ModType type) {
        ModType vanillaFamily = CraftMachineBindingSupport.preferVanillaFamilyType(
                claimedType, type, false);
        ModType resolved = CraftMachineBindingSupport.preferSpecificExecutionType(
                vanillaFamily, type, false);
        return resolved == null ? ModType.GENERIC : resolved;
    }
}
