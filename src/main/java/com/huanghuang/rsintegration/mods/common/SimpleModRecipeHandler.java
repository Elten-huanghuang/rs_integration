package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import java.lang.invoke.MethodHandle;
import java.util.List;

/**
 * Declarative recipe handler base for standard mod recipes whose result comes from
 * {@code getResultItem} and ingredients come from {@link RecipeIngredients#extractIngredientSpecs}
 * or a reflected MethodHandle accessor.
 */
public abstract class SimpleModRecipeHandler extends AbstractRecipeHandler {
    private final ModType modType;

    protected SimpleModRecipeHandler(ModType modType) {
        this.modType = modType;
    }

    @Override
    public ModType modType() {
        return modType;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess registryAccess) {
        return recipe == null ? ItemStack.EMPTY : recipe.getResultItem(registryAccess);
    }

    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return recipe == null ? List.of() : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    protected static ItemStack callItemStackMethod(Recipe<?> recipe, String methodName) {
        if (recipe == null) return ItemStack.EMPTY;
        MethodHandle mh = Reflect.methodHandle(recipe.getClass(), methodName);
        Object value = Reflect.call(mh, recipe);
        return value instanceof ItemStack stack ? stack.copy() : ItemStack.EMPTY;
    }
}
