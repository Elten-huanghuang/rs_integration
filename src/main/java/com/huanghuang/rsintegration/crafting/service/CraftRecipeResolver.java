package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.RecursiveRecipePolicy;
import com.huanghuang.rsintegration.recipe.viewer.RecipeIdNormalizer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

import javax.annotation.Nullable;

/** 服务端配方 ID 到实际 Recipe 对象的统一解析入口。 */
public final class CraftRecipeResolver {
    private CraftRecipeResolver() {}

    @Nullable
    public static Recipe<?> resolve(ServerLevel level, ResourceLocation recipeId) {
        Recipe<?> recipe = resolveAvailable(level, recipeId);
        return RecursiveRecipePolicy.isExcluded(recipe) ? null : recipe;
    }

    @Nullable
    private static Recipe<?> resolveAvailable(ServerLevel level, ResourceLocation recipeId) {
        recipeId = RecipeIdNormalizer.normalize(recipeId);
        Recipe<?> recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe != null) return recipe;

        recipe = VirtualRecipeCatalogs.server().resolve(level, recipeId);
        if (recipe != null) return recipe;

        RsiCore.LOGGER.warn("[RSI-resolveRecipe] All lookups failed for {}", recipeId);
        return null;
    }

    @Nullable
    public static String machineKeyword(Recipe<?> recipe) {
        if (recipe instanceof SmithingTransformRecipe
                || recipe instanceof SmithingTrimRecipe) {
            return "smithing_table";
        }
        if (recipe instanceof AbstractCookingRecipe) {
            String className = recipe.getClass().getName();
            if (className.contains("Campfire")) return "campfire";
            if (className.contains("Blasting")) return "blast_furnace";
            if (className.contains("Smoking")) return "smoker";
            return "furnace";
        }
        if (recipe instanceof StonecutterRecipe) return "stonecutter";
        return null;
    }
}
