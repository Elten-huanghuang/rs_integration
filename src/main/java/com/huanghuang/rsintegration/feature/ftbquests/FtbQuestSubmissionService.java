package com.huanghuang.rsintegration.feature.ftbquests;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;

import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import java.util.Map;
import java.util.Set;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.server.PlanResponsePublisher;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

public final class FtbQuestSubmissionService {

    private FtbQuestSubmissionService() {}

    public static void preview(ServerPlayer player, long questId) {
        preview(player, questId, 1);
    }

    public static void preview(ServerPlayer player, long questId, int repeatCount) {
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiCore.LOGGER.warn("[RSI-FTBQuests] Preview rejected player={} quest={} reason={}",
                    player.getGameProfile().getName(), Long.toHexString(questId),
                    snapshot == null ? "quest-or-team-unavailable" : snapshot.eligibility());
            sendPreviewFailure(player, questId, repeatCount, snapshot,
                    Component.translatable("rsi.ftb_quest.error.not_eligible"));
            return;
        }
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        QuestSubmissionPlan questPlan;
        try {
            questPlan = FtbQuestSubmissionPlanner.plan(player, snapshot, endpoint);
        } catch (CraftingPlanningTimeoutException timeout) {
            sendPreviewFailure(player, questId, repeatCount, snapshot,
                    Component.translatable("rsi.plan.failure.planning_timeout"));
            return;
        }
        ItemStack target = snapshot.icon().isEmpty()
                ? snapshot.requirements().get(0).displayStack().copyWithCount(1)
                : snapshot.icon().copyWithCount(1);
        PlanResponse plan = new PlanResponse(questPlan.feasible(), snapshot.title(), target,
                List.of(), questPlan.materials(), questPlan.missing(),
                QuestSubmissionTargetIds.of(questId).toString(),
                "ftb_quest_submission", null, 0, 0, 0,
                List.of(), RSIntegrationConfig.clampServerRepeatCount(repeatCount), null, null, null, 0L,
                false, false, false, null, Set.of(), Map.of(),
                null, questPlan.graphView());
        RsiCore.LOGGER.info(
                "[RSI-FTBQuests] Preview ready player={} quest={} feasible={} steps={} missing={}",
                player.getGameProfile().getName(), Long.toHexString(questId),
                questPlan.feasible(), plan.steps().size(), questPlan.missing().size());
        PlanResponsePublisher.send(player, plan, 0L);
    }

    public static void execute(ServerPlayer player, long questId) {
        execute(player, questId, 1);
    }

    public static void execute(ServerPlayer player, long questId, int repeatCount) {
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return;
        }
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        int executions = snapshot.repeatable() ? RSIntegrationConfig.clampServerRepeatCount(repeatCount) : 1;
        executeIteration(player, questId, endpoint, executions);
    }

    private static void executeIteration(ServerPlayer player, long questId,
                                         CraftStorageEndpoint endpoint, int remaining) {
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return;
        }
        QuestSubmissionPlan plan;
        try {
            plan = FtbQuestSubmissionPlanner.plan(player, snapshot, endpoint);
        } catch (CraftingPlanningTimeoutException timeout) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.plan.failure.planning_timeout");
            return;
        }
        if (!plan.feasible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.generic.error.missing_materials",
                    CraftingText.formatMissingSummary(plan.missing()));
            return;
        }

        List<ResolutionStep> steps = projectSteps(plan);
        if (steps.isEmpty()) {
            if (FtbQuestSubmissionExecutor.submit(player, questId, endpoint)) {
                continueIfNeeded(player, questId, endpoint, remaining);
            }
            return;
        }

        AsyncCraftChain chain = new AsyncCraftChain(
                player.getUUID(), player.getServer(), endpoint, plan.graph());
        chain.onDone(() -> {
            ServerPlayer current = player.getServer().getPlayerList().getPlayer(player.getUUID());
            if (current == null) return;
            if (chain.state() == AsyncCraftChain.State.COMPLETED) {
                if (FtbQuestSubmissionExecutor.submit(current, questId, endpoint)) {
                    continueIfNeeded(current, questId, endpoint, remaining);
                }
            } else {
                RsiChatNotifier.sendError(current, RsiChatNotifier.Channel.QUEST,
                        "rsi.ftb_quest.error.crafting_failed", chain.abortReason());
            }
        });
        boolean completed = AsyncCraftManager.getInstance()
                .submitAndAdvance(chain, player.getServer());
        if (!completed) {
            RsiChatNotifier.sendInfo(player, RsiChatNotifier.Channel.QUEST,
                    "rsi.ftb_quest.info.crafting_started", steps.size());
        }
    }

    private static void continueIfNeeded(ServerPlayer player, long questId,
                                         CraftStorageEndpoint endpoint, int remaining) {
        if (remaining > 1) {
            // 下一轮另行调度，既避免堆积调用栈，也让 FTB 先重置任务状态。
            var server = player.getServer();
            var playerId = player.getUUID();
            server.tell(new TickTask(server.getTickCount(), () -> {
                ServerPlayer current = server.getPlayerList().getPlayer(playerId);
                if (current != null) executeIteration(current, questId, endpoint, remaining - 1);
            }));
        }
    }

    private static List<ResolutionStep> projectSteps(QuestSubmissionPlan plan) {
        List<ResolutionStep> steps = new ArrayList<>();
        var nodes = plan.graph().nodesById();
        for (var nodeId : plan.graph().topologicalOrder()) {
            var node = nodes.get(nodeId);
            if (node == null) continue;
            steps.add(ExecutionEquivalence.projectStep(node));
        }
        return steps;
    }

    /** 所有预览分支都必须返回结果，不能只发聊天消息后结束请求。 */
    static void sendPreviewFailure(ServerPlayer player, long questId, int repeatCount,
                                   QuestSubmissionSnapshot snapshot, Component message) {
        PlanResponsePublisher.send(player,
                QuestSubmissionPreviewResponse.failure(questId, repeatCount, snapshot, message), 0L);
    }
}
