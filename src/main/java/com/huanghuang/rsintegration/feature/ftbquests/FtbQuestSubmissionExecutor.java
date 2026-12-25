package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.core.RsiCore;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.reward.ChoiceReward;
import dev.ftb.mods.ftbquests.quest.reward.CustomReward;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class FtbQuestSubmissionExecutor {

    private static final Set<LockKey> ACTIVE = ConcurrentHashMap.newKeySet();
    private static final Method CHECK_REPEATABLE = findCheckRepeatable();

    /** 只有还没开始扣料时可以放弃预览并重新规划。 */
    enum Result { COMPLETED, REPLAN, FAILED }

    private FtbQuestSubmissionExecutor() {}

    public static boolean submit(ServerPlayer player, long questId, INetwork network) {
        return submit(player, questId,
                network == null ? null : CraftStorageEndpoints.fromResolvedNetwork(network));
    }

    public static boolean submit(ServerPlayer player, long questId,
                               CraftStorageEndpoint endpoint) {
        return submit(player, questId, endpoint, null, false) == Result.COMPLETED;
    }

    static Result submit(ServerPlayer player, long questId, CraftStorageEndpoint endpoint,
                         @Nullable QuestSubmissionPlan.Direct directPlan, boolean fromPreview) {
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        TeamData data = TeamData.get(player);
        if (file == null || file.isLoading() || data == null || data.isLocked()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return Result.FAILED;
        }
        Quest quest = file.getQuest(questId);
        if (quest == null) return Result.FAILED;
        LockKey key = new LockKey(data.getTeamId(), questId);
        if (!ACTIVE.add(key)) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.busy");
            return Result.FAILED;
        }
        try {
            final Result[] completed = {Result.FAILED};
            file.withPlayerContext(player,
                    () -> completed[0] = submitLocked(player, data, quest, endpoint, directPlan, fromPreview));
            return completed[0];
        } finally {
            ACTIVE.remove(key);
        }
    }

    private static Result submitLocked(ServerPlayer player, TeamData data, Quest quest,
                                       CraftStorageEndpoint endpoint, @Nullable QuestSubmissionPlan.Direct directPlan,
                                       boolean fromPreview) {
        QuestSubmissionSnapshot snapshot = FtbQuestSubmissionScanner.inspect(quest, data, true);
        if (!snapshot.eligible()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.not_eligible");
            return Result.FAILED;
        }
        if (directPlan != null && (!snapshot.contentEquals(directPlan.snapshot())
                || snapshot.requirements().size() != directPlan.allocations().size())) {
            if (fromPreview) return Result.REPLAN;
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.material_changed");
            return Result.FAILED;
        }

        Map<Long, ItemTask> tasks = new HashMap<>();
        for (var task : quest.getTasksAsList()) {
            if (task instanceof ItemTask itemTask) tasks.put(FtbQuestObjectId.getId(itemTask), itemTask);
        }

        try (QuestSubmissionEscrow escrow = new QuestSubmissionEscrow(player, endpoint, directPlan)) {
            for (int i = 0; i < snapshot.requirements().size(); i++) {
                QuestItemRequirement requirement = snapshot.requirements().get(i);
                ItemTask task = tasks.get(requirement.taskId());
                if (task == null) return Result.FAILED;
                int remaining = Math.toIntExact(requirement.remaining());
                // 展示列表不能完整表达 NBT、标签和自定义条件，扣料必须使用 FTB 原生匹配器。
                var ingredient = QuestTaskIngredient.forTask(task, List.of(requirement.displayStack()));
                boolean reserved = directPlan == null
                        ? escrow.reserve(requirement.taskId(), ingredient, remaining)
                        : escrow.reservePlanned(requirement.taskId(), ingredient, remaining,
                                directPlan.allocations().get(i));
                if (!reserved) {
                    if (fromPreview) return Result.REPLAN;
                    RsiCore.LOGGER.warn(
                            "[RSI-FTBQuests] Escrow reservation failed task={} remaining={} display={}",
                            FtbQuestObjectId.getId(task), remaining, requirement.displayStack());
                    RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.material_changed");
                    return Result.FAILED;
                }
            }
            boolean ready = directPlan == null || directPlan.sourceQuote().isEmpty()
                    || escrow.reserveSources(directPlan, fromPreview);
            if (!ready && fromPreview) return Result.REPLAN;
            if (!ready || !escrow.commit()) {
                RsiCore.LOGGER.warn("[RSI-FTBQuests] Escrow commit failed quest={} requirements={}",
                        FtbQuestObjectId.getId(quest), snapshot.requirements().size());
                RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.material_changed");
                return Result.FAILED;
            }

            boolean questCompleted;
            try (QuestSubmissionAutoCompletionContext.Scope ignored =
                         QuestSubmissionAutoCompletionContext.open()) {
                for (QuestItemRequirement requirement : snapshot.requirements()) {
                    ItemTask task = tasks.get(requirement.taskId());
                    QuestSubmissionEscrow.Entry entry = escrow.entry(FtbQuestObjectId.getId(task));
                    long before = data.getProgress(task);
                    long expected = QuestProgressSettlement.expectedAccepted(
                            before, task.getMaxProgress(), entry.count());
                    List<ItemStack> extracted = escrow.committedStacks(entry);
                    if (data.isLocked() || data.isCompleted(task) || expected != entry.count()
                            || extracted.stream().mapToLong(ItemStack::getCount).sum() != entry.count()
                            || extracted.stream().anyMatch(stack -> !task.test(stack))) {
                        RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.material_changed");
                        return Result.FAILED;
                    }
                    // 所有实物通过原生匹配后一次回写进度，不把不同变体伪装成同一个栈。
                    data.addProgress(task, entry.count());
                    long accepted = data.getProgress(task) - before;
                    boolean completed = data.isCompleted(task);
                    if (accepted > 0L || completed) escrow.settle(entry);
                    if (accepted != entry.count() && !completed) {
                        RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.material_changed");
                        return Result.FAILED;
                    }
                }
                questCompleted = data.isCompleted(quest);
            }
            if (!questCompleted) {
                RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.error.partial");
                return Result.FAILED;
            }
            ensureCompletionTimestamps(data, quest, tasks.values());
        }
        claimSafeRewards(player, data, quest);
        RsiChatNotifier.sendSuccess(player, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.complete", snapshot.title());
        return Result.COMPLETED;
    }

    private static void claimSafeRewards(ServerPlayer player, TeamData data, Quest quest) {
        for (Reward reward : quest.getRewards()) {
            if (reward instanceof ChoiceReward || reward instanceof CustomReward) continue;
            if (data.isRewardBlocked(reward)) continue;
            if (!data.getClaimType(player.getUUID(), reward).canClaim()) continue;
            data.claimReward(player, reward, true);
        }
        checkRepeatable(quest, data, player.getUUID());
    }

    private static void ensureCompletionTimestamps(TeamData data, Quest quest,
                                                    Iterable<ItemTask> tasks) {
        Date completedAt = new Date();
        for (ItemTask task : tasks) {
            if (data.isCompleted(task)) ensureCompletionTimestamp(data, task, completedAt);
        }
        if (data.isCompleted(quest)) ensureCompletionTimestamp(data, quest, completedAt);
    }

    private static void ensureCompletionTimestamp(TeamData data, Object questObject,
                                                  Date completedAt) {
        long id = FtbQuestObjectId.getId(questObject);
        if (data.getCompletedTime(id).isEmpty()) data.setCompleted(id, completedAt);
    }

    private static Method findCheckRepeatable() {
        try {
            return Quest.class.getMethod("checkRepeatable", TeamData.class, UUID.class);
        } catch (NoSuchMethodException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    /** FTB Quests 2001.4.10/13 返回 void，2001.4.20/22 返回 boolean。 */
    private static void checkRepeatable(Quest quest, TeamData data, UUID playerId) {
        try {
            CHECK_REPEATABLE.invoke(quest, data, playerId);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("Cannot invoke FTB Quests repeat reset", exception);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("FTB Quests repeat reset failed", cause);
        }
    }

    private record LockKey(UUID teamId, long questId) {}

}
