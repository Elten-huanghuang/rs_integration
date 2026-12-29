package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.feature.pattern.PatternCertifiedGraph;
import com.huanghuang.rsintegration.feature.pattern.PatternDemandGroups;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

import javax.annotation.Nullable;
import java.util.List;

/** 仅在实际批准的普通工作台与同网范围内冻结候选图，普通预览仍使用原生只读报告。 */
final class PatternPreviewGraph {
    private static final MaterialSourceSelection NETWORK_ONLY = new MaterialSourceSelection(false, true, false);

    private PatternPreviewGraph() {}

    private static boolean mayPrepare(ServerPlayer player, PlanningSnapshot snapshot,
                                      PatternDemandGroups.Grouping grouping, boolean maximumProbe) {
        return !maximumProbe && snapshot.requestGeneration() > 0 && PatternExecutionGate.enabled(player)
                && NETWORK_ONLY.equals(snapshot.preferences().materialSources())
                && snapshot.forcedRecipes().isEmpty() && !snapshot.extensionPlanning()
                && snapshot.extensionStock().isEmpty()
                && !grouping.groups().isEmpty() && grouping.groups().size() <= PatternPreviewRuntime.MAX_GROUPS
                && !grouping.overflowed() && grouping.unverified().isEmpty();
    }

    @Nullable
    static CraftPlanGraph root(ServerPlayer player, PlanningSnapshot snapshot, PatternDemandGroups.Grouping grouping,
                               PureRecipePlanner.Result result, boolean maximumProbe) {
        if (!mayPrepare(player, snapshot, grouping, maximumProbe)) return null;
        try {
            var graph = PatternCertifiedGraph.prepare(result, snapshot.searchAvailability(), grouping, null);
            return PatternGraphBudget.supports(graph) ? graph : null;
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            return null;
        }
    }

    @Nullable
    static CraftPlanGraph terminal(ServerPlayer player, PlanningSnapshot snapshot,
                                   PatternDemandGroups.Grouping grouping, PureRecipePlanner.Result result,
                                   Recipe<?> recipe, List<ScaledIngredientSpec> inputs, ItemStack output, int repeat,
                                   boolean maximumProbe) {
        if (!mayPrepare(player, snapshot, grouping, maximumProbe)
                || recipe.getClass() != ShapedRecipe.class && recipe.getClass() != ShapelessRecipe.class
                || !"minecraft".equals(recipe.getId().getNamespace())
                || result.materialFlow() == null) return null;
        try {
            boolean outputFlow = result.materialFlow().outputTarget();
            CraftPlanGraph graph = PatternCertifiedGraph.prepare(result, snapshot.searchAvailability(), grouping,
                    outputFlow ? null : inputs);
            if (!PatternGraphBudget.supports(graph)) return null;
            if (!outputFlow) {
                if (!CraftTerminalSteps.fitsTerminalNodeLimit(recipe, repeat, graph.nodes().size())) return null;
                graph = CraftTerminalSteps.composePatternTerminal(graph,
                        CraftTerminalSteps.genericTerminalStep(recipe.getId(), repeat), output, player.serverLevel());
            }
            return PatternGraphBudget.supports(graph) ? graph : null;
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            return null;
        }
    }

    static boolean publish(ServerPlayer player, PlanCache.Key key, PlanningSnapshot snapshot,
                           PlanResponse base, @Nullable CraftPlanGraph candidate, PatternPreviewBatch batch,
                           CraftPlanResultDispatcher.Sink sink) {
        if (candidate == null || !PatternExecutionGate.enabled(player)) return false;
        CraftPlanGraph certified;
        PlanResponse ready;
        try {
            certified = PatternCertifiedGraph.certify(candidate, batch);
            if (!PatternGraphBudget.supports(certified)) return false;
            ready = PatternPendingPreview.certifiedResponse(base, batch, PlanGraphProjection.from(certified));
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            return false;
        }
        return PatternConfirmationService.publish(player, key, snapshot, ready, certified, batch, sink);
    }
}
