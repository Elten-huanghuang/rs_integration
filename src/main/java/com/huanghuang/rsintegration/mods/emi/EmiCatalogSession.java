package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;

import javax.annotation.Nullable;
import java.util.List;

/** 每次连接独立持有目录。主线程发布不可变列表，EMI 工作线程只读取一次完整快照。 */
final class EmiCatalogSession {
    record Snapshot(List<FluidContainerRecipe> fluids, List<QuestSubmissionSnapshot> quests) {}

    private volatile Snapshot latest = new Snapshot(List.of(), List.of());
    private volatile Snapshot indexed;
    private boolean fluidRequested;
    private boolean questRequested;
    private int pendingTicks;

    Snapshot latest() {
        return latest;
    }

    @Nullable
    QuestSubmissionSnapshot submission(long questId, long taskId) {
        for (var quest : latest.quests()) {
            if (quest.questId() != questId) continue;
            for (var requirement : quest.requirements()) {
                if (requirement.taskId() == taskId) return quest;
            }
            break;
        }
        return null;
    }

    void publish(@Nullable List<FluidContainerRecipe> fluids, List<QuestSubmissionSnapshot> quests) {
        if (fluids == null) fluids = List.of();
        if (fluids != latest.fluids() || quests != latest.quests()) {
            latest = new Snapshot(fluids, quests);
        }
    }

    Snapshot forIndexing() {
        Snapshot snapshot = latest;
        indexed = snapshot;
        return snapshot;
    }

    boolean needsReload(boolean loaded) {
        Snapshot current = indexed;
        if (!loaded || current == null) return false;
        boolean fluids = !fluidRequested && current.fluids().isEmpty() && !latest.fluids().isEmpty();
        boolean quests = !questRequested && current.quests().isEmpty() && !latest.quests().isEmpty();
        if (!fluids && !quests) {
            pendingTicks = 0;
            return false;
        }
        // 给另一类目录一秒合并窗口。每类只补首次迟到的数据，普通进度包不重载 EMI。
        if (++pendingTicks < 20 && !(fluids && quests)) return false;
        pendingTicks = 0;
        fluidRequested |= fluids;
        questRequested |= quests;
        return true;
    }
}
