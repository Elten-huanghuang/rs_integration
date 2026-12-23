package com.huanghuang.rsintegration.feature.ftbquests;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 提交目标和所需材料分开展示；仅 FTB 任务自身可以判定物品是否合格。 */
public final class QuestSubmissionPreviewResponse {
    private QuestSubmissionPreviewResponse() {}

    static PlanResponse create(QuestSubmissionPlan plan, Map<StackKey, Long> available, int repeatCount) {
        var snapshot = plan.snapshot();
        // 扫描快照的图标通常是第一项材料，直接用作目标会让任务看起来像在合成材料本身。
        ItemStack target = snapshot.itemRewards().stream().map(QuestItemRewardPreview::stack)
                .filter(stack -> !stack.isEmpty()).findFirst().map(stack -> stack.copyWithCount(1))
                .orElseGet(() -> new ItemStack(Items.BOOK).setHoverName(Component.literal(snapshot.title())));
        return new PlanResponse(plan.feasible(), snapshot.title(), target,
                List.of(), plan.materials(), plan.missing(), QuestSubmissionTargetIds.of(snapshot.questId()).toString(),
                "ftb_quest_submission", null, 0, 0, 0,
                mismatchWarnings(plan, available), RSIntegrationConfig.clampServerRepeatCount(repeatCount),
                null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null, plan.graphView());
    }

    private static List<Component> mismatchWarnings(QuestSubmissionPlan plan, Map<StackKey, Long> available) {
        if (plan.feasible() || available.isEmpty()) return List.of();
        Set<Component> warnings = new LinkedHashSet<>();
        for (var root : plan.graph().rootDemands()) {
            // 已分配的根可能只保留了求解器选中的变体，不能拿它代替原任务判定其他库存。
            if (root.unresolvedQuantity() == 0 || !(root.ingredient() instanceof QuestTaskIngredient task)) continue;
            var display = root.displayHint();
            if (display.isEmpty()) continue;
            long rejected = 0;
            for (var entry : available.entrySet()) {
                if (entry.getKey().item() == display.getItem() && entry.getValue() > 0
                        && !task.test(entry.getKey().toStack())) {
                    rejected = SaturatingLongMath.add(rejected, entry.getValue());
                }
            }
            if (rejected > 0) {
                warnings.add(Component.translatable("rsi.ftb_quest.variant_mismatch", display.getHoverName(), rejected));
            }
        }
        return List.copyOf(warnings);
    }

    static PlanResponse failure(long questId, int repeatCount,
                                QuestSubmissionSnapshot snapshot, Component message) {
        String title = snapshot == null ? "FTB Quests" : snapshot.title();
        ItemStack target = snapshot == null ? ItemStack.EMPTY : snapshot.icon();
        return new PlanResponse(false, title, target, List.of(), Map.of(), List.of(),
                QuestSubmissionTargetIds.of(questId).toString(), "ftb_quest_submission", null,
                0, 0, 0, List.of(message), RSIntegrationConfig.clampServerRepeatCount(repeatCount),
                null, null, null, 0L, false, false, false, null, Set.of(), Map.of(),
                null, null, true, List.of());
    }
}
