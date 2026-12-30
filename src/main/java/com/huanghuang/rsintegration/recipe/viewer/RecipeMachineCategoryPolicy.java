package com.huanghuang.rsintegration.recipe.viewer;

import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Set;

/** Prevents a shared recipe class from borrowing an unrelated machine binding. */
public final class RecipeMachineCategoryPolicy {

    private static final String FD_COOKING_RECIPE =
            "vectorwing.farmersdelight.common.crafting.CookingPotRecipe";
    private static final ResourceLocation FD_COOKING_CATEGORY =
            new ResourceLocation("farmersdelight", "cooking");

    /**
     * Excluded Create fan-processing and display-only categories. Blocking them here
     * prevents vanilla furnace/smoker/blast-furnace class fallbacks from claiming
     * fan categories while leaving vanilla smelting/smoking/blasting categories untouched.
     */
    private static final Set<ResourceLocation> BLOCKED_CATEGORIES = Set.of(
            new ResourceLocation("create", "fan_washing"),
            new ResourceLocation("create", "fan_smoking"),
            new ResourceLocation("create", "fan_blasting"),
            new ResourceLocation("create", "fan_haunting"),
            new ResourceLocation("create", "conversion"),
            new ResourceLocation("create", "mystery_conversion")
    );

    private RecipeMachineCategoryPolicy() {}

    public static boolean allowClassFallback(
            @Nullable ResourceLocation categoryId,
            String recipeClassName,
            @Nullable String explicitCategoryFilter) {
        if (categoryId != null && BLOCKED_CATEGORIES.contains(categoryId)) return false;
        if (explicitCategoryFilter != null) return true;
        if (!FD_COOKING_RECIPE.equals(recipeClassName)) return true;
        return categoryId == null || FD_COOKING_CATEGORY.equals(categoryId);
    }
}
