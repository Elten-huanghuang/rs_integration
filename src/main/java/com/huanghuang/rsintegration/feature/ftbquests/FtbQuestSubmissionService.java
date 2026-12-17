package com.huanghuang.rsintegration.feature.ftbquests;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.QuotedVariant;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;

import com.huanghuang.rsintegration.crafting.support.CraftingText;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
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

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

public final class FtbQuestSubmissionService {

    // 只信任服务端最近一次预览的单轮报价；确认后即移除，不保留玩家或整张规划图。
    private static final Map<ServerPlayer, Quote> PREVIEWS = new WeakHashMap<>();

    private record Quote(long questId, int repeats, Map<QuotedVariant, Long> amounts) {
        boolean covers(long id, int remaining, Map<QuotedVariant, Long> requested) {
            return questId == id && remaining <= repeats && requested.entrySet().stream()
                    .allMatch(entry -> entry.getValue() <= amounts.getOrDefault(entry.getKey(), 0L));
        }
    }

    private FtbQuestSubmissionService() {}

    public static void preview(ServerPlayer player, long questId) {
        preview(player, questId, 1);
    }

    public static void preview(ServerPlayer player, long questId, int repeatCount) {
        PREVIEWS.remove(player);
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
            questPlan = FtbQuestSubmissionPlanner.plan(player, snapshot, endpoint, RSICraftingMaterialSources.Phase.PLAN);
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
        if (questPlan.feasible()) {
            var amounts = questPlan.quotedAmounts();
            if (!amounts.isEmpty()) PREVIEWS.put(player, new Quote(questId, plan.repeatCount(), amounts));
        }
        PlanResponsePublisher.send(player, plan, 0L, 0L, MaterialSourceSelection.current());
    }

    public static void execute(ServerPlayer player, long questId) {
        execute(player, questId, 1);
    }

    public static void execute(ServerPlayer player, long questId, int repeatCount) {
        Quote confirmed = PREVIEWS.remove(player);
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return;
        }
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        int executions = snapshot.repeatable() ? RSIntegrationConfig.clampServerRepeatCount(repeatCount) : 1;
        executeIteration(player, questId, endpoint, executions, confirmed);
    }

    private static void executeIteration(ServerPlayer player, long questId,
                                         CraftStorageEndpoint endpoint, int remaining, @Nullable Quote confirmed) {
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

        // 实物减少、来源切换或价格变化都不能静默增加已确认的开销。
        var amounts = plan.quotedAmounts();
        if (!amounts.isEmpty() && (confirmed == null || !confirmed.covers(questId, remaining, amounts))) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.QUEST, RegisteredMaterialSources.QUOTE_CHANGED);
            preview(player, questId, remaining);
            return;
        }
        if (plan.graph().nodes().isEmpty()) {
            if (FtbQuestSubmissionExecutor.submit(player, questId, endpoint, amounts.isEmpty() ? null : plan)) {
                continueIfNeeded(player, questId, endpoint, remaining, confirmed);
            }
            return;
        }

        var sources = MaterialSourceSelection.current();
        AsyncCraftChain chain = new AsyncCraftChain(
                player.getUUID(), player.getServer(), endpoint, plan.graph());
        // 有合成步骤时整张图的初始材料已由合成链取得，完成后只提交实物。
        if (!amounts.isEmpty()) chain.useInitialSourceQuote(plan.sourceQuote());
        chain.onDone(() -> {
            ServerPlayer current = player.getServer().getPlayerList().getPlayer(player.getUUID());
            if (current == null) return;
            if (chain.state() == AsyncCraftChain.State.COMPLETED) {
                try (var ignored = sources.enter()) {
                    if (FtbQuestSubmissionExecutor.submit(current, questId, endpoint)) {
                        continueIfNeeded(current, questId, endpoint, remaining, confirmed);
                    }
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
                    "rsi.ftb_quest.info.crafting_started", plan.graph().nodes().size());
        }
    }

    private static void continueIfNeeded(ServerPlayer player, long questId,
                                         CraftStorageEndpoint endpoint, int remaining, @Nullable Quote confirmed) {
        if (remaining > 1) {
            // 下一轮另行调度，既避免堆积调用栈，也让 FTB 先重置任务状态。
            var server = player.getServer();
            var playerId = player.getUUID();
            var sources = MaterialSourceSelection.current();
            server.tell(new TickTask(server.getTickCount(), () -> {
                ServerPlayer current = server.getPlayerList().getPlayer(playerId);
                try (var ignored = sources.enter()) {
                    if (current != null) executeIteration(current, questId, endpoint, remaining - 1, confirmed);
                }
            }));
        }
    }

    /** 所有预览分支都必须返回结果，不能只发聊天消息后结束请求。 */
    static void sendPreviewFailure(ServerPlayer player, long questId, int repeatCount,
                                   QuestSubmissionSnapshot snapshot, Component message) {
        PlanResponsePublisher.send(player,
                QuestSubmissionPreviewResponse.failure(questId, repeatCount, snapshot, message), 0L);
    }
}
