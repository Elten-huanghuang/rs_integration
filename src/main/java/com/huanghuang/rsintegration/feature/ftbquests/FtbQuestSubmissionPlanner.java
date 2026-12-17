package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import dev.ftb.mods.ftbquests.integration.item_filtering.ItemMatchingSystem;
import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.task.ItemTask;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class FtbQuestSubmissionPlanner {

    private FtbQuestSubmissionPlanner() {}

    public static QuestSubmissionPlan plan(ServerPlayer player,
                                            QuestSubmissionSnapshot snapshot,
                                            CraftStorageEndpoint endpoint) {
        return plan(player, snapshot, endpoint, RSICraftingMaterialSources.Phase.REVALIDATE);
    }

    static QuestSubmissionPlan plan(ServerPlayer player, QuestSubmissionSnapshot snapshot,
                                    CraftStorageEndpoint endpoint, RSICraftingMaterialSources.Phase phase) {
        var level = player.serverLevel();
        var file = ServerQuestFile.INSTANCE;
        var supply = RevalidationStock.readForPlanning(player, endpoint, PlanningPreferences.empty(),
                QuestSubmissionTargetIds.of(snapshot.questId()), phase);
        Map<StackKey, Long> available = QuestWallet.mergeAvailable(player, supply.physical().counts());
        var quote = supply.quote();
        List<IngredientSpec> specs = new ArrayList<>();
        List<String> overflow = new ArrayList<>();
        Set<StackKey> filterProbes = null;
        for (QuestItemRequirement requirement : snapshot.requirements()) {
            if (!(file.getTask(requirement.taskId()) instanceof ItemTask task)) {
                throw new IllegalStateException("FTB item task no longer exists: " + requirement.taskId());
            }
            int remaining = boundedCount(requirement.remaining(), overflow,
                    requirement.displayStack().getDescriptionId());
            if (remaining <= 0) continue;
            ItemStack configured = task.getItemStack();
            List<ItemStack> candidates = List.of(configured);
            if (ItemMatchingSystem.INSTANCE.isItemFilter(configured)) {
                if (filterProbes == null) {
                    // 只读服务端已有的产物索引，不触发创造模式标签页或重新遍历配方。
                    Set<StackKey> probes = new LinkedHashSet<>(available.keySet());
                    probes.addAll(quote.variants());
                    for (Item item : RecipeIndex.get(level).keySet()) {
                        probes.add(new StackKey(item, null));
                    }
                    for (var output : ImmutableRecipeGraphProjector.capture(level).recipesByOutput().keySet()) {
                        if (!output.isItem() || output.runtimeNbt()) continue;
                        BuiltInRegistries.ITEM.getOptional(output.itemId()).ifPresent(item ->
                                probes.add(new StackKey(item, output.nbt())));
                    }
                    filterProbes = probes;
                }
                candidates = QuestTaskIngredient.matchingCandidates(configured, task, filterProbes.stream());
            }
            var ingredient = new QuestTaskIngredient(task, candidates);
            specs.add(new IngredientSpec(ingredient, remaining));
        }

        List<String> missing = new ArrayList<>(overflow);
        var graph = CraftPlanningApplicationService.planMaterials(specs, available, level, player, missing,
                RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS.get(), quote);
        var view = PlanGraphProjection.from(graph);
        return new QuestSubmissionPlan(snapshot, graph, view, PlanMaterialSummary.buildGraphNetMaterials(view, available),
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
