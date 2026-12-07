package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** 同步手动流程共用工作台材料前缀；执行仍在调用栈内完成。 */
final class ImmediateWorkbenchPlanning {
    private ImmediateWorkbenchPlanning() {}

    static List<ResolutionStep> plan(Level level, List<ImmutableRecipeGraph.IngredientRef> inputs,
                                     Map<StackKey, Long> available, List<String> missing) {
        if (inputs.isEmpty()) return List.of();
        long revision = CraftPlanningRevision.current();
        var config = CraftingPlanningConfig.load();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.pureTimeoutMs());
        var published = ImmutableRecipeGraphProjector.capture(level);
        var generic = published.recipesByOutput().entrySet().stream()
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().stream()
                        .filter(node -> ModType.GENERIC.id().equals(node.modTypeId())).toList()))
                .filter(entry -> !entry.getValue().isEmpty())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        var result = PureRecipePlanner.resolveConfigured(new ImmutableRecipeGraph(generic),
                ImmutableRecipeGraphProjector.projectAvailability(available), inputs,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_MAX_STEPS),
                config.maxSearchStates(), config.maxMemoizedFailures(), deadline, Map.of(), PlanningPreferences.empty());
        if (!CraftPlanningRevision.isCurrent(revision)) throw new CancellationException();
        if (result.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN) throw new CraftingPlanningTimeoutException();
        if (!result.feasible()) {
            result.missing().forEach(input -> missing.add(CraftingText.missingMaterialKey(input.alternatives().get(0).itemId())));
            if (missing.isEmpty()) missing.add("rsi.plan.failure.missing_materials");
            return List.of();
        }
        return ExecutionEquivalence.projectFlatSteps(PurePlanGraphAdapter.toOutputGraph(result, available));
    }

    static List<ResolutionStep> planStacks(Level level, List<ItemStack> needed,
                                           Map<StackKey, Long> available, List<String> missing) {
        var inputs = needed.stream().filter(stack -> !stack.isEmpty()).map(stack ->
                ImmutableRecipeGraphProjector.projectMaterialPredicate(
                        RecipeIngredients.ingredientOf(stack, stack.hasTag())).withCount(stack.getCount())).toList();
        return plan(level, inputs, available, missing);
    }
}
