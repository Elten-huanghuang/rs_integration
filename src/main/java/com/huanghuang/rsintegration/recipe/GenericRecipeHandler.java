package com.huanghuang.rsintegration.recipe;
import com.huanghuang.rsintegration.crafting.recipe.CraftingRecipeSupport;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

public final class GenericRecipeHandler extends AbstractRecipeHandler {

    @Override public boolean isStaticVanillaHandler() { return true; }

    @Override
    public ModType modType() { return ModType.byId("generic"); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return recipe instanceof CraftingRecipe;
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_GENERIC;
    }

    @Override
    public boolean supportsFixedBranchPlanning(Recipe<?> recipe) {
        return recipe instanceof CraftingRecipe grid && CraftingRecipeSupport.isFixedCraftingGrid(grid);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (recipe instanceof CraftingRecipe cr) {
            return cr.getResultItem(access);
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!(recipe instanceof CraftingRecipe cr)) return null;
        List<IngredientSpec> specs = CraftingRecipeSupport.extractRawCraftingIngredientSpecs(cr);
        return specs.stream().anyMatch(spec -> !spec.isEmpty()) ? specs : null;
    }
}
