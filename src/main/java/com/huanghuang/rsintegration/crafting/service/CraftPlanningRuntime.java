package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;

import javax.annotation.Nullable;
import java.util.UUID;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;

/** 规划线程池、typed preview 准入队列和计划缓存的统一生命周期。 */
public final class CraftPlanningRuntime {
    private static volatile PlanRequestService planRequests = newPlanRequestService(
            CraftingPlanningConfig.defaults());
    private static volatile TypedPreviewAdmissionQueue typedPreviewRequests =
            new TypedPreviewAdmissionQueue(
                    RSIntegrationConfig.DEFAULT_CRAFTING_TYPED_PREVIEW_QUEUE_CAPACITY);
    private static final PlanCache PLAN_CACHE = new PlanCache();

    static {
        PatternNativeAdmission.install((player, nonce, admitted, discarded) ->
                typedPreviewRequests.enqueueWorker(player, nonce, admitted, discarded));
        RecipeIndex.addInvalidationListener(CraftPlanningRuntime::clearPlanCache);
        PreviewInventorySyncManager
                .installRetainedPlanLookup(CraftPlanningRuntime::publishedPlan);
    }

    private CraftPlanningRuntime() {}

    public static PlanRequestService planRequests() {
        return planRequests;
    }

    public static TypedPreviewAdmissionQueue typedPreviewRequests() {
        return typedPreviewRequests;
    }

    public static PlanCache planCache() {
        return PLAN_CACHE;
    }

    public static void clearPlanCache() {
        PLAN_CACHE.clear();
    }

    /** 仅供库存订阅恢复已发布结果，执行仍必须通过独立的确认与取料流程。 */
    @Nullable
    public static PlanCache.PublishedPlan publishedPlan(UUID playerId, long requestId) {
        return PLAN_CACHE.publishedPlan(playerId, requestId);
    }

    public static void removePlayer(UUID playerId) {
        PatternPreviewRuntime.removePlayer(playerId);
        typedPreviewRequests.remove(playerId);
        planRequests.forget(playerId);
        PLAN_CACHE.removePlayer(playerId);
    }

    public static synchronized void shutdown() {
        PlanRequestService stopped = planRequests;
        planRequests = newPlanRequestService(CraftingPlanningConfig.defaults());
        stopped.close();
        PatternPreviewRuntime.clear();
        typedPreviewRequests.clear();
    }

    public static synchronized void reload() {
        PLAN_CACHE.clear();
        PlanRequestService previous = planRequests;
        planRequests = newPlanRequestService(CraftingPlanningConfig.load());
        previous.close();
        PatternPreviewRuntime.clear();
        TypedPreviewAdmissionQueue previousTyped = typedPreviewRequests;
        typedPreviewRequests = new TypedPreviewAdmissionQueue(
                RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_QUEUE_CAPACITY.get());
        previousTyped.clear();
    }

    private static PlanRequestService newPlanRequestService(CraftingPlanningConfig config) {
        return new PlanRequestService(
                config.workers(), config.queueCapacity(),
                config.maxSearchStates(), config.maxMemoizedFailures(),
                config.pureTimeoutMs(), config.sliceMs(), config.backgroundTimeoutMs());
    }
}
