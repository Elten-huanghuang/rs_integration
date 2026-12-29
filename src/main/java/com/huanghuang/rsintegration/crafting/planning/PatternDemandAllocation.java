package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/** 样板净额只读取既有实物余量、使用既有报价预算；不另建库存。 */
final class PatternDemandAllocation {
    private PatternDemandAllocation() {}

    static boolean canTryFullStock(IngredientRef demand) {
        return demand.role() == DemandRole.CONSUMED && demand.slotBinding() == null
                && demand.transition() == null && demand.recursive();
    }

    static boolean supports(IngredientRef demand) {
        if (!canTryFullStock(demand) || demand.alternatives().size() != 1
                || demand.mixedModes() || demand.nbtMatchMode() != NbtMatchMode.EXACT
                && demand.nbtMatchMode() != NbtMatchMode.STACK_IDENTITY
                && demand.nbtMatchMode() != NbtMatchMode.ANY) return false;
        var material = demand.alternatives().get(0);
        return material.isItem() && !material.runtimeNbt() && !material.constrainedNbt();
    }

    record Selection(Map<MaterialRef, Long> physical, List<Share> shares, long pending) {
        Selection {
            physical = Map.copyOf(physical);
            shares = List.copyOf(shares);
        }
    }

    /**
     * 现货与报价沿用消费端的匹配条件（包括 ANY 的实际变体）。
     * 余量始终指向原始样板目标，不能把某个已用库存变体改成新的委托目标。
     * 仅在调用方持有搜索帧撤销点时使用；报价额度由原预算登记和回滚。
     */
    static Selection take(IngredientRef demand, List<MaterialRef> physical,
                          ToLongFunction<MaterialRef> available, @Nullable FrozenMaterialBudget budget,
                          List<MaterialRef> quoted, Runnable checkpoint) {
        long pending = demand.count();
        Map<MaterialRef, Long> amounts = new LinkedHashMap<>();
        for (MaterialRef material : physical) {
            checkpoint.run();
            long quantity = Math.min(pending, available.applyAsLong(material));
            if (quantity > 0L) amounts.put(material, quantity);
            pending -= quantity;
            if (pending == 0L) break;
        }
        List<Share> shares = new ArrayList<>();
        if (budget != null) {
            for (MaterialRef material : quoted) {
                if (pending == 0L) break;
                checkpoint.run();
                for (Share share : budget.take(material, pending)) {
                    shares.add(share);
                    pending = Math.subtractExact(pending, share.count());
                }
            }
        }
        return new Selection(amounts, shares, pending);
    }
}
