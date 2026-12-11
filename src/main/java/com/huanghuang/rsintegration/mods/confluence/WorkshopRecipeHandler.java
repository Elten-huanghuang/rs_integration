package com.huanghuang.rsintegration.mods.confluence;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Handles TerraCurio {@code AbstractAmountRecipe} subclasses
 * ({@code WorkshopRecipe}, etc.) for recipe indexing and recursive crafting.
 */
public final class WorkshopRecipeHandler extends SimpleModRecipeHandler {

    public WorkshopRecipeHandler() {
        super(ModType.byId("confluence"));
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return isSupportedRecipeClassName(recipe.getClass().getName());
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : recipe.getIngredients()) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, extractCount(ing)));
        }
        return specs.isEmpty() ? null : specs;
    }

    // AmountIngredient extends Ingredient and has getCount(); reflect to avoid compile dependency.
    private static int extractCount(Ingredient ing) {
        Class<?> clazz = ing.getClass();
        if (!isAmountIngredientClassName(clazz.getName())) return 1;
        Object val = Reflect.call(Reflect.methodHandle(clazz, "getCount"), ing);
        return val instanceof Integer count && count > 0 ? count : 1;
    }

    static boolean isSupportedRecipeClassName(String className) {
        return className.startsWith("org.confluence.mod.recipe.")
                || className.startsWith("org.confluence.terra_curio.recipe.");
    }

    static boolean isAmountIngredientClassName(String className) {
        return className.equals("org.confluence.mod.recipe.AmountIngredient")
                || className.equals("org.confluence.terra_curio.recipe.AmountIngredient");
    }
}
