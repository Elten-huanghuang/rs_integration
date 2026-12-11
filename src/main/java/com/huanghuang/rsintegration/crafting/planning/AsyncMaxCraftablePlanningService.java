package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.plan.MaxCraftableSearch;
import com.huanghuang.rsintegration.crafting.plan.MaxCraftableSearch.Verdict;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.config.CraftingPlanningConfig;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Runs the entire maximum search against one immutable snapshot and one worker task. */
public final class AsyncMaxCraftablePlanningService {
    private final AsyncPlanningCoordinator coordinator;

    AsyncMaxCraftablePlanningService(AsyncPlanningCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    void submit(PlanningSnapshot snapshot, int limit, Executor serverExecutor, int maxSteps,
                int maxSearchStates, int maxMemoizedFailures, int timeoutMs,
                Consumer<CompletedSearch> commit, Consumer<Throwable> rollback) {
        coordinator.submit(snapshot, ignored -> compute(snapshot, limit, maxSteps,
                        maxSearchStates, maxMemoizedFailures, timeoutMs), serverExecutor,
                current -> current.recipeRevision() == snapshot.recipeRevision(),
                commit, rollback);
    }

    static CompletedSearch compute(PlanningSnapshot snapshot, int limit, int maxSteps,
                                   int maxSearchStates, int maxMemoizedFailures) {
        return compute(snapshot, limit, maxSteps, maxSearchStates, maxMemoizedFailures,
                CraftingPlanningConfig.DEFAULT_PURE_TIMEOUT_MS);
    }

    static CompletedSearch compute(PlanningSnapshot snapshot, int limit, int maxSteps,
                                   int maxSearchStates, int maxMemoizedFailures,
                                   int timeoutMs) {
        return PlanningLookupCache.run(() -> computeInScope(snapshot, limit, maxSteps,
                maxSearchStates, maxMemoizedFailures, timeoutMs));
    }

    private static CompletedSearch computeInScope(PlanningSnapshot snapshot, int limit, int maxSteps,
                                                  int maxSearchStates, int maxMemoizedFailures,
                                                  int timeoutMs) {
        PlanningProgressServer.running(snapshot.playerId(), snapshot.requestGeneration(),
                PlanningProgressSnapshot.Phase.SEARCH);
        Map<MaterialRef, Long> stock =
                ImmutableRecipeGraphProjector.projectAvailability(
                        snapshot.availableItems());
        ImmutableRecipeGraph planningGraph = snapshot.recipeGraph();
        RecipeNode target = planningGraph.recipesById().get(snapshot.recipeId());
        if (target == null) return new CompletedSearch(false, 0, null, snapshot);
        MaxCraftableSearch search = new MaxCraftableSearch(limit);
        PureRecipePlanner.Result best = null;
        long deadlineNanos = AsyncPurePlanningService.deadlineAfterMillis(
                System.nanoTime(), timeoutMs);
        OptionalInt probe;
        while ((probe = search.nextProbe()).isPresent()) {
            PlanningThreadContext.throwIfCancelled();
            int count = probe.getAsInt();
            if (target.inputs().stream().anyMatch(input -> input.count() > Long.MAX_VALUE / count)) {
                search.accept(count, Verdict.UNKNOWN);
                break;
            }
            PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                    planningGraph, stock, scale(target.inputs(), count), maxSteps,
                    maxSearchStates, maxMemoizedFailures, deadlineNanos);
            Verdict verdict = switch (result.feasibility()) {
                case FEASIBLE -> Verdict.FEASIBLE;
                case INFEASIBLE -> Verdict.INFEASIBLE;
                case UNKNOWN -> Verdict.UNKNOWN;
            };
            search.accept(count, verdict);
            if (verdict == Verdict.FEASIBLE) best = result;
        }
        if (search.isUnknown()) return new CompletedSearch(false, 0, best, snapshot);
        return new CompletedSearch(true, search.result(), best, snapshot);
    }

    private static List<IngredientRef> scale(List<IngredientRef> roots, int multiplier) {
        return roots.stream().map(root -> root.withCount(
                Math.multiplyExact(root.count(), multiplier))).toList();
    }

    record CompletedSearch(boolean determined, int maximum, PureRecipePlanner.Result plan,
                           PlanningSnapshot snapshot) {}
}
