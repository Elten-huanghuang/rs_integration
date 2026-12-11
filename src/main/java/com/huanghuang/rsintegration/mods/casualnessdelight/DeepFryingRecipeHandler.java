package com.huanghuang.rsintegration.mods.casualnessdelight;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

/** 随意乐事炸锅的精确配方处理器。 */
public final class DeepFryingRecipeHandler extends SimpleModRecipeHandler {

    public static final String RECIPE_CLASS =
            "com.va11halla.casualness_delight.recipe.DeepFryingRecipe";

    static {
        // 只注册具体类名，避免抢走 casualness_delight 其它配方。
        registerRecipePrefixes(DeepFryingRecipeHandler.class, RECIPE_CLASS);
    }

    public DeepFryingRecipeHandler() {
        super(ModType.byId(ModIds.ID_CD_DEEP_FRYING_PAN));
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return recipe != null && RECIPE_CLASS.equals(recipe.getClass().getName());
    }

    @Override public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        // DeepFryingRecipe 只覆写了无参 getResultItem()，直接调用才能拿到真实产物。
        ItemStack direct = readDirectResult(recipe);
        return !direct.isEmpty() ? direct : ModRecipeHandlers.probeResultItem(recipe, access);
    }

    static ItemStack readDirectResult(Object recipe) {
        if (recipe == null) return ItemStack.EMPTY;
        Object value = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getResultItem"), recipe);
        return value instanceof ItemStack stack && !stack.isEmpty() ? stack.copy() : ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!canHandle(recipe) || recipe.getIngredients().size() != 1) return null;
        var ingredient = recipe.getIngredients().get(0);
        return ingredient.isEmpty() ? null : List.of(new IngredientSpec(ingredient, 1));
    }
}
