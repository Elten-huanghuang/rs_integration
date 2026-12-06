package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialVariantPreferences;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressServer;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.RSGridMatrixNormalizer;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.PerformanceMonitor;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** 合成请求的准入、排队、取消与服务端生命周期。 */
public final class CraftRequestCoordinator {
    private static final long TYPED_IDLE_RESERVE_NANOS = 12_000_000L;

    private CraftRequestCoordinator() {}

    record Request(ResourceLocation recipeId, boolean preview, Map<String, String> forcedRecipes,
                   @Nullable ResourceLocation dim, @Nullable BlockPos pos, int repeatCount,
                   boolean inferMode, @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
                   long requestId, long confirmedPreviewRequestId, OutputDestination outputDestination,
                   @Nullable StorageReference storageReference, boolean maximize,
                   MachineSelectionMode machineSelectionMode, Map<String, ItemStack> materialLocks,
                   PlanningPreferences planningPreferences) {}

    static synchronized long beginPreview(ServerPlayer player, long requestId, ResourceLocation recipeId) {
        long generation = CraftPlanningRuntime.planRequests().begin(player.getUUID(), requestId);
        if (generation != 0L) {
            PlanningProgressServer.begin(player.getUUID(), requestId, generation, recipeId);
        }
        return generation;
    }

    static void accept(ServerPlayer player, Request request, boolean preparationRequest) {
        if (player.hasDisconnected() || player.isRemoved()) return;
        long previewGeneration = request.preview ? beginPreview(player, request.requestId, request.recipeId) : 0L;
        if (request.preview && previewGeneration == 0L) {
            PlanningProgressServer.failDirect(player, request.requestId, request.recipeId,
                    Component.translatable("rsi.plan.failure.planner_busy"));
            return;
        }
        Consumer<ServerPlayer> action = readyPlayer ->
                executeRequest(readyPlayer, request, previewGeneration, preparationRequest);
        if (warmUpReady(player.serverLevel())) {
            action.accept(player);
            return;
        }
        if (RecipeIndex.generationBuildFailed()) {
            Component message = Component.translatable("rsi.plan.failure.catalog_unavailable");
            CraftChatNotifier.sendError(player, message);
            failPreview(player, previewGeneration, message);
            return;
        }
        boolean queued = CraftRequestQueues.offerWarmUp(
                new DeferredCraftRequestQueue.Entry<>(
                player.getUUID(), request.preview, previewGeneration, action));
        if (!queued) {
            Component message = Component.translatable("rsi.plan.failure.planner_busy");
            CraftChatNotifier.sendWarn(player, message);
            failPreview(player, previewGeneration, message);
            return;
        }
        if (request.preview) {
            PlanningProgressServer.warmingUp(player.getUUID(), previewGeneration);
        } else {
            CraftChatNotifier.sendInfo(player, "rsi.plan.failure.catalog_loading");
        }
        RSIntegrationMod.debug(
                "[RSI-Generic] deferred until recipe warm-up: recipeId={} preview={} queued={}",
                request.recipeId, request.preview, CraftRequestQueues.warmUpSize());
    }

    private static boolean warmUpReady(ServerLevel level) {
        return RecipeIndex.isReady(level);
    }

    private static void executeRequest(ServerPlayer player, Request request,
                                       long previewGeneration, boolean preparationRequest) {
        try {
            if (request.preview) {
                if (!CraftPlanningRuntime.planRequests().isCurrent(player.getUUID(), previewGeneration)) return;
                PlanningProgressServer.running(player.getUUID(), previewGeneration,
                        PlanningProgressSnapshot.Phase.PREPARING);
                RSIntegrationMod.debug(
                        "[RSI-Generic] handle() -> tryBuildPlan: recipeId={}", request.recipeId);
                if (request.maximize) {
                    CraftMaxCraftableSearchService.start(
                            player, new CraftMaxCraftableSearchService.Request(
                                    request.recipeId, request.forcedRecipes, request.dim, request.pos,
                                    request.baseItem, request.targetOutput, request.requestId,
                                    request.storageReference, request.materialLocks, request.planningPreferences,
                                    request.inferMode),
                            previewGeneration);
                } else {
                    CraftPlanningApplicationService.tryBuildPlan(player, request.recipeId, request.forcedRecipes,
                            request.dim, request.pos, request.repeatCount, request.baseItem,
                            request.targetOutput, request.requestId, previewGeneration,
                            request.storageReference, request.materialLocks,
                            request.planningPreferences, request.inferMode);
                }
            } else {
                RSIntegrationMod.debug(
                        "[RSI-Generic] handle() -> queue execution: recipeId={} forced={} destination={}",
                        request.recipeId, request.forcedRecipes.size(), request.outputDestination);
                queueExecutionRequest(player, request, preparationRequest);
            }
        } catch (Throwable e) {
            RSIntegrationMod.LOGGER.error("[RSI-Generic] Failed for {}:", request.recipeId, e);
            try {
                Component message = CraftFailureMessages.build(e, request.recipeId);
                CraftChatNotifier.sendError(player, message);
                if (request.preview) failPreview(player, previewGeneration, message);
            } catch (Exception ex) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-Generic] Failed to send error message to player", ex);
            }
        }
    }

    private static void queueExecutionRequest(ServerPlayer player, Request request,
                                              boolean preparationRequest) {
        queueExecutionRequest(player,
                readyPlayer -> executeQueuedRequest(
                        readyPlayer, request, preparationRequest), request.recipeId);
    }

    private static void queueExecutionRequest(ServerPlayer player,
                                               Consumer<ServerPlayer> action,
                                               ResourceLocation recipeId) {
        Consumer<ServerPlayer> guardedAction = readyPlayer -> {
            try {
                action.accept(readyPlayer);
            } catch (CraftingPlanningTimeoutException timeout) {
                PerformanceMonitor.recordResolveTimeout();
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-exec] deferred server-thread resolver timeout recipe={}", recipeId);
                CraftChatNotifier.sendError(readyPlayer, "rsi.plan.failure.dynamic_plan_unavailable");
            } catch (Throwable failure) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-Generic] Deferred execution failed for {}:", recipeId, failure);
                CraftChatNotifier.sendError(readyPlayer, CraftFailureMessages.build(failure, recipeId));
            }
        };
        boolean queued = CraftRequestQueues.offerExecution(
                new DeferredCraftRequestQueue.Entry<>(
                player.getUUID(), false, 0L,
                guardedAction));
        if (!queued) {
            CraftChatNotifier.sendWarn(player, "rsi.plan.failure.planner_busy");
            return;
        }
        RSIntegrationMod.debug("[RSI-Generic] execution queued: recipeId={} queueSize={}",
                recipeId, CraftRequestQueues.executionSize());
    }

    private static void executeQueuedRequest(ServerPlayer player, Request request,
                                             boolean preparationRequest) {
        try {
            if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                    && !RSGridMatrixNormalizer.returnToSelectedNetwork(
                            player, request.storageReference)) {
                CraftChatNotifier.sendError(player, "rsi.generic.error.matrix_return_failed");
                return;
            }
            RSIntegrationMod.debug(
                    "[RSI-Generic] queued execution -> tryResolve: recipeId={} forced={} destination={}",
                    request.recipeId, request.forcedRecipes.size(), request.outputDestination);
            CraftExecutionRequestService.tryResolve(player, request.recipeId, request.forcedRecipes, request.dim, request.pos,
                    request.repeatCount, request.inferMode, request.baseItem, request.targetOutput,
                    request.outputDestination, request.machineSelectionMode,
                    request.storageReference, request.materialLocks,
                    false, preparationRequest, request.planningPreferences, request.confirmedPreviewRequestId,
                    request.confirmedPreviewRequestId > 0L && request.requestId > 0L
                            ? () -> refreshConfirmedQuote(player, request) : null);
        } catch (CraftingPlanningTimeoutException timeout) {
            PerformanceMonitor.recordResolveTimeout();
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-exec] queued server-thread resolver timeout recipe={}", request.recipeId);
            CraftChatNotifier.sendError(player, "rsi.plan.failure.dynamic_plan_unavailable");
        } catch (Throwable e) {
            RSIntegrationMod.LOGGER.error("[RSI-Generic] Queued execution failed for {}:",
                    request.recipeId, e);
            try {
                CraftChatNotifier.sendError(player, CraftFailureMessages.build(e, request.recipeId));
            } catch (Exception ex) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-Generic] Failed to send queued execution error", ex);
            }
        }
    }

    private static void refreshConfirmedQuote(ServerPlayer player, Request request) {
        long generation = beginPreview(player, request.requestId, request.recipeId);
        if (generation == 0L) {
            CraftChatNotifier.sendWarn(player, "rsi.plan.failure.planner_busy");
            return;
        }
        CraftPlanningApplicationService.tryBuildPlan(player, request.recipeId, request.forcedRecipes,
                request.dim, request.pos, request.repeatCount, request.baseItem, request.targetOutput,
                request.requestId, generation, request.storageReference, request.materialLocks,
                request.planningPreferences, request.inferMode);
    }

    private static void tickExecutionRequests(MinecraftServer server) {
        DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request =
                CraftRequestQueues.pollExecution();
        if (request == null) return;
        if (System.nanoTime() - request.queuedAtNanos()
                >= CraftRequestQueues.CATALOG_TIMEOUT_NANOS) {
            failExpiredCatalogRequest(server, request);
            return;
        }
        ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
        if (player != null && !player.hasDisconnected() && !player.isRemoved()) {
            request.payload().accept(player);
        }
    }

    /** 在完整配方索引就绪后，每个服务端 tick 至多放行一条有效的延迟请求。 */
    public static void tickWarmUpRequests(MinecraftServer server) {
        PlanningProgressServer.tick(server, (player, generation) -> failPreview(player, generation,
                Component.translatable("rsi.plan.failure.finalizing_timeout")));
        // 动态配方变化只在服务端 tick 检查，避免首次请求在网络线程同步重建索引。
        RecipeIndex.refreshDynamicRuntimeIfNeeded(server.overworld());
        expireCatalogRequest(server, CraftRequestQueues.pollExpiredWarmUp(System.nanoTime()));
        expireCatalogRequest(server, CraftRequestQueues.pollExpiredExecution(System.nanoTime()));
        if (warmUpReady(server.overworld())) {
            tickExecutionRequests(server);
        }
        if (RecipeIndex.generationBuildFailed()) {
            // 索引构建失败时同样逐 tick 通知，避免队列积压一次性打满主线程。
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request =
                    CraftRequestQueues.pollWarmUp();
            if (request != null) {
                ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
                if (player != null) {
                    Component message = Component.translatable("rsi.plan.failure.catalog_unavailable");
                    CraftChatNotifier.sendError(player, message);
                    if (request.preview()) {
                        failPreview(player, request.generation(), message);
                    }
                }
            }
            return;
        }
        if (!warmUpReady(server.overworld())) return;
        int remaining = CraftRequestQueues.warmUpSize();
        while (remaining-- > 0) {
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request =
                    CraftRequestQueues.pollWarmUp();
            if (request == null) return;
            if (System.nanoTime() - request.queuedAtNanos()
                    >= CraftRequestQueues.CATALOG_TIMEOUT_NANOS) {
                failExpiredCatalogRequest(server, request);
                return;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
            if (player == null) continue;
            if (request.preview()
                    && !CraftPlanningRuntime.planRequests().isCurrent(request.playerId(), request.generation())) continue;
            request.payload().accept(player);
            return;
        }
    }

    private static void expireCatalogRequest(MinecraftServer server,
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request) {
        if (request == null) return;
        failExpiredCatalogRequest(server, request);
    }

    private static void failExpiredCatalogRequest(MinecraftServer server,
            DeferredCraftRequestQueue.Entry<Consumer<ServerPlayer>> request) {
        ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
        if (player == null || request.preview()
                && !CraftPlanningRuntime.planRequests().isCurrent(request.playerId(), request.generation())) return;
        Component message = Component.translatable("rsi.plan.failure.catalog_wait_timeout");
        CraftChatNotifier.sendError(player, message);
        if (request.preview()) {
            failPreview(player, request.generation(), message);
        }
    }

    static void cancelPlanning(ServerPlayer player, long requestId) {
        if (requestId <= 0L) return;
        UUID playerId = player.getUUID();
        long generation = CraftPlanningRuntime.planRequests().generationForRequest(playerId, requestId);
        boolean cancelled = closePreview(playerId, generation, true);
        // 客户端也可以关闭已经发布的预览，此时没有需要取消的后台任务。
        discardPreview(playerId, requestId);
        if (cancelled) PlanningProgressServer.cancelled(player, generation);
    }

    static boolean finishPreview(ServerPlayer player, long generation) {
        if (!closePreview(player.getUUID(), generation, false)) return false;
        PlanningProgressServer.succeed(player, generation);
        return true;
    }

    static boolean failPreview(ServerPlayer player, long generation, Component message) {
        UUID playerId = player.getUUID();
        long requestId = CraftPlanningRuntime.planRequests().requestIdForGeneration(playerId, generation);
        if (!closePreview(playerId, generation, true)) return false;
        discardPreview(playerId, requestId);
        PlanningProgressServer.fail(player, generation, message);
        return true;
    }

    private static boolean closePreview(UUID playerId, long generation, boolean cancelWork) {
        if (generation == 0L) return false;
        PlanRequestService requests = CraftPlanningRuntime.planRequests();
        // 先释放代数。取消后台任务可能立刻触发回调，回调不得再发布结果。
        if (!(cancelWork ? requests.cancel(playerId, generation) : requests.complete(playerId, generation))) {
            return false;
        }
        CraftPlanningRuntime.typedPreviewRequests().remove(playerId, generation);
        CraftRequestQueues.cancelPreview(playerId, generation);
        return true;
    }

    private static void discardPreview(UUID playerId, long requestId) {
        if (requestId <= 0L) return;
        CraftPlanningRuntime.planCache().discardPreview(playerId, requestId);
        PreviewInventorySyncManager.discardPreview(playerId, requestId);
    }

    public static void tickTypedPreviewRequests(MinecraftServer server, boolean hasTime) {
        TypedPreviewAdmissionQueue queue = CraftPlanningRuntime.typedPreviewRequests();
        if (queue.size() == 0) return;
        int admissions;
        int timeoutMs;
        try {
            admissions = RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_ADMISSIONS_PER_TICK.get();
            timeoutMs = RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS.get();
        } catch (Exception ignored) {
            admissions = RSIntegrationConfig.DEFAULT_CRAFTING_TYPED_PREVIEW_ADMISSIONS_PER_TICK;
            timeoutMs = RSIntegrationConfig.DEFAULT_CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS;
        }
        long baseNanos = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PLANNING_SLICE_MS) * 1_000_000L;
        long idleNanos = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_TYPED_IDLE_SLICE_MS) * 1_000_000L;
        long timeUntilNextTick = Math.max(0L, server.getNextTickTime() - Util.getMillis()) * 1_000_000L;
        int admitted = queue.run(Math.max(1, admissions), System.nanoTime(),
                Math.max(1, timeoutMs) * 1_000_000L,
                typedPreviewBudgetNanos(baseNanos, idleNanos, timeUntilNextTick, hasTime),
                request -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(request.playerId());
                    return player != null && !player.hasDisconnected()
                            && CraftPlanningRuntime.planRequests().isCurrent(request.playerId(), request.generation());
                });
        PerformanceMonitor.recordTypedPreviewAdmitted(admitted, queue.size());
    }

    static long typedPreviewBudgetNanos(long base, long idleMax, long timeUntilNextTick, boolean hasTime) {
        if (!hasTime || timeUntilNextTick <= TYPED_IDLE_RESERVE_NANOS || idleMax <= base) return base;
        // 仅借用当前 tick 的余量。忙服仍按原预算推进，避免饿死预览。
        return Math.max(base, Math.min(idleMax, timeUntilNextTick - TYPED_IDLE_RESERVE_NANOS));
    }

    public static void onPlayerLogout(UUID playerId) {
        CraftRequestQueues.removePlayer(playerId);
        CraftPlanningRuntime.removePlayer(playerId);
        PlanningProgressServer.remove(playerId);
    }

    /** 服务器关闭时取消所有预览规划任务。 */
    public static synchronized void cancelAllPlanning() {
        CraftPlanningRuntime.shutdown();
        CraftRequestQueues.clear();
        PlanningProgressServer.clear();
        ImmutableRecipeGraphProjector.clearCache();
    }

    /** 重载配置后替换规划执行器以应用最新资源上限。 */
    public static synchronized void reloadPlanningConfig() {
        MaterialVariantPreferences.refresh();
        CraftPlanningRuntime.reload();
        PlanningProgressServer.clear();
    }

}
