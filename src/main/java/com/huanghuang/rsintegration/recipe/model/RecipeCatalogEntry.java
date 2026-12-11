package com.huanghuang.rsintegration.recipe.model;

import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;

/** 配方目录条目值对象，位于 recipe.catalog 包下，消除 NativeRecipeCatalogCache / VirtualRecipeCatalogs 对 RecipeIndex 的回指。 */
public record RecipeCatalogEntry(Recipe<?> recipe, ModType modType, ResourceLocation recipeTypeId, boolean nbtSensitive) {
    public RecipeCatalogEntry(Recipe<?> recipe, ModType modType, ResourceLocation recipeTypeId) {
        this(recipe, modType, recipeTypeId, modType != ModType.GENERIC);
    }
}
