package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService.RoutedPlan;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/** 将一次规划请求限制为唯一终态，并负责把结果发送给对应客户端。 */
public final class CraftPlanResultDispatcher {
    private CraftPlanResultDispatcher() {}

    public interface Sink {
        void success(PlanResponse plan, PlanningSnapshot snapshot);
        void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic);
        default void incomplete(PlanResponse plan) {
            error(plan.outcome(), plan.diagnostics().get(0));
        }
        default void cancelled(Component message) {}
        default void notice(Component message) {}
    }

    public interface MaxCraftableProbe extends Sink {}

    public static Sink networkSink(ServerPlayer player, long requestId, long previewGeneration) {
        return new Sink() {
            @Override
            public void success(PlanResponse plan, PlanningSnapshot snapshot) {
                if (!CraftPreviewLifecycle.finishPreview(player, previewGeneration)) return;
                logIncomplete(plan, requestId, previewGeneration);
                CraftPlanningRuntime.planCache().retainForRequest(player.getUUID(), requestId, snapshot, previewGeneration, plan);
                PlanResponsePublisher.send(player, plan, requestId, previewGeneration, snapshot.preferences().materialSources());
            }

            @Override
            public void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic) {
                if (!CraftPreviewLifecycle.failPreview(player, previewGeneration, diagnostic.clientMessage())) return;
                PlanResponsePublisher.sendError(player, outcome, diagnostic, requestId);
            }

            @Override
            public void incomplete(PlanResponse plan) {
                // 进度表示将交付预览。超时原因由草稿携带，避免客户端先收到失败进度而关闭等待。
                if (!CraftPreviewLifecycle.finishPreview(player, previewGeneration)) return;
                logIncomplete(plan, requestId, previewGeneration);
                PlanResponsePublisher.send(player, plan, requestId);
            }

            @Override
            public void cancelled(Component message) {
                if (!CraftPreviewLifecycle.failPreview(player, previewGeneration, message)) return;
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

    public static void logUnsupported(ResourceLocation recipe, CraftPlanDecisionRules.FrozenPlanAssessment assessment,
            PureDemandTreeInspector.Result inspection, @Nullable RoutedPlan routed,
            @Nullable PureRecipePlanner.Result plan) {
        var coverage = routed == null ? null : routed.coverage();
        RsiCore.LOGGER.info(
                "[RSI-plan] 纯图预览未就绪 recipe={} assessment={} inspection={} unresolved={} coverage={} uncovered={} search={} witness={}",
                recipe, assessment, inspection.status(), inspection.unresolved(),
                coverage == null ? null : coverage.status(), coverage == null ? null : coverage.uncovered(),
                plan == null ? null : plan.status(), coverage == null ? null : coverage.noSupply());
    }

    private static String shortageResource(IngredientKey key) {
        if (key.item() instanceof FluidTokenItem) {
            var fluid = FluidTokenItem.resource(key.stack(1));
            if (fluid != null) return fluid.id() + " (mB)";
        }
        return String.valueOf(BuiltInRegistries.ITEM.getKey(key.item()));
    }

    private static void logIncomplete(PlanResponse plan, long requestId, long previewGeneration) {
        if (plan.outcome() != PlanOutcome.MISSING_INPUTS
                && !plan.outcome().incomplete()) return;
        var graph = plan.graph();
        var diagnostic = plan.diagnostics().isEmpty() ? null : plan.diagnostics().get(0).code();
        long shortages = plan.materials().values().stream().filter(a -> a.missingCount() > 0).count();
        if (shortages > 0 && RsiCore.LOGGER.isDebugEnabled()) {
            // 流体显示实际注册名与单位，不输出玩家物品的 NBT。
            var details = plan.materials().entrySet().stream()
                    .filter(entry -> entry.getValue().missingCount() > 0)
                    .limit(8)
                    .map(entry -> shortageResource(entry.getKey()) + " " + entry.getValue())
                    .toList();
            RsiCore.LOGGER.debug("[RSI-plan] recipe={} request={} shortages={} details={}",
                    plan.recipeId(), requestId, shortages, details);
        }
        if (graph == null) {
            // 无图预览按独立步骤展开，不能用全零的图统计代替实际缺料信息。
            RsiCore.LOGGER.info(
                    "[RSI-plan] recipe={} request={} generation={} outcome={} diagnostic={} view=steps standaloneSteps={} materials={} shortages={} missingKeys={}",
                    plan.recipeId(), requestId, previewGeneration, plan.outcome(), diagnostic,
                    plan.standaloneSteps().size(), plan.materials().size(), shortages, plan.missing().size());
            return;
        }
        long missingRoots = graph.roots().stream()
                .filter(root -> root.unresolvedQuantity() > 0).count();
        long allocatedRoots = graph.roots().stream()
                .filter(root -> !root.allocations().isEmpty()).count();
        long pendingRoots = graph.roots().stream().filter(root -> root.pending()).count();
        RsiCore.LOGGER.info(
                "[RSI-plan] recipe={} request={} generation={} outcome={} diagnostic={} view=graph standaloneSteps={} materials={} shortages={} missingKeys={} nodes={} allocatedRoots={} pendingRoots={} missingRoots={} missingInputs={}",
                plan.recipeId(), requestId, previewGeneration, plan.outcome(), diagnostic,
                plan.standaloneSteps().size(), plan.materials().size(), shortages, plan.missing().size(),
                graph.nodes().size(), allocatedRoots, pendingRoots, missingRoots, graph.unresolved().size());
    }

}
