package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PurePlanningCoverage;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 校验冻结请求，归类规划证据与执行准入结果。 */
public final class CraftPlanDecisionRules {
    private CraftPlanDecisionRules() {}

    static boolean canExecuteCachedPlan(PlanResponse plan,
                                        @Nullable CraftPlanGraph resolvedGraph) {
        if (!plan.canConfirmExecution()) return false;
        if (plan.success()) return true;
        // 机器租用只影响即时可用性，完整计划可交给调度器等待；执行前仍须复验库存和绑定。
        return resolvedGraph != null
                && resolvedGraph.unresolvedDemands().isEmpty()
                && resolvedGraph.rootDemands().stream()
                        .allMatch(root -> root.unresolvedQuantity() == 0);
    }

    enum FrozenPlanAssessment {
        UNFROZEN_CONTEXT, FORCED_RECIPE_UNPROJECTED, TARGET_NOT_PROJECTED, UNPROJECTED_DEPENDENCY,
        COVERAGE_UNCERTAIN, BINDING_BLOCKED_DEPENDENCY, FEASIBLE, PROVEN_INFEASIBLE,
        BUDGET_EXHAUSTED, SEARCH_UNAVAILABLE, NO_FROZEN_SUPPLY;

        boolean usable() {
            return this == FEASIBLE || this == PROVEN_INFEASIBLE;
        }
    }

    /** 冻结失败时返回明确原因。 */
    @Nullable
    static FrozenPlanAssessment unfrozenRequest(boolean unfrozenContext,
                                                boolean forcedRecipesProjected, boolean targetProjected) {
        if (unfrozenContext) return FrozenPlanAssessment.UNFROZEN_CONTEXT;
        if (!forcedRecipesProjected) return FrozenPlanAssessment.FORCED_RECIPE_UNPROJECTED;
        if (!targetProjected) return FrozenPlanAssessment.TARGET_NOT_PROJECTED;
        return null;
    }

    static FrozenPlanAssessment assessFrozenPlan(PlanningSnapshot snapshot, boolean hasMaterialLocks,
                                         boolean forcedRecipesProjected,
                                         PureDemandTreeInspector.Result inspection,
                                         @Nullable PureRecipePlanner.Result result,
                                         PurePlanningCoverage.Probe coverage,
                                         boolean targetUsesReusableCatalyst) {
        FrozenPlanAssessment ineligible = unfrozenRequest(snapshot.mainThreadOnly(),
                forcedRecipesProjected,
                inspection.status() != PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED);
        if (ineligible != null) return ineligible;
        // 成功材料流已给出实际供给；未使用的目录缺口不能否定该证明。
        if (result != null && result.feasible()) return FrozenPlanAssessment.FEASIBLE;
        var target = snapshot.recipeGraph().recipesById().get(snapshot.recipeId());
        if (hasMaterialLocks && result != null
                && (result.feasibility() != PureRecipePlanner.Feasibility.INFEASIBLE
                    || coverage.status() != PurePlanningCoverage.Status.GAP
                    || coverage.uncovered() == null
                    || !missingTouchesOutputSet(result.missing(), Set.of(coverage.uncovered().itemId())))) {
            return assessSearchResult(result);
        }
        if (result != null && target != null && target.hasInputTransitions()) {
            if (result.feasibility() != PureRecipePlanner.Feasibility.INFEASIBLE
                    || coverage.status() == PurePlanningCoverage.Status.COMPLETE
                    || coverage.status() == PurePlanningCoverage.Status.NOT_CHECKED) return assessSearchResult(result);
        }
        if (result == null && coverage.noSupply() != null) return FrozenPlanAssessment.NO_FROZEN_SUPPLY;
        if (result != null && (snapshot.extensionPlanning() || targetUsesReusableCatalyst
                || inspection.catalystRouteAvailable())) {
            // 外部报价与催化剂可能改变供给；只归因于影响实际缺口的覆盖问题。
            if (result.feasibility() != PureRecipePlanner.Feasibility.INFEASIBLE) {
                return assessSearchResult(result);
            }
            if (isBindingBlockedShortage(result, snapshot.bindingBlockedOutputIds())) {
                return FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY;
            }
            if (coverage.status() == PurePlanningCoverage.Status.GAP && coverage.uncovered() != null
                    && missingTouchesOutputSet(result.missing(), Set.of(coverage.uncovered().itemId()))) {
                return FrozenPlanAssessment.UNPROJECTED_DEPENDENCY;
            }
            return assessSearchResult(result);
        }
        if (!inspection.supportsSearchWithoutExtraEvidence()) return FrozenPlanAssessment.UNPROJECTED_DEPENDENCY;
        if (result == null) return FrozenPlanAssessment.SEARCH_UNAVAILABLE;
        // 失败时区分覆盖缺口与探测预算耗尽。
        if (coverage.status() == PurePlanningCoverage.Status.GAP) {
            return FrozenPlanAssessment.UNPROJECTED_DEPENDENCY;
        }
        if (coverage.status() == PurePlanningCoverage.Status.UNCERTAIN) {
            return FrozenPlanAssessment.COVERAGE_UNCERTAIN;
        }
        if (isBindingBlockedShortage(result, snapshot.bindingBlockedOutputIds())) {
            return FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY;
        }
        if (result.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN) {
            return FrozenPlanAssessment.BUDGET_EXHAUSTED;
        }
        return FrozenPlanAssessment.PROVEN_INFEASIBLE;
    }

    static FrozenPlanAssessment assessSearchResult(PureRecipePlanner.Result result) {
        return switch (result.feasibility()) {
            case FEASIBLE -> FrozenPlanAssessment.FEASIBLE;
            case INFEASIBLE -> FrozenPlanAssessment.PROVEN_INFEASIBLE;
            case UNKNOWN -> FrozenPlanAssessment.BUDGET_EXHAUSTED;
        };
    }

    static boolean hasNbtMismatch(Map<IngredientKey, PlanResponse.Availability> materials,
                                  Map<Item, ? extends Number> itemAvailable) {
        for (Map.Entry<IngredientKey, PlanResponse.Availability> entry : materials.entrySet()) {
            PlanResponse.Availability availability = entry.getValue();
            ItemStack display = entry.getKey().stack(1);
            if (availability.missingCount() == 0 || !display.hasTag()
                    || FluidTokenItem.isToken(display)) {
                continue;
            }
            if (itemCount(itemAvailable, entry.getKey().item())
                    >= (long) availability.available() + availability.missingCount()) {
                return true;
            }
        }
        return false;
    }

    static String purePlanningFailureKey(PureRecipePlanner.Result result,
                                         Map<StackKey, ? extends Number> availableItems) {
        if (result.status() == PureRecipePlanner.Status.TIME_LIMIT
                || result.status() == PureRecipePlanner.Status.SEARCH_LIMIT
                || result.status() == PureRecipePlanner.Status.STEP_LIMIT) {
            return "rsi.plan.failure.complexity_limit";
        }
        return hasPureNbtMismatch(result.missing(), availableItems)
                ? "rsi.plan.failure.nbt_mismatch"
                : "rsi.plan.failure.missing_materials";
    }

    static String boundedPreviewFailureKey(PureRecipePlanner.Result result) {
        return result.status() == PureRecipePlanner.Status.TIME_LIMIT
                ? "rsi.plan.failure.planning_timeout"
                : "rsi.plan.failure.complexity_limit";
    }

    static String summarizePureDemands(List<ImmutableRecipeGraph.IngredientRef> demands) {
        if (demands == null || demands.isEmpty()) return "[]";
        final int maxDemands = 4;
        final int maxItems = 3;
        List<String> summaries = new ArrayList<>();
        for (int i = 0; i < Math.min(maxDemands, demands.size()); i++) {
            ImmutableRecipeGraph.IngredientRef demand = demands.get(i);
            if (demand == null) continue;
            List<String> items = demand.alternatives().stream()
                    .map(ImmutableRecipeGraph.MaterialRef::itemId)
                    .distinct()
                    .limit(maxItems)
                    .map(ResourceLocation::toString)
                    .toList();
            summaries.add("{items=" + items + ", count=" + demand.count()
                    + ", mode=" + demand.nbtMatchMode() + ", role=" + demand.role()
                    + ", alternatives=" + demand.alternatives().size() + '}');
        }
        if (demands.size() > maxDemands) {
            summaries.add("... +" + (demands.size() - maxDemands) + " demands");
        }
        return summaries.toString();
    }

    static boolean missingTouchesBlockedOutput(
            List<ImmutableRecipeGraph.IngredientRef> missing,
            Set<ResourceLocation> blockedOutputIds) {
        return missingTouchesOutputSet(missing, blockedOutputIds);
    }

    static boolean missingTouchesOutputSet(
            List<ImmutableRecipeGraph.IngredientRef> missing,
            Set<ResourceLocation> outputIds) {
        if (missing == null || missing.isEmpty() || outputIds == null
                || outputIds.isEmpty()) {
            return false;
        }
        return missing.stream().anyMatch(demand -> !demand.alternatives().isEmpty()
                && demand.alternatives().stream().allMatch(material ->
                outputIds.contains(material.itemId())));
    }

    static boolean allMissingRequireBlockedOutput(
            List<ImmutableRecipeGraph.IngredientRef> missing,
            Set<ResourceLocation> blockedOutputIds) {
        if (missing == null || missing.isEmpty() || blockedOutputIds == null
                || blockedOutputIds.isEmpty()) {
            return false;
        }
        return missing.stream().allMatch(demand -> demand != null
                && !demand.alternatives().isEmpty()
                && demand.alternatives().stream().allMatch(material ->
                blockedOutputIds.contains(material.itemId())));
    }

    static boolean isBindingBlockedShortage(
            PureRecipePlanner.Result result,
            Set<ResourceLocation> blockedOutputIds) {
        return result != null
                && result.feasibility() == PureRecipePlanner.Feasibility.INFEASIBLE
                && allMissingRequireBlockedOutput(result.missing(), blockedOutputIds);
    }

    static boolean hasPureNbtMismatch(
            List<ImmutableRecipeGraph.IngredientRef> missing,
            Map<StackKey, ? extends Number> availableItems) {
        if (missing == null || missing.isEmpty() || availableItems == null
                || availableItems.isEmpty()) {
            return false;
        }

        Map<ImmutableRecipeGraph.MaterialRef, Long> projected =
                ImmutableRecipeGraphProjector.projectAvailability(availableItems);
        for (ImmutableRecipeGraph.IngredientRef demand : missing) {
            if (!demand.mixedModes() && demand.nbtMatchMode() == ImmutableRecipeGraph.NbtMatchMode.ANY) continue;
            Set<ResourceLocation> itemIds = demand.alternatives().stream()
                    .map(ImmutableRecipeGraph.MaterialRef::itemId)
                    .collect(Collectors.toSet());
            long sameItemStock = projected.entrySet().stream()
                    .filter(entry -> itemIds.contains(entry.getKey().itemId())
                            && !FluidTokenItem.isToken(new ItemStack(
                                    BuiltInRegistries.ITEM.get(entry.getKey().itemId()))))
                    .mapToLong(Map.Entry::getValue)
                    .sum();
            if (sameItemStock >= demand.count()) return true;
        }
        return false;
    }

    static boolean canUsePrecomputedPlan(@Nullable PureRecipePlanner.Result result) {
        return result != null && result.feasible();
    }

    static boolean hasCyclicPureFailure(@Nullable PureRecipePlanner.Result result) {
        return result != null
                && result.feasibility() == PureRecipePlanner.Feasibility.INFEASIBLE
                && result.failureReason() == PureRecipePlanner.FailureReason.CYCLE;
    }

    static boolean canOpenBoundedMissingPlan(
            @Nullable PureRecipePlanner.Result plan,
            PureDemandTreeInspector.Result demandTree) {
        return plan != null
                && plan.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN
                && ((demandTree.status() == PureDemandTreeInspector.Status.MISSING_MATERIALS
                        && demandTree.unresolved() != null)
                    || (plan.status() == PureRecipePlanner.Status.TIME_LIMIT
                        && !plan.steps().isEmpty()
                        && !plan.missing().isEmpty()));
    }

    static boolean matchesAsyncRequest(
            PlanningSnapshot snapshot, UUID playerId, ResourceLocation recipeId,
            long requestGeneration, Map<ResourceLocation, ResourceLocation> forcedRecipes) {
        return matchesAsyncRequest(snapshot, playerId, recipeId, requestGeneration,
                forcedRecipes, PlanningPreferences.empty());
    }

    static boolean matchesAsyncRequest(
            PlanningSnapshot snapshot, UUID playerId, ResourceLocation recipeId,
            long requestGeneration, Map<ResourceLocation, ResourceLocation> forcedRecipes,
            PlanningPreferences preferences) {
        return snapshot.playerId().equals(playerId)
                && snapshot.recipeId().equals(recipeId)
                && snapshot.requestGeneration() == requestGeneration
                && snapshot.forcedRecipes().equals(forcedRecipes)
                && snapshot.preferences().equals(preferences);
    }

    private static long itemCount(Map<Item, ? extends Number> counts, Item item) {
        Number count = counts.get(item);
        return count == null ? 0L : count.longValue();
    }
}
