package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.feature.ftbquests.FtbQuestSubmissionScanner.ClientScan;
import com.huanghuang.rsintegration.feature.ftbquests.QuestItemRequirement;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;
import com.huanghuang.rsintegration.feature.ftbquests.client.QuestRecipeRefreshState;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.recipe.BasicEmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.emi.emi.runtime.EmiReloadManager;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** 纯 EMI（未安装 JEI）模式下的 FTB Quests 任务一键提交配方页。 */
public final class EmiFtbQuestSupport {
    static final ResourceLocation CATEGORY_ID =
            new ResourceLocation(RsiCore.MOD_ID, "ftb_quest_submission");
    private static final int WIDTH = 150;
    private static final int HEIGHT = 72;

    private static QuestRecipeRefreshState refresh = new QuestRecipeRefreshState();
    private static final AtomicBoolean DIRTY = new AtomicBoolean();
    private static ClientScan scan;

    private EmiFtbQuestSupport() {}

    public static void requestRefresh() {
        DIRTY.set(true);
    }

    static boolean openSubmission(QuestSubmissionSnapshot snapshot) {
        if (!EmiReloadManager.isLoaded() || Minecraft.getInstance().player == null) return false;
        var manager = EmiApi.getRecipeManager();
        var indexed = manager.getRecipe(QuestSubmissionTargetIds.of(snapshot.questId()));
        if (indexed instanceof FtbQuestEmiRecipe recipe && recipe.snapshot == snapshot) {
            EmiApi.displayRecipe(recipe);
            return true;
        }
        // 进度变化不触发全量重载。新解锁的任务也可以直接用最新快照打开。
        for (var category : manager.getCategories()) {
            if (CATEGORY_ID.equals(category.getId())) {
                EmiApi.displayRecipe(new FtbQuestEmiRecipe(category, snapshot));
                return true;
            }
        }
        return false;
    }

    static void resetSession() {
        refresh = new QuestRecipeRefreshState();
        DIRTY.set(false);
        scan = null;
    }

    // 只在客户端主线程访问任务文件和队伍。空任务列表也算完成扫描，等下次事件再检查。
    static List<QuestSubmissionSnapshot> update(List<QuestSubmissionSnapshot> previous) {
        if (DIRTY.getAndSet(false)) refresh.requestRefresh();
        var file = ClientQuestFile.exists() ? ClientQuestFile.INSTANCE : null;
        var data = file == null ? null : file.selfTeamData;
        boolean loading = file != null && file.isLoading();
        if (scan != null && (loading || !scan.matches(file, data))) scan = null;
        if (scan == null) {
            if (!refresh.tick(file, data, loading)) return previous;
            scan = new ClientScan(file, data, previous);
            // 扫描期间的新请求留到下一轮，不能在完成时一起清掉。
            refresh.refreshed();
        }
        long start = System.nanoTime();
        var next = scan.advance(64, () -> System.nanoTime() - start < 500_000L);
        if (next == null) return previous;
        scan = null;
        return next;
    }

    static final class FtbQuestEmiRecipe extends BasicEmiRecipe implements EmiBackedRecipe {
        private final QuestSubmissionSnapshot snapshot;
        private final List<EmiIngredient> visibleInputs = new ArrayList<>();
        private final List<EmiStack> visibleRewards = new ArrayList<>();

        FtbQuestEmiRecipe(EmiRecipeCategory category, QuestSubmissionSnapshot snapshot) {
            super(category, QuestSubmissionTargetIds.of(snapshot.questId()), WIDTH, HEIGHT);
            this.snapshot = snapshot;
            for (var item : snapshot.itemRewards()) {
                EmiStack reward = EmiStack.of(item.stack());
                if (visibleRewards.size() < 4) visibleRewards.add(reward);
                outputs.add(reward);
            }
            for (QuestItemRequirement req : snapshot.requirements()) {
                List<EmiStack> stacks = req.validDisplayItems().isEmpty()
                        ? List.of(EmiStack.of(req.displayStack().copyWithCount(1)))
                        : req.validDisplayItems().stream()
                        .map(stack -> EmiStack.of(stack.copyWithCount(1))).toList();
                EmiIngredient ingredient = EmiIngredient.of(stacks, Math.max(1L, req.remaining()));
                if (visibleInputs.size() < 6) visibleInputs.add(ingredient);
                inputs.add(ingredient);
                // EMI 的 R 只查输出。复用数量为 1 的候选栈做索引，不放入奖励槽，也不参与合成树。
                outputs.addAll(stacks);
            }
        }

        @Override public boolean supportsRecipeTree() { return false; }
        @Override public boolean hideCraftable() { return true; }

        @Override
        public Object rsi$sourceRecipe() {
            return snapshot;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            Minecraft mc = Minecraft.getInstance();
            String title = mc != null && mc.font != null
                    ? mc.font.plainSubstrByWidth(snapshot.title(), WIDTH - 4)
                    : snapshot.title();
            widgets.addText(Component.literal(title), 2, 2, 0x404040, false);
            widgets.addText(Component.translatable(snapshot.repeatable()
                    ? "rsi.jei.ftb_quest_repeatable" : "rsi.jei.ftb_quest_once"), 2, 12, 0x707070, false);

            int startX = Math.max(2, (WIDTH - visibleInputs.size() * 22) / 2);
            for (int i = 0; i < visibleInputs.size(); i++) {
                widgets.addSlot(visibleInputs.get(i), startX + i * 22, 23);
            }
            int rewardStartX = Math.max(2, (WIDTH - visibleRewards.size() * 22) / 2);
            for (int i = 0; i < visibleRewards.size(); i++) {
                widgets.addSlot(visibleRewards.get(i), rewardStartX + i * 22, 51).recipeContext(this);
            }
        }
    }
}
