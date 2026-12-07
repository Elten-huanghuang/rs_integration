package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class PlanMaterialBill {
    private PlanMaterialBill() {}

    /** 草稿只统计树上已有的未分配端口；展示变体不是整单缺料或可执行供料的证明。 */
    public static Map<IngredientKey, Long> draftGaps(PlanResponse plan) {
        if (!plan.outcome().incomplete()) return Map.of();
        Map<IngredientKey, Long> gaps = new LinkedHashMap<>();
        if (plan.graph() != null) {
            plan.graph().visitUnresolvedDemand((stack, quantity) -> mergeDemand(gaps, stack, quantity));
        } else {
            plan.materials().forEach((key, value) -> {
                if (value.missingCount() > 0L) gaps.put(key, value.missingCount());
            });
        }
        return Collections.unmodifiableMap(gaps);
    }

    public static Map<IngredientKey, Long> pendingRoots(PlanResponse plan) {
        if (!plan.outcome().incomplete() || plan.graph() == null) return Map.of();
        Map<IngredientKey, Long> pending = new LinkedHashMap<>();
        for (var root : plan.graph().roots()) {
            if (root.pending()) mergeDemand(pending, root.display(), root.quantity());
        }
        return Collections.unmodifiableMap(pending);
    }

    /** 草稿只汇总已分配的外部材料，不把未结算的需求提示当成缺料。 */
    static Map<IngredientKey, PlanResponse.Availability> completedAllocations(
            @Nullable PlanGraphView graph, Map<StackKey, Long> snapshotStock) {
        if (graph == null) return Map.of();
        Map<IngredientKey, Long> needed = new LinkedHashMap<>();
        graph.visitInitialAllocations((stack, count) -> mergeDemand(needed, stack, count));
        Map<IngredientKey, Long> extensionAmounts = graph.extensionAmounts();
        Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
        needed.forEach((key, count) -> {
            long available = SaturatingLongMath.add(snapshotStock.getOrDefault(StackKey.of(key.stack(1), true), 0L),
                    extensionAmounts.getOrDefault(key, 0L));
            materials.put(key, new PlanResponse.Availability(count, available, 0L));
        });
        return Collections.unmodifiableMap(materials);
    }

    private static void mergeDemand(Map<IngredientKey, Long> demand,
                                    ItemStack material, long quantity) {
        if (material == null || material.isEmpty() || quantity <= 0L) return;
        IngredientKey key = IngredientKey.of(material);
        demand.merge(key, quantity, SaturatingLongMath::add);
    }
}
