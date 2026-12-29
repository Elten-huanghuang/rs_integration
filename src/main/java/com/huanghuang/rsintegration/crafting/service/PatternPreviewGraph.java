package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.feature.pattern.PatternCertifiedGraph;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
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
    private PatternPreviewGraph() {}

    private static boolean mayPrepare(ServerPlayer player, PlanningSnapshot snapshot,
                                      PatternDemandGroups.Grouping grouping, PureRecipePlanner.Result result,
                                      boolean maximumProbe) {
        return !maximumProbe && snapshot.requestGeneration() > 0 && PatternExecutionGate.enabled(player)
                && snapshot.preferences().materialSources().storageNetwork()
                && snapshot.forcedRecipes().isEmpty() && result.materialFlow() != null
                && (!snapshot.extensionPlanning() || result.materialFlow().events().stream().noneMatch(event ->
                        event instanceof PureRecipePlanner.MaterialUse use && !use.sourceShares().isEmpty()))
                && !grouping.groups().isEmpty() && grouping.groups().size() <= PatternPreviewRuntime.MAX_GROUPS
                && !grouping.overflowed() && grouping.unverified().isEmpty();
    }

    @Nullable
    static CraftPlanGraph root(ServerPlayer player, PlanningSnapshot snapshot, PatternDemandGroups.Grouping grouping,
                               PureRecipePlanner.Result result, boolean maximumProbe) {
        if (!mayPrepare(player, snapshot, grouping, result, maximumProbe)) return null;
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
        if (!mayPrepare(player, snapshot, grouping, result, maximumProbe)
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

    @Nullable
    static IntegrationDiagnostic publish(ServerPlayer player, PlanCache.Key key, PlanningSnapshot snapshot,
                                         PlanResponse base, @Nullable CraftPlanGraph candidate, PatternPreviewBatch batch,
                                         CraftPlanResultDispatcher.Sink sink) {
        if (!PatternExecutionGate.enabled(player)) return IntegrationDiagnostic.patternCertificationBlocked("GATE");
        if (!snapshot.preferences().materialSources().storageNetwork()) {
            return IntegrationDiagnostic.patternCertificationBlocked("SOURCE");
        }
        if (batch.incomplete() || batch.entries().isEmpty()) return IntegrationDiagnostic.patternCertificationBlocked("INCOMPLETE");
        for (var entry : batch.entries()) {
            var nativePreview = entry.preview();
            if (nativePreview.status() != NativePatternPreview.Status.OK) {
                return IntegrationDiagnostic.patternCertificationBlocked("NATIVE_STATUS");
            }
            if (!nativePreview.externalVerified()) return IntegrationDiagnostic.patternCertificationBlocked("EVIDENCE");
            if (nativePreview.planFingerprint().isEmpty()) {
                return IntegrationDiagnostic.patternCertificationBlocked("WRITE_FENCE");
            }
        }
        if (batch.stock().status() != PatternBatchStock.Status.VERIFIED) {
            return IntegrationDiagnostic.patternCertificationBlocked("STOCK");
        }
        if (batch.initialUse() == null || !PatternConfirmationService.sameNetworkOnly(batch.initialUse(), batch.stock())) {
            return IntegrationDiagnostic.patternCertificationBlocked("SOURCE");
        }
        if (candidate == null) return IntegrationDiagnostic.patternCertificationBlocked("GRAPH");
        CraftPlanGraph certified;
        PlanResponse ready;
        try {
            certified = PatternCertifiedGraph.certify(candidate, batch);
            if (!PatternGraphBudget.supports(certified)) return IntegrationDiagnostic.patternCertificationBlocked("BUDGET");
            ready = PatternPendingPreview.certifiedResponse(base, batch, PlanGraphProjection.from(certified));
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            return IntegrationDiagnostic.patternCertificationBlocked("EVIDENCE");
        }
        return PatternConfirmationService.publish(player, key, snapshot, ready, certified, batch, sink);
    }
}
