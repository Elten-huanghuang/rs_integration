package com.huanghuang.rsintegration.feature.ftbquests;

import com.google.gson.JsonParseException;
import com.huanghuang.rsintegration.core.RsiCore;
import dev.ftb.mods.ftbquests.quest.BaseQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.reward.ChoiceReward;
import dev.ftb.mods.ftbquests.quest.reward.ItemReward;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.loading.FMLEnvironment;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

public final class FtbQuestSubmissionScanner {

    private FtbQuestSubmissionScanner() {}

    /** 客户端分刻读取可变任务文件，不跨刻保存集合迭代器，也不发布半份目录。 */
    public static final class ClientScan {
        private final BaseQuestFile file;
        private final TeamData data;
        private final List<Chapter> chapters;
        private final List<QuestSubmissionSnapshot> previous;
        private final List<QuestSubmissionSnapshot> results = new ArrayList<>();
        private int chapter;
        private int quest;
        private boolean changed;

        public ClientScan(BaseQuestFile file, TeamData data, List<QuestSubmissionSnapshot> previous) {
            this.file = file;
            this.data = data;
            this.previous = previous;
            chapters = data.isLocked() ? List.of() : file.getAllChapters();
        }

        public boolean matches(BaseQuestFile file, TeamData data) {
            return this.file == file && this.data == data;
        }

        @Nullable
        public List<QuestSubmissionSnapshot> advance(int limit, BooleanSupplier hasTime) {
            for (int n = 0; chapter < chapters.size() && n < limit && (n == 0 || hasTime.getAsBoolean()); n++) {
                var quests = chapters.get(chapter).getQuests();
                if (quest >= quests.size()) {
                    chapter++;
                    quest = 0;
                    continue;
                }
                var snapshot = inspect(quests.get(quest++), data, true, true);
                if (!snapshot.eligible()) continue;
                int i = results.size();
                if (!changed && (i >= previous.size() || !snapshot.contentEquals(previous.get(i)))) changed = true;
                results.add(snapshot);
            }
            if (chapter < chapters.size()) return null;
            return changed || results.size() != previous.size() ? Collections.unmodifiableList(results) : previous;
        }
    }

    public static List<QuestSubmissionSnapshot> scanServer(ServerPlayer player) {
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (file == null || file.isLoading()) return List.of();
        TeamData data = TeamData.get(player);
        if (data == null || data.isLocked()) return List.of();
        return scan(file, data, true);
    }

    public static List<QuestSubmissionSnapshot> scan(BaseQuestFile file, TeamData data,
                                                      boolean requireVisibility) {
        if (file == null || file.isLoading() || data == null || data.isLocked()) return List.of();
        List<QuestSubmissionSnapshot> result = new ArrayList<>();
        file.forAllQuests(quest -> {
            QuestSubmissionSnapshot snapshot = inspect(quest, data, requireVisibility, !file.isServerSide());
            if (snapshot.eligible()) result.add(snapshot);
        });
        result.sort(Comparator.comparing(QuestSubmissionSnapshot::title)
                .thenComparingLong(QuestSubmissionSnapshot::questId));
        return List.copyOf(result);
    }

    @Nullable
    public static QuestSubmissionSnapshot findServer(ServerPlayer player, long questId) {
        ServerQuestFile file = ServerQuestFile.INSTANCE;
        if (file == null || file.isLoading()) return null;
        TeamData data = TeamData.get(player);
        if (data == null || data.isLocked()) return null;
        Quest quest = file.getQuest(questId);
        return quest == null ? null : inspect(quest, data, true);
    }

    public static QuestSubmissionSnapshot inspect(Quest quest, TeamData data,
                                                   boolean requireVisibility) {
        return inspect(quest, data, requireVisibility, false);
    }

    private static QuestSubmissionSnapshot inspect(Quest quest, TeamData data,
                                                   boolean requireVisibility, boolean clientDisplay) {
        List<QuestItemRequirement> requirements = new ArrayList<>();
        QuestSubmissionEligibility eligibility = baseEligibility(quest, data, requireVisibility);

        if (eligibility == QuestSubmissionEligibility.ELIGIBLE) {
            for (Task task : quest.getTasksAsList()) {
                if (data.isCompleted(task)) continue;
                if (!(task instanceof ItemTask itemTask)) {
                    if (!isOptionalForProgression(task, data)) {
                        eligibility = QuestSubmissionEligibility.NON_ITEM_TASK_REQUIRED;
                        break;
                    }
                    continue;
                }

                QuestSubmissionEligibility taskEligibility = inspectTask(itemTask);
                if (taskEligibility != QuestSubmissionEligibility.ELIGIBLE) {
                    eligibility = taskEligibility;
                    break;
                }

                long required = itemTask.getMaxProgress();
                long progress = data.getProgress(itemTask);
                if (progress >= required) continue;
                ItemStack display = itemTask.getItemStack();
                List<ItemStack> valid = QuestTaskIngredient.displayItems(
                        display, clientDisplay, itemTask::getValidDisplayItems);
                requirements.add(new QuestItemRequirement(FtbQuestObjectId.getId(itemTask), display, valid,
                        required, progress, true, false, false,
                        isOptionalForProgression(itemTask, data)));
            }
            if (eligibility == QuestSubmissionEligibility.ELIGIBLE && requirements.isEmpty()) {
                eligibility = QuestSubmissionEligibility.NO_REMAINING_ITEM_TASKS;
            }
        }

        ItemStack icon = requirements.isEmpty()
                ? ItemStack.EMPTY : requirements.get(0).displayStack().copy();
        List<QuestItemRewardPreview> itemRewards = quest.getRewards().stream()
                .filter(ItemReward.class::isInstance)
                .map(ItemReward.class::cast)
                .filter(reward -> !reward.getItem().isEmpty())
                .map(reward -> new QuestItemRewardPreview(FtbQuestObjectId.getId(reward),
                        reward.getItem().copyWithCount(Math.max(1, reward.getCount()))))
                .toList();
        boolean hasChoice = quest.getRewards().stream().anyMatch(ChoiceReward.class::isInstance);
        long questId = FtbQuestObjectId.getId(quest);
        return new QuestSubmissionSnapshot(questId, resolveTitle(quest, questId, icon), icon,
                quest.canBeRepeated(), quest.getRequireSequentialTasks(), eligibility,
                requirements, itemRewards, quest.getRewards().size(), hasChoice);
    }

    static String resolveTitle(Quest quest, long questId, ItemStack icon) {
        // FTB 的 getTitle() 会被 Forge 从独立服务端移除。
        if (FMLEnvironment.dist.isClient()) return quest.getTitle().getString();

        String title = quest.getRawTitle().strip();
        if (title.startsWith("{") || title.startsWith("[")) {
            try {
                Component parsed = Component.Serializer.fromJson(title);
                if (parsed != null) title = parsed.getString();
            } catch (JsonParseException ignored) {
                // 普通标题也可以用括号开头。
            }
        }
        if (!title.isBlank()) return title;
        return icon.isEmpty() ? "#" + Long.toHexString(questId) : icon.getHoverName().getString();
    }

    /** 兼容 FTB Quests 2001.4.13 的无参接口和 2001.4.22 的 TeamData 接口。 */
    private static boolean isOptionalForProgression(Task task, TeamData data) {
        try {
            Method method;
            try {
                method = task.getClass().getMethod("isOptionalForProgression", TeamData.class);
                return (Boolean) method.invoke(task, data);
            } catch (NoSuchMethodException ignored) {
                method = task.getClass().getMethod("isOptionalForProgression");
                return (Boolean) method.invoke(task);
            }
        } catch (ReflectiveOperationException | ClassCastException e) {
            RsiCore.LOGGER.warn("[RSI-FTBQuests] Failed to inspect optional task state for {}",
                    FtbQuestObjectId.getId(task), e);
            return false;
        }
    }

    private static QuestSubmissionEligibility baseEligibility(Quest quest, TeamData data,
                                                               boolean requireVisibility) {
        if (data.isLocked()) return QuestSubmissionEligibility.TEAM_DATA_LOCKED;
        if (data.isCompleted(quest) && !quest.canBeRepeated()) {
            return QuestSubmissionEligibility.QUEST_ALREADY_COMPLETED;
        }
        if (!data.canStartTasks(quest)) return QuestSubmissionEligibility.QUEST_NOT_STARTABLE;
        if (requireVisibility && !quest.isVisible(data)) return QuestSubmissionEligibility.QUEST_HIDDEN;
        if (quest.getRequireSequentialTasks()) return QuestSubmissionEligibility.SEQUENTIAL_TASKS_UNSUPPORTED;
        return QuestSubmissionEligibility.ELIGIBLE;
    }

    static QuestSubmissionEligibility inspectTask(ItemTask task) {
        if (task.isTaskScreenOnly()) return QuestSubmissionEligibility.TASK_SCREEN_ONLY;
        if (task.isOnlyFromCrafting()) return QuestSubmissionEligibility.CRAFTING_ONLY_TASK_UNSUPPORTED;
        if (!task.consumesResources()) return QuestSubmissionEligibility.NON_CONSUMING_TASK_UNSUPPORTED;
        if (task.getMaxProgress() <= 0L || task.getItemStack().isEmpty()) {
            return QuestSubmissionEligibility.INVALID_ITEM_TASK;
        }
        return QuestSubmissionEligibility.ELIGIBLE;
    }
}
