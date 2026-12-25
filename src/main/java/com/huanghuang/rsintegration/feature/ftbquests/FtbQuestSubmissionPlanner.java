package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FtbQuestSubmissionPlanner {

    private FtbQuestSubmissionPlanner() {}

    public static QuestSubmissionPlan plan(ServerPlayer player,
                                            QuestSubmissionSnapshot snapshot,
                                            CraftStorageEndpoint endpoint) {
        return prepare(player, snapshot, endpoint, RSICraftingMaterialSources.Phase.REVALIDATE).preview();
    }

    static QuestSubmissionPlan.Prepared prepare(ServerPlayer player, QuestSubmissionSnapshot snapshot,
                                                CraftStorageEndpoint endpoint, RSICraftingMaterialSources.Phase phase) {
        var level = player.serverLevel();
        var file = ServerQuestFile.INSTANCE;
        var supply = RevalidationStock.readForPlanning(player, endpoint, PlanningPreferences.empty(),
                QuestSubmissionTargetIds.of(snapshot.questId()), phase);
        Map<StackKey, Long> available = QuestWallet.mergeAvailable(player, supply.physical().counts());
        var quote = supply.quote();
        List<IngredientSpec> specs = new ArrayList<>();
        List<String> overflow = new ArrayList<>();
        for (QuestItemRequirement requirement : snapshot.requirements()) {
            if (!(file.getTask(requirement.taskId()) instanceof ItemTask task)) {
                throw new IllegalStateException("FTB item task no longer exists: " + requirement.taskId());
            }
            int remaining = boundedCount(requirement.remaining(), overflow,
                    requirement.displayStack().getDescriptionId());
            if (remaining <= 0) continue;
            ItemStack configured = task.getItemStack();
            // 过滤器任务的真实候选集合由 FrozenMaterialPlanning 在冻结阶段统一扫描一次，不在此重复扫全服配方。
            var ingredient = QuestTaskIngredient.forTask(task, List.of(configured));
            specs.add(new IngredientSpec(ingredient, remaining));
        }

        List<String> missing = new ArrayList<>(overflow);
        var graph = CraftPlanningApplicationService.planMaterials(specs, available, level, player, missing,
                RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS.get(), quote);
        return new QuestSubmissionPlan.Prepared(snapshot, graph, available,
                missing.stream().distinct().toList(), quote);
    }

    /** 数量超出 int 范围时只记录物品翻译键；附加数量会导致客户端无法查找翻译。 */
    private static int boundedCount(long count, List<String> errors, String descriptionId) {
        if (count > Integer.MAX_VALUE) {
            errors.add(descriptionId);
            return Integer.MAX_VALUE;
        }
        return (int) Math.max(0L, count);
    }
}
