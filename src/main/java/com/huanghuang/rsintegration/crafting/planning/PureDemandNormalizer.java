package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PureDemandNormalizer {
    private PureDemandNormalizer() {}

    static List<IngredientRef> mergeEquivalent(List<IngredientRef> demands) {
        int size = demands.size();
        if (size < 2) return List.copyOf(demands);
        // 委托分配必须保留各原始消费端口（含普通锁定的兄弟端口）。
        for (var demand : demands) if (demand.patternBoundary() != null) return List.copyOf(demands);

        // 快速路径：若端口均无重复单选项且无需去重，直接零分配返回。
        boolean canFastReturn = true;
        for (int i = 0; i < size; i++) {
            IngredientRef d = demands.get(i);
            if (d.slotBinding() != null || d.mixedModes() || d.transition() != null) {
                return List.copyOf(demands);
            }
            if (d.alternatives().size() != 1) {
                canFastReturn = false;
                break;
            }
        }
        if (canFastReturn && size <= 16) {
            boolean duplicate = false;
            outer: for (int i = 0; i < size; i++) {
                IngredientRef a = demands.get(i);
                MaterialRef am = a.alternatives().get(0);
                for (int j = i + 1; j < size; j++) {
                    IngredientRef b = demands.get(j);
                    if (a.nbtMatchMode() == b.nbtMatchMode() && a.rawTagIdentity() == b.rawTagIdentity() && a.role() == b.role()
                            && a.recursive() == b.recursive() && am.equals(b.alternatives().get(0))) {
                        duplicate = true;
                        break outer;
                    }
                }
            }
            if (!duplicate) return List.copyOf(demands);
        } else if (canFastReturn) {
            // 宽配方通常是不同的单选端口。材料不重复即可证明无需合并；有重叠仍走完整语义键。
            var seen = new ObjectOpenHashSet<MaterialRef>(size);
            for (int i = 0; i < size; i++) {
                if (!seen.add(demands.get(i).alternatives().get(0))) break;
            }
            if (seen.size() == size) return List.copyOf(demands);
        }

        Map<DemandKey, AccumulatedDemand> merged = new LinkedHashMap<>(size * 4 / 3 + 1);
        for (int i = 0; i < size; i++) {
            IngredientRef demand = demands.get(i);
            // 保留机器整张槽位布局，不能合并相邻的同谓词端口。
            if (demand.slotBinding() != null || demand.mixedModes() || demand.transition() != null) return List.copyOf(demands);
            // 键只在本次合并期间使用；同一份有序集合同时负责判等和保留首现顺序。
            var alternatives = demand.alternatives();
            Set<MaterialRef> distinct = alternatives.size() == 1
                    ? Set.of(alternatives.get(0)) : new LinkedHashSet<>(alternatives);
            DemandKey key = new DemandKey(distinct,
                    demand.nbtMatchMode(), demand.role(), demand.recursive(), demand.rawTagIdentity());
            AccumulatedDemand accumulated = merged.get(key);
            if (accumulated == null) {
                merged.put(key, new AccumulatedDemand(
                        distinct.size() == alternatives.size() ? alternatives : List.copyOf(distinct), demand.count(),
                        demand.nbtMatchMode(), demand.role(), demand.recursive(), demand.rawTagIdentity()));
            } else {
                accumulated.add(demand.count());
            }
        }

        List<IngredientRef> normalized = new ArrayList<>(merged.size());
        for (AccumulatedDemand demand : merged.values()) {
            normalized.add(new IngredientRef(demand.alternatives, demand.count,
                    demand.nbtMatchMode, demand.role, demand.recursive).withRawTagIdentity(demand.identity));
        }
        return List.copyOf(normalized);
    }

    private record DemandKey(Set<MaterialRef> alternatives,
                             NbtMatchMode nbtMatchMode, DemandRole role, boolean recursive, RawTagIdentity identity) {}

    private static final class AccumulatedDemand {
        private final List<MaterialRef> alternatives;
        private final NbtMatchMode nbtMatchMode;
        private final DemandRole role;
        private final boolean recursive;
        private final RawTagIdentity identity;
        private long count;

        private AccumulatedDemand(List<MaterialRef> alternatives, long count,
                                  NbtMatchMode nbtMatchMode, DemandRole role, boolean recursive, RawTagIdentity identity) {
            this.alternatives = alternatives;
            this.count = count;
            this.nbtMatchMode = nbtMatchMode;
            this.role = role;
            this.recursive = recursive;
            this.identity = identity;
        }

        private void add(long additional) {
            count = Long.MAX_VALUE - count < additional ? Long.MAX_VALUE : count + additional;
        }
    }
}
