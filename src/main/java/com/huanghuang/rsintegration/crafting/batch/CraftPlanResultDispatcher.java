package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService.RoutedPlan;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/** 将一次规划请求限制为唯一终态，并负责把结果发送给对应客户端。 */
final class CraftPlanResultDispatcher {
    private CraftPlanResultDispatcher() {}

    interface Sink {
        void success(PlanResponse plan, PlanningSnapshot snapshot);
        void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic);
        default void incomplete(PlanResponse plan) {
            error(plan.outcome(), plan.diagnostics().get(0));
        }
        default void cancelled(Component message) {}
        default void notice(Component message) {}
    }

    interface MaxCraftableProbe extends Sink {}

    static Sink networkSink(ServerPlayer player, long requestId, long previewGeneration) {
        return new Sink() {
            @Override
            public void success(PlanResponse plan, PlanningSnapshot snapshot) {
                if (!CraftRequestCoordinator.finishPreview(player, previewGeneration)) return;
                logIncomplete(plan, requestId, previewGeneration);
                CraftPlanningRuntime.planCache().retainForRequest(player.getUUID(), requestId, snapshot, previewGeneration);
                PlanResponsePublisher.send(player, plan, requestId, previewGeneration, snapshot.preferences().materialSources());
            }

            @Override
            public void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic) {
                if (!CraftRequestCoordinator.failPreview(player, previewGeneration, diagnostic.clientMessage())) return;
                PlanResponsePublisher.sendError(player, outcome, diagnostic, requestId);
            }

            @Override
            public void incomplete(PlanResponse plan) {
                // 进度表示将交付预览。超时原因由草稿携带，避免客户端先收到失败进度而关闭等待。
                if (!CraftRequestCoordinator.finishPreview(player, previewGeneration)) return;
                logIncomplete(plan, requestId, previewGeneration);
                PlanResponsePublisher.send(player, plan, requestId);
            }

            @Override
            public void cancelled(Component message) {
                if (!CraftRequestCoordinator.failPreview(player, previewGeneration, message)) return;
                PlanResponsePublisher.sendError(player, PlanOutcome.CANCELLED,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLAN_CANCELLED),
                        requestId);
            }

            @Override
            public void notice(Component message) {
                CraftChatNotifier.sendWarn(player, message);
            }
        };
    }

    static void logUnsupported(ResourceLocation recipe, CraftPlanDecisionRules.FrozenPlanAssessment assessment,
            PureDemandTreeInspector.Result inspection, @Nullable RoutedPlan routed,
            @Nullable PureRecipePlanner.Result plan) {
        var coverage = routed == null ? null : routed.coverage();
        RSIntegrationMod.LOGGER.info(
                "[RSI-plan] 纯图预览未就绪 recipe={} assessment={} inspection={} unresolved={} coverage={} uncovered={} search={} witness={}",
                recipe, assessment, inspection.status(), inspection.unresolved(),
                coverage == null ? null : coverage.status(), coverage == null ? null : coverage.uncovered(),
                plan == null ? null : plan.status(), coverage == null ? null : coverage.noSupply());
    }

    private static void logIncomplete(PlanResponse plan, long requestId, long previewGeneration) {
        if (plan.outcome() != PlanOutcome.MISSING_INPUTS
                && !plan.outcome().incomplete()) return;
        var graph = plan.graph();
        long missingRoots = graph == null ? 0 : graph.roots().stream()
                .filter(root -> root.unresolvedQuantity() > 0).count();
        long allocatedRoots = graph == null ? 0 : graph.roots().stream()
                .filter(root -> !root.allocations().isEmpty()).count();
        long pendingRoots = graph == null ? 0 : graph.roots().stream().filter(root -> root.pending()).count();
        var diagnostic = plan.diagnostics().isEmpty() ? null : plan.diagnostics().get(0).code();
        RSIntegrationMod.LOGGER.info(
                "[RSI-plan] recipe={} request={} generation={} outcome={} diagnostic={} nodes={} allocatedRoots={} pendingRoots={} missingRoots={} missingInputs={}",
                plan.recipeId(), requestId, previewGeneration, plan.outcome(), diagnostic,
                graph == null ? 0 : graph.nodes().size(), allocatedRoots, pendingRoots,
                missingRoots, graph == null ? 0 : graph.unresolved().size());
    }

}
