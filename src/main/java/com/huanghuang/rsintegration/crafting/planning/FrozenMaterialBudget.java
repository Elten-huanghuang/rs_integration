package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Budget;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 搜索请求独享的报价索引和预算；报价身份不会进入实物库存。 */
public final class FrozenMaterialBudget {
    private final StockSnapshot snapshot;
    private final Budget budget;
    private final Map<ResourceLocation, List<MaterialRef>> byItem = new LinkedHashMap<>();
    private final Map<MaterialRef, StackKey> identities = new LinkedHashMap<>();

    FrozenMaterialBudget(StockSnapshot snapshot, Runnable checkpoint) {
        this.snapshot = snapshot;
        budget = snapshot.budget();
        for (StackKey key : snapshot.variants()) {
            checkpoint.run();
            ResourceLocation item = BuiltInRegistries.ITEM.getKey(key.item());
            if (item == null) continue;
            MaterialRef material = new MaterialRef(item, key.tag());
            identities.put(material, key);
            byItem.computeIfAbsent(item, ignored -> new ArrayList<>()).add(material);
        }
    }

    /** 仅供缺料证明。即使每种报价都能独享初始余额仍然缺料，才可提前结束搜索。 */
    Map<MaterialRef, Long> supplyUpperBound(Map<MaterialRef, Long> physical, Runnable checkpoint) {
        Map<MaterialRef, Long> totals = new LinkedHashMap<>();
        identities.forEach((material, key) -> {
            checkpoint.run();
            long extra = snapshot.supplyUpperBound(key);
            if (extra <= 0L) return;
            long count = physical.getOrDefault(material, 0L);
            totals.put(material, count + Math.min(Long.MAX_VALUE - count, extra));
        });
        return StockViews.DeltaStockMap.of(physical, totals);
    }

    List<MaterialRef> matching(IngredientRef demand, List<ResourceLocation> items, Runnable checkpoint) {
        List<MaterialRef> result = new ArrayList<>();
        for (ResourceLocation item : items) {
            for (MaterialRef material : byItem.getOrDefault(item, List.of())) {
                checkpoint.run();
                if (ImmutableRecipeGraphProjector.matchesIngredient(material, demand)) result.add(material);
            }
        }
        return result;
    }

    int mark() {
        return budget.mark();
    }

    void rollback(int mark) {
        budget.rollback(mark);
    }

    List<Share> take(MaterialRef material, long count) {
        StackKey key = identities.get(material);
        return key == null || count == 0L ? List.of() : budget.take(key, count);
    }

    long count(MaterialRef material, long limit) {
        int mark = mark();
        try {
            return take(material, limit).stream().mapToLong(Share::count).sum();
        } finally {
            rollback(mark);
        }
    }
}
