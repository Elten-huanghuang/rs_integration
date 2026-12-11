package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** 判断工作台材料的消耗和余物角色。 */
public final class CraftingIngredientRoles {
    private static final Map<Ingredient, DemandRole> craftingDemandRoleCache = new ConcurrentHashMap<>();

    private CraftingIngredientRoles() {}

    public static void clearCache() {        craftingDemandRoleCache.clear();
    }

    /** 仅当标签下所有候选项都原样返回自身时才视为可复用，否则按单次消耗计账。 */
    public static DemandRole craftingDemandRole(Ingredient ingredient) {        return craftingDemandRoleCache.computeIfAbsent(ingredient,
                key -> craftingDemandRole(key, ItemStack::getCraftingRemainingItem));
    }

    public static DemandRole craftingDemandRole(
            Ingredient ingredient,
            Function<ItemStack, ItemStack> remainderLookup) {
        if (CustomToolIngredientHooks.isSpecialToolIngredient(ingredient)) {
            return DemandRole.CATALYST;
        }
        ItemStack[] candidates;
        try {
            candidates = ingredient.getItems();
        } catch (RuntimeException ignored) {
            return DemandRole.CONSUMED;
        }
        if (candidates.length == 0) {
            return DemandRole.CONSUMED;
        }

        boolean sawCandidate = false;
        boolean sawRemainder = false;
        boolean allReturnUnchangedSelf = true;
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            sawCandidate = true;
            ItemStack input = candidate.copyWithCount(1);
            ItemStack remainder;
            try {
                remainder = remainderLookup.apply(input);
            } catch (RuntimeException ignored) {
                return DemandRole.CONSUMED;
            }
            if (remainder.isEmpty()) {
                allReturnUnchangedSelf = false;
                continue;
            }
            sawRemainder = true;
            if (remainder.getCount() != 1
                    || !ItemStack.isSameItemSameTags(input, remainder)) {
                allReturnUnchangedSelf = false;
            }
        }
        if (sawCandidate && allReturnUnchangedSelf) {
            return DemandRole.CATALYST;
        }
        return sawRemainder
                ? DemandRole.CONTAINER_RETURNING
                : DemandRole.CONSUMED;
    }
}
