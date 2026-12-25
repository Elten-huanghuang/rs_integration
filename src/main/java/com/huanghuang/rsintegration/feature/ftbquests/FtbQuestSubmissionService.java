package com.huanghuang.rsintegration.feature.ftbquests;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.QuotedVariant;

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

import javax.annotation.Nullable;
import java.util.Map;
import java.util.WeakHashMap;

public final class FtbQuestSubmissionService {

    static final int PREVIEW_REUSE_TICKS = 600;

    // 每人仅保存最近一次可用预览的报价、响应快照和零步分配，确认时取走。值不持有玩家、网络或配方图。
    private static final Map<ServerPlayer, Quote> PREVIEWS = new WeakHashMap<>();

    record Quote(long questId, int repeats, MaterialSourceSelection sources,
                 Map<QuotedVariant, Long> amounts, @Nullable QuestSubmissionPlan.Direct direct,
                 long revision, int createdTick,
                 @Nullable QuestSubmissionSnapshot snapshot, @Nullable PlanResponse response) {
        boolean matches(long id, int remaining) {
            return questId == id && remaining <= repeats && sources.equals(MaterialSourceSelection.current());
        }

        boolean covers(long id, int remaining, Map<QuotedVariant, Long> requested) {
            return matches(id, remaining) && requested.entrySet().stream()
                    .allMatch(entry -> entry.getValue() <= amounts.getOrDefault(entry.getKey(), 0L));
        }

        boolean reusableForRepeatChange(QuestSubmissionSnapshot current, int requestedRepeat, int currentTick) {
            return response != null
                    && snapshot != null
                    && questId == current.questId()
                    && requestedRepeat != repeats
                    && sources.equals(MaterialSourceSelection.current())
                    && CraftPlanningRevision.isCurrent(revision)
                    && currentTick >= createdTick
                    && currentTick - createdTick <= PREVIEW_REUSE_TICKS
                    && snapshot.contentEquals(current);
        }

        Quote withRepeatCount(int updatedRepeat) {
            return new Quote(questId, updatedRepeat, sources, amounts, direct, revision, createdTick,
                    snapshot, response == null ? null : response.withRepeatCount(updatedRepeat));
        }
    }

    private FtbQuestSubmissionService() {}

    public static void preview(ServerPlayer player, long questId) {
        preview(player, questId, 1);
    }

    public static void preview(ServerPlayer player, long questId, int repeatCount) {
        Quote previous = PREVIEWS.remove(player);
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiCore.LOGGER.warn("[RSI-FTBQuests] Preview rejected player={} quest={} reason={}",
                    player.getGameProfile().getName(), Long.toHexString(questId),
                    snapshot == null ? "quest-or-team-unavailable" : snapshot.eligibility());
            sendPreviewFailure(player, questId, repeatCount, snapshot,
                    Component.translatable("rsi.ftb_quest.error.not_eligible"));
            return;
        }
        int clampedRepeat = RSIntegrationConfig.clampServerRepeatCount(repeatCount);
        int currentTick = player.getServer().getTickCount();
        Quote reused = reusePreviewForRepeatChange(previous, snapshot, clampedRepeat, currentTick);
        if (reused != null) {
            PREVIEWS.put(player, reused);
            PlanResponsePublisher.send(player, reused.response(), 0L, 0L, MaterialSourceSelection.current());
            return;
        }
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        QuestSubmissionPlan.Prepared prepared;
        try {
            prepared = FtbQuestSubmissionPlanner.prepare(player, snapshot, endpoint, RSICraftingMaterialSources.Phase.PLAN);
        } catch (CraftingPlanningTimeoutException timeout) {
            sendPreviewFailure(player, questId, repeatCount, snapshot,
                    Component.translatable("rsi.plan.failure.planning_timeout"));
            return;
        }
        sendPreview(player, prepared, repeatCount, prepared.feasible() ? prepared.quotedAmounts() : Map.of());
    }

    @Nullable
    static Quote reusePreviewForRepeatChange(@Nullable Quote previous, QuestSubmissionSnapshot snapshot,
                                             int requestedRepeat, int currentTick) {
        if (previous == null || !previous.reusableForRepeatChange(snapshot, requestedRepeat, currentTick)) {
            return null;
        }
        return previous.withRepeatCount(requestedRepeat);
    }

    private static void sendPreview(ServerPlayer player, QuestSubmissionPlan.Prepared prepared, int repeatCount,
                                    Map<QuotedVariant, Long> amounts) {
        var questPlan = prepared.preview();
        var snapshot = questPlan.snapshot();
        long questId = snapshot.questId();
        boolean feasible = questPlan.feasible();
        PlanResponse plan = QuestSubmissionPreviewResponse.create(questPlan, prepared.available(), repeatCount);
        RsiCore.LOGGER.info(
                "[RSI-FTBQuests] Preview ready player={} quest={} feasible={} steps={} missing={}",
                player.getGameProfile().getName(), Long.toHexString(questId),
                feasible, plan.steps().size(), questPlan.missing().size());
        var direct = feasible && questPlan.graph().nodes().isEmpty() ? prepared.direct(amounts) : null;
        Map<QuotedVariant, Long> quoted = feasible ? amounts : Map.of();
        PREVIEWS.put(player, new Quote(questId, plan.repeatCount(), MaterialSourceSelection.current(),
                quoted, direct, questPlan.graph().planningRevision(), player.getServer().getTickCount(), snapshot, plan));
        PlanResponsePublisher.send(player, plan, 0L, 0L, MaterialSourceSelection.current());
    }

    public static void execute(ServerPlayer player, long questId) {
        execute(player, questId, 1);
    }

    public static void execute(ServerPlayer player, long questId, int repeatCount) {
        Quote confirmed = PREVIEWS.remove(player);
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        executeIteration(player, questId, endpoint, RSIntegrationConfig.clampServerRepeatCount(repeatCount), confirmed);
    }

    private static void executeIteration(ServerPlayer player, long questId,
                                         CraftStorageEndpoint endpoint, int requested, @Nullable Quote confirmed) {
        // 零步计划直接在任务锁内核对需求并预留，跳过全量库存、扩展报价和递归求解。
        if (confirmed != null && confirmed.matches(questId, requested) && confirmed.direct() != null
                && CraftPlanningRevision.isCurrent(confirmed.direct().revision())) {
            var direct = confirmed.direct();
            var result = FtbQuestSubmissionExecutor.submit(player, questId, endpoint, direct, true);
            if (result == FtbQuestSubmissionExecutor.Result.COMPLETED && direct.snapshot().repeatable()) {
                continueIfNeeded(player, questId, endpoint, requested, confirmed);
            }
            if (result != FtbQuestSubmissionExecutor.Result.REPLAN) return;
        }

        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.findServer(player, questId);
        if (snapshot == null || !snapshot.eligible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return;
        }
        int remaining = snapshot.repeatable() ? requested : 1;
        QuestSubmissionPlan.Prepared plan;
        try {
            plan = FtbQuestSubmissionPlanner.prepare(player, snapshot, endpoint, RSICraftingMaterialSources.Phase.REVALIDATE);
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
            sendPreview(player, plan, remaining, amounts);
            return;
        }
        if (plan.graph().nodes().isEmpty()) {
            if (FtbQuestSubmissionExecutor.submit(player, questId, endpoint, plan.direct(amounts), false)
                    == FtbQuestSubmissionExecutor.Result.COMPLETED) {
                continueIfNeeded(player, questId, endpoint, remaining, confirmed);
            }
            return;
        }

        var sources = MaterialSourceSelection.current();
        AsyncCraftChain chain = new AsyncCraftChain(
                player.getUUID(), player.getServer(), endpoint, plan.graph());
        // 有合成步骤时整张图的初始材料已由合成链取得，完成后只提交实物。
        if (!amounts.isEmpty()) chain.useInitialSourceQuote(plan.sourceQuote().forQuotedVariants(amounts.keySet()));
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
            // 下一轮安排到下一刻，避免多轮提交或规划挤在同一刻掉帧，也让 FTB 先重置任务状态。
            var server = player.getServer();
            var playerId = player.getUUID();
            var sources = MaterialSourceSelection.current();
            server.tell(new TickTask(nextIterationTick(server.getTickCount()), () -> {
                ServerPlayer current = server.getPlayerList().getPlayer(playerId);
                try (var ignored = sources.enter()) {
                    if (current != null) executeIteration(current, questId, endpoint, remaining - 1, confirmed);
                }
            }));
        }
    }

    static int nextIterationTick(int currentTick) {
        return currentTick + 1;
    }

    /** 所有预览分支都必须返回结果，不能只发聊天消息后结束请求。 */
    static void sendPreviewFailure(ServerPlayer player, long questId, int repeatCount,
                                   QuestSubmissionSnapshot snapshot, Component message) {
        PlanResponsePublisher.send(player,
                QuestSubmissionPreviewResponse.failure(questId, repeatCount, snapshot, message), 0L);
    }
}
