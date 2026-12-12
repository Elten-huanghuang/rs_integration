package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.DeterministicRecipePlanner.Boundary;
import com.huanghuang.rsintegration.crafting.planning.DeterministicRecipePlanner.Prepared;
import com.huanghuang.rsintegration.crafting.planning.DeterministicRecipePlanner.RecipeBatch;
import com.huanghuang.rsintegration.crafting.planning.DeterministicRecipePlanner.StepEntry;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 仅接收整单首次聚合的拓扑调度。所有缺口都是无生产者的原料时，无需回溯重选等价配方。 */
record DeterministicShortagePreview<D>(List<StepEntry> steps, List<IngredientRef> missing,
                                       List<List<D>> inputs, List<D> roots) {
    @FunctionalInterface
    interface DemandFactory<D> {
        D create(MaterialRef material, long quantity, DemandRole role, int producer, boolean shortage);
    }

    @Nullable
    static <D> DeterministicShortagePreview<D> tryBuild(ImmutableRecipeGraph graph, Prepared prepared,
            List<IngredientRef> roots, Map<MaterialRef, Long> stock, Runnable check, DemandFactory<D> factory) {
        boolean exactTagged = prepared.exactTagged();
        if (!prepared.plainStock() || graph.hasTaggedOutputs() && !exactTagged || !graph.coProductsByItem().isEmpty()
                || roots.stream().anyMatch(root -> !DeterministicRecipePlanner.supported(root, exactTagged))) return null;
        var restock = RSIntegrationConfig.SERVER_SPEC.isLoaded()
                ? RSIntegrationConfig.RESTOCK_BOUNDARIES.get() : RSIntegrationConfig.RESTOCK_BOUNDARIES.getDefault();
        List<IngredientRef> missing = new ArrayList<>();
        MaterialRef previous = null;
        for (var entry : prepared.schedule()) {
            check.run();
            if (entry instanceof Boundary boundary) {
                var demand = boundary.ingredient();
                var material = demand.alternatives().get(0);
                // 有生产者的边界可能是选路、循环、动态条件或主动排除，不能据此证明缺料。
                // 同一种材料同时有 EXACT 和 ANY 缺口时，后者包含前者，仍由通用分配器处理。
                if (!DeterministicRecipePlanner.supported(demand, exactTagged) || graph.recipesByOutput().containsKey(material)
                        || material.equals(previous)) return null;
                previous = material;
                long deficit = demand.count() - stock.getOrDefault(material, 0L);
                if (deficit <= 0) return null;
                missing.add(demand.withCount(deficit));
            } else if (entry instanceof RecipeBatch batch) {
                var recipe = batch.recipe();
                if (recipe.guaranteedOutputs().size() != 1 || recipe.hasInputTransitions()
                        || restock.contains(recipe.output().itemId().toString())) return null;
                for (var input : batch.inputs()) if (!DeterministicRecipePlanner.supported(input, exactTagged)) return null;
            }
        }
        if (missing.isEmpty()) return null;
        // 调度已按材料汇总并取整。每种材料只有一个生产节点，先扣现货，剩余份额指向该节点或原料缺口。
        List<StepEntry> steps = new ArrayList<>();
        List<List<D>> inputs = new ArrayList<>();
        Map<MaterialRef, Integer> producers = new HashMap<>();
        Map<MaterialRef, Long> remaining = new HashMap<>();
        for (var entry : prepared.schedule()) {
            check.run();
            if (!(entry instanceof RecipeBatch batch)) continue;
            var recipe = batch.recipe();
            inputs.add(allocate(batch.inputs(), batch.batches(), stock, remaining, producers, factory));
            producers.put(recipe.output(), steps.size());
            steps.add(new StepEntry(recipe.recipeId(), batch.batches(), recipe.executionOutput()));
        }
        var rootUses = allocate(roots, 1, stock, remaining, producers, factory);
        return new DeterministicShortagePreview<>(steps, missing, inputs, rootUses);
    }

    private static <D> List<D> allocate(List<IngredientRef> demands, long batches, Map<MaterialRef, Long> stock,
            Map<MaterialRef, Long> remaining, Map<MaterialRef, Integer> producers, DemandFactory<D> factory) {
        List<D> uses = new ArrayList<>(demands.size());
        for (var demand : demands) {
            var material = demand.alternatives().get(0);
            long quantity = Math.multiplyExact(demand.count(), batches);
            long available = remaining.computeIfAbsent(material, key -> stock.getOrDefault(key, 0L));
            long take = Math.min(available, quantity);
            if (take > 0) {
                remaining.put(material, available - take);
                uses.add(factory.create(material, take, demand.role(), -1, false));
            }
            if (take < quantity) {
                int producer = producers.getOrDefault(material, -1);
                uses.add(factory.create(material, quantity - take, demand.role(), producer, producer < 0));
            }
        }
        return uses;
    }
}
