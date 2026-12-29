package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.MaxCraftableSearch;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Map;

/** 最大可合成次数搜索及其快照/预算处理。 */
public final class CraftMaxCraftableSearchService {
    private CraftMaxCraftableSearchService() {}

    public record Request(
            ResourceLocation recipeId,
            Map<String, String> forcedRecipes,
            @Nullable ResourceLocation dimension,
            @Nullable BlockPos position,
            @Nullable ItemStack baseItem,
            @Nullable ItemStack targetOutput,
            long requestId,
            @Nullable StorageReference storageReference,
            Map<String, ItemStack> materialLocks, PlanningPreferences preferences, boolean inferMode) {}

    public static void start(ServerPlayer player, Request request, long previewGeneration) {
        var result = CraftPreviewInventoryRefresh.forRequest(
                player, request.dimension(), request.position(), previewGeneration, request.storageReference(),
                CraftPlanResultDispatcher.networkSink(player, request.requestId(), previewGeneration), true,
                (previous, sink) -> start(player, request, previewGeneration, sink));
        start(player, request, previewGeneration, result);
    }

    private static void start(ServerPlayer player, Request request, long previewGeneration,
                              CraftPlanResultDispatcher.Sink resultSink) {
        CraftPlanningApplicationService.tryBuildPlan(
                player, request.recipeId(), request.forcedRecipes(),
                request.dimension(), request.position(), 1,
                request.baseItem(), request.targetOutput(), request.requestId(),
                previewGeneration, null, null, false, false,
                new CraftPlanResultDispatcher.MaxCraftableProbe() {
                    @Override
                    public void success(PlanResponse prepared, PlanningSnapshot snapshot) {
                        if (MaxCraftableSearch.patternUnknown(prepared.diagnostics())) {
                            maximumUnknown(resultSink);
                            return;
                        }
                        if (!prepared.success()) {
                            resultSink.success(prepared, snapshot);
                            return;
                        }
                        boolean fullyProjected = !snapshot.recipeGraph().requestLocal() && snapshot.recipeGraph().recipesById()
                                .containsKey(request.recipeId())
                                && prepared.steps().stream().allMatch(step ->
                                snapshot.recipeGraph().recipesById()
                                        .containsKey(step.recipeId()))
                                && (prepared.graph() == null || prepared.graph().nodes().stream()
                                .allMatch(node -> snapshot.recipeGraph().recipesById()
                                        .containsKey(node.recipeId())));
                        // 直接预览可能尚未经过催化剂分流；按实物路线探测才能计入返还。
                        var reusableCatalysts = RecipeIndex.reusableCatalystRecipeIds(player.serverLevel());
                        boolean usesReusableCatalyst = snapshot.recipeGraph().recipesById().keySet().stream()
                                .anyMatch(reusableCatalysts::contains);
                        if (snapshot.extensionPlanning() || snapshot.mainThreadOnly() || !fullyProjected
                                || usesReusableCatalyst
                                || !request.forcedRecipes().isEmpty()
                                || !request.materialLocks().isEmpty()) {
                            MaxCraftableSearch search = new MaxCraftableSearch(
                                    RSIntegrationConfig.serverRepeatCountMax());
                            continueSearch(player, request, previewGeneration,
                                    search, snapshot, resultSink);
                            return;
                        }
                        CraftPlanningRuntime.planRequests().submitMaxCraftable(
                                snapshot, RSIntegrationConfig.serverRepeatCountMax(),
                                player.getServer()::execute,
                                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(),
                                result -> {
                                    if (!result.determined()) {
                                        resultSink.error(
                                                PlanOutcome.BUDGET_EXHAUSTED,
                                                IntegrationDiagnostic.error(
                                                        IntegrationDiagnosticCode.MAX_CRAFTABLE_UNKNOWN));
                                    } else if (result.maximum() <= 0) {
                                        MaxCraftableSearch continuation =
                                                new MaxCraftableSearch(
                                                        RSIntegrationConfig.serverRepeatCountMax());
                                        continueSearch(player, request, previewGeneration,
                                                continuation, result.snapshot(), resultSink);
                                    } else {
                                        finishSearch(player, request, previewGeneration,
                                                result.maximum(), result.plan(),
                                                result.snapshot(), true, resultSink);
                                    }
                                },
                                failure -> resultSink.error(
                                        PlanOutcome.RUNTIME_UNAVAILABLE,
                                        IntegrationDiagnostic.error(
                                                IntegrationDiagnosticCode.INTERNAL_ERROR)));
                    }

                    @Override
                    public void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic) {
                        if (diagnostic.patternReadOnly()) maximumUnknown(resultSink);
                        else resultSink.error(outcome, diagnostic);
                    }

                    @Override
                    public void cancelled(Component message) {
                        resultSink.cancelled(message);
                    }
                },
                request.storageReference(), request.materialLocks(), null, request.preferences(), request.inferMode());
    }

    private static void maximumUnknown(CraftPlanResultDispatcher.Sink sink) {
        sink.error(PlanOutcome.BUDGET_EXHAUSTED,
                IntegrationDiagnostic.error(IntegrationDiagnosticCode.MAX_CRAFTABLE_UNKNOWN));
    }

    private static void finishSearch(
            ServerPlayer player, Request request, long previewGeneration,
            int maximum, @Nullable PureRecipePlanner.Result plan,
            PlanningSnapshot snapshot, boolean asyncAttempted, CraftPlanResultDispatcher.Sink resultSink) {
        int displayCount = Math.max(1, maximum);
        CraftPlanningApplicationService.tryBuildPlan(
                player, request.recipeId(), request.forcedRecipes(),
                request.dimension(), request.position(), displayCount,
                request.baseItem(), request.targetOutput(), request.requestId(),
                previewGeneration, plan, snapshot, asyncAttempted,
                true, resultSink,
                request.storageReference(), request.materialLocks(), null, request.preferences(), request.inferMode());
    }

    private static void continueSearch(
            ServerPlayer player, Request request, long previewGeneration,
            MaxCraftableSearch search, PlanningSnapshot snapshot, CraftPlanResultDispatcher.Sink resultSink) {
        if (!CraftPlanningApplicationService.isSnapshotActive(player, snapshot, previewGeneration)) {
            return;
        }
        var probe = search.nextProbe();
        if (probe.isEmpty()) {
            finishSearch(player, request, previewGeneration, search.result(), null, snapshot, false, resultSink);
            return;
        }

        int candidate = probe.getAsInt();
        CraftPlanResultDispatcher.Sink probeSink = new CraftPlanResultDispatcher.MaxCraftableProbe() {
            @Override
            public void success(PlanResponse plan, PlanningSnapshot usedSnapshot) {
                search.accept(candidate, plan.success(), plan.diagnostics());
                if (search.isUnknown()) {
                    maximumUnknown(resultSink);
                    return;
                }
                continueSearch(player, request, previewGeneration, search,
                        snapshot, resultSink);
            }

            @Override
            public void error(PlanOutcome outcome, IntegrationDiagnostic diagnostic) {
                if (diagnostic.patternReadOnly()) maximumUnknown(resultSink);
                else resultSink.error(outcome, diagnostic);
            }

            @Override
            public void cancelled(Component message) {
                resultSink.cancelled(message);
            }
        };
        CraftPlanningApplicationService.tryBuildPlan(
                player, request.recipeId(), request.forcedRecipes(),
                request.dimension(), request.position(), candidate,
                request.baseItem(), request.targetOutput(), request.requestId(),
                previewGeneration, null, snapshot, false,
                true, probeSink, request.storageReference(), request.materialLocks(), null,
                request.preferences(), request.inferMode());
    }
}
