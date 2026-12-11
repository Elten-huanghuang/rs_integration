package com.huanghuang.rsintegration.mods.bossesdelight;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * BOMD 乐事（bosses_delight）灵魂锅配方（{@code bosses_delight:soul_cooking}）。
 * 食材占 0–5 号槽；容器按输出数量预留并排除 {@code isSpecial()} 锅具点亮配方。
 */
public final class BossesDelightRecipeHandler extends SimpleModRecipeHandler {

    /** 灵魂锅配方类全名。 */
    public static final String RECIPE_CLASS =
            "io.github.rcneg.bossesdelight.recipes.SoulCookingPotRecipe";

    public static final int INGREDIENTS_AREA = 6;
    public static final int MEAL_DISPLAY_SLOT = 6;
    public static final int CONTAINER_SLOT = 7;
    public static final int OUTPUT_SLOT = 8;
    public static final int INVENTORY_SIZE = 9;

    static {
        registerRecipePrefixes(BossesDelightRecipeHandler.class, RECIPE_CLASS);
    }

    public BossesDelightRecipeHandler() {
        super(ModType.byId(ModIds.ID_BD_SOUL_COOKING_POT));
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return recipe != null && RECIPE_CLASS.equals(recipe.getClass().getName());
    }

    @Override public boolean cacheByRecipeClass() { return false; }

    /** 只接受灵魂锅自己的配方类，且排除玩家给锅具点亮的特殊配方。 */
    public static boolean isSupportedRecipe(Recipe<?> candidate) {
        return candidate != null
                && RECIPE_CLASS.equals(candidate.getClass().getName())
                && !candidate.isSpecial();
    }

    @Override public boolean indexPrimaryOutput(Recipe<?> recipe) { return isSupportedRecipe(recipe); }
    @Override public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!isSupportedRecipe(recipe)) return null;
        List<IngredientSpec> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) inputs.add(new IngredientSpec(ingredient, 1));
        }
        if (inputs.isEmpty()) return null;
        ItemStack container = getOutputContainer(recipe);
        if (!container.isEmpty()) inputs.add(new IngredientSpec(Ingredient.of(container), 1));
        return List.copyOf(inputs);
    }

    /** 读取配方声明的盛装容器，份数按配方输出数量放大。 */
    public static ItemStack getOutputContainer(Recipe<?> recipe) {
        ItemStack stack = callItemStackMethod(recipe, "getOutputContainer");
        if (stack.isEmpty()) return ItemStack.EMPTY;
        ItemStack result = ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY);
        return stack.copyWithCount(result.isEmpty() ? 1 : Math.max(1, result.getCount()));
    }

    /** 单次合成所需容器总量：原型 1 个，份数按输出数量。 */
    public static ItemStack containerForCraft(Recipe<?> recipe) {
        return getOutputContainer(recipe);
    }
}
