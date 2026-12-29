package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** 预览请求的完成、失败、关闭与缓存清理操作，打破结果分发器与请求协调器的环。 */
public final class CraftPreviewLifecycle {
    private CraftPreviewLifecycle() {}

    public static boolean finishPreview(ServerPlayer player, long generation) {
        if (!closePreview(player.getUUID(), generation, false)) return false;
        PlanningProgressServer.succeed(player, generation);
        return true;
    }

    public static boolean failPreview(ServerPlayer player, long generation, Component message) {
        UUID playerId = player.getUUID();
        long requestId = CraftPlanningRuntime.planRequests().requestIdForGeneration(playerId, generation);
        if (!closePreview(playerId, generation, true)) return false;
        discardPreview(playerId, requestId);
        PlanningProgressServer.fail(player, generation, message);
        return true;
    }

    public static boolean closePreview(UUID playerId, long generation, boolean cancelWork) {
        if (generation == 0L) return false;
        PlanRequestService requests = CraftPlanningRuntime.planRequests();
        // 先释放代数。取消后台任务可能立刻触发回调，回调不得再发布结果。
        if (!(cancelWork ? requests.cancel(playerId, generation) : requests.complete(playerId, generation))) {
            return false;
        }
        PatternPreviewRuntime.remove(playerId, generation);
        CraftPlanningRuntime.typedPreviewRequests().remove(playerId, generation);
        CraftRequestQueues.cancelPreview(playerId, generation);
        return true;
    }

    public static void discardPreview(UUID playerId, long requestId) {
        if (requestId <= 0L) return;
        CraftPlanningRuntime.planCache().discardPreview(playerId, requestId);
        PreviewInventorySyncManager.discardPreview(playerId, requestId);
    }
}
