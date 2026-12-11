package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import java.util.List;

/** 纯原版/CT/KubeJS 工作台配方分析叶原语，不反向依赖 ModRecipeHandlers 或 RecipeIngredients。 */
public final class CraftingRecipeSupport {
    private CraftingRecipeSupport() {}

    public static List<IngredientSpec> extractRawCraftingIngredientSpecs(CraftingRecipe recipe) {
        List<IngredientSpec> craftTweakerSpecs = CraftTweakerRecipeInputs.tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;
        List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(recipe);
        if (kubeJsSpecs != null) return kubeJsSpecs;
        return recipe.getIngredients().stream()
                .map(ingredient -> ingredient.isEmpty()
                        ? IngredientSpec.EMPTY
                        : new IngredientSpec(ingredient, 1, CraftingIngredientRoles.craftingDemandRole(ingredient)))
                .toList();
    }

    public static Ingredient ingredientOf(ItemStack stack, boolean strictNbt) {
        if (strictNbt && stack.hasTag()) {
            return StrictNBTIngredient.of(stack.copy());
        }
        if (stack.hasTag()) {
            return Ingredient.of(new ItemStack(stack.getItem()));
        }
        return Ingredient.of(stack.copy());
    }

    public static boolean isFixedCraftingGrid(CraftingRecipe recipe) {
        Class<?> type = recipe.getClass();
        return type == ShapedRecipe.class || type == ShapelessRecipe.class
                || KubeJsCraftingSemantics.isFixedGrid(recipe);
    }
}
