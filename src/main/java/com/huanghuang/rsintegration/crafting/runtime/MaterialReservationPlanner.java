package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure calculations used while reserving materials for flat and graph batches.
 * Network extraction, ledger mutation, and virtual-inventory rollback remain in
 * {@link AsyncCraftChain}; this class only describes how much material is needed
 * and how already-reserved fragments are accounted for.
 */
public final class MaterialReservationPlanner {
    private MaterialReservationPlanner() {}

    public static List<IngredientSpec> scaleGraphSpecsForExecutions(
            List<IngredientSpec> specs,
            int executions) {
        if (executions <= 1) {
            // 单次执行的规格已经是最终形态：耐久类输入在规划阶段就换算成了物理件数，
            // 再按 1 次执行重算会被压成 1 件，把"需要两把刀"错误地改成一把。
            return List.copyOf(specs);
        }
        int multiplier = executions;
        List<IngredientSpec> scaledSpecs = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            if (spec.isEmpty()) {
                // 定型配方的空槽必须保留，后续按原始索引恢复物理布局。
                scaledSpecs.add(spec);
                continue;
            }
            int count = RecipeConsumption.requiredCount(spec, multiplier);
            scaledSpecs.add(new IngredientSpec(
                    spec.ingredient(), count, spec.consumption()));
        }
        return List.copyOf(scaledSpecs);
    }

    public static List<Integer> reusableMaterialIndices(
            List<IngredientSpec> specs, int specCount) {
        List<Integer> indices = new ArrayList<>();
        int limit = Math.min(Math.max(0, specCount), specs.size());
        for (int i = 0; i < limit; i++) {
            if (specs.get(i).consumption().reusableWithinWorkerBatch()) {
                indices.add(i);
            }
        }
        return List.copyOf(indices);
    }

    public static boolean graphMaterialPoolsDrained(List<ItemStack> initialPool,
                                             List<ItemStack> producerPool) {
        return initialPool.stream().allMatch(stack -> stack == null || stack.isEmpty())
                && producerPool.stream().allMatch(stack -> stack == null || stack.isEmpty());
    }

    public static List<ItemStack> consumedFragments(List<ItemStack> before, List<ItemStack> after) {
        List<ItemStack> consumed = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) {
            ItemStack original = before.get(i);
            int remaining = i < after.size() ? after.get(i).getCount() : 0;
            int count = original.getCount() - remaining;
            if (count > 0) consumed.add(original.copyWithCount(count));
        }
        return List.copyOf(consumed);
    }
}
