package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 目标产物决定材料的逻辑配方执行辅助。
 *
 * <p>Quark 台阶转方块这类共享 {@code CustomRecipe} 在规划图里有明确目标产物，
 * 但执行时从 recipe ID 重新解析配方会丢失目标。这里先分配一轮材料，验证
 * 同一份材料能够组装目标后才扣料。</p>
 */
public final class TargetedCraftExecution {
    private TargetedCraftExecution() {}

    public record Prepared(ItemStack[] consumed, ItemStack output, List<ItemStack> remainders,
                    Map<Integer, Integer> debits) {
        public void debit(List<ItemStack> inventory) {
            debits.forEach((slot, count) -> inventory.get(slot).shrink(count));
        }
    }

    @Nullable
    public static Prepared prepare(
            CraftingRecipe recipe, List<IngredientSpec> specs, ResourceLocation stepId,
            List<ItemStack> inventory, ServerPlayer player, ItemStack expectedOutput,
            Consumer<Ingredient> onMissing) {
        if (specs.size() > 9 || !CraftingGridOperations.isCraftingRecipeAvailable(recipe, player)) {
            return null;
        }
        ItemStack[] consumed = new ItemStack[specs.size()];
        Map<Integer, Integer> debits = new LinkedHashMap<>();
        for (int slot = 0; slot < specs.size(); slot++) {
            IngredientSpec spec = specs.get(slot);
            if (spec.isEmpty()) continue;
            Ingredient ingredient = spec.ingredient();
            int needed = RecipeConsumption.requiredCount(spec, 1);
            for (int index = 0; index < inventory.size() && needed > 0; index++) {
                ItemStack stack = inventory.get(index);
                int used = debits.getOrDefault(index, 0);
                int available = stack.getCount() - used;
                if (available <= 0 || stack.isEmpty()) continue;
                ItemStack remaining = used == 0 ? stack : stack.copyWithCount(available);
                if (!IngredientMatcher.test(ingredient, remaining)) continue;
                if (consumed[slot] == null) consumed[slot] = stack.copyWithCount(1);
                int take = Math.min(needed, available);
                debits.put(index, used + take);
                needed -= take;
            }
            if (needed > 0) {
                onMissing.accept(ingredient);
                return null;
            }
        }
        try {
            ItemStack result = CraftingGridOperations.assembleMatchingCraftingOutput(
                    recipe, consumed, player.serverLevel());
            if (result.isEmpty() || !ItemStack.isSameItemSameTags(result, expectedOutput)) return null;
            List<ItemStack> remainders = CraftingGridOperations.getRecipeRemaindersBySpec(
                    recipe, consumed, specs);
            return new Prepared(consumed, result.copy(), remainders, debits);
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.debug(
                    "[RSI-exec] Targeted recipe validation failed recipe={}",
                    stepId, failure);
            return null;
        }
    }
}
