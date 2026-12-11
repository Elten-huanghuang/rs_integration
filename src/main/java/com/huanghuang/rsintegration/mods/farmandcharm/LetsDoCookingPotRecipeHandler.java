package com.huanghuang.rsintegration.mods.farmandcharm;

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
 * farm_and_charm 烹饪锅与 candlelight 大汤锅共用的配方处理器（{@code farm_and_charm:pot_cooking}）。
 * 盛装容器按输出数量追加需求，原型数量保持 1。
 */
public final class LetsDoCookingPotRecipeHandler extends SimpleModRecipeHandler {

    /** 配方类全名；两个模组的锅共用同一套配方。 */
    public static final String RECIPE_CLASS =
            "net.satisfy.farm_and_charm.recipe.CookingPotRecipe";

    public static final int INGREDIENTS_AREA = 6;
    public static final int CONTAINER_SLOT = 6;
    public static final int OUTPUT_SLOT = 7;
    public static final int INVENTORY_SIZE = OUTPUT_SLOT + 1;

    static {
        registerRecipePrefixes(LetsDoCookingPotRecipeHandler.class, RECIPE_CLASS);
    }

    public LetsDoCookingPotRecipeHandler() {
        super(ModType.byId(ModIds.ID_FC_COOKING_POT));
    }

    @Override public boolean preferHandlerIngredients() { return true; }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!canHandle(recipe)) return null;
        List<IngredientSpec> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) inputs.add(new IngredientSpec(ingredient, 1));
        }
        ItemStack container = declaredContainer(recipe);
        if (!container.isEmpty()) {
            inputs.add(new IngredientSpec(Ingredient.of(container), containerPerCraft(recipe)));
        }
        return inputs.isEmpty() ? null : List.copyOf(inputs);
    }

    /** 读取配方声明的盛装容器。 */
    @Nullable
    public static ItemStack declaredContainer(Recipe<?> recipe) {
        if (recipe == null) return null;
        ItemStack stack = callItemStackMethod(recipe, "getContainer");
        return stack.isEmpty() ? ItemStack.EMPTY : stack.copyWithCount(1);
    }

    /** 单份合成要预留的容器总量（原型数量 1，份数为 1）。 */
    public static ItemStack containerForCraft(Recipe<?> recipe) {
        return containerForCraft(recipe, 1);
    }

    /** 批量合成要预留的容器总量（每份用量 × 份数）。 */
    public static ItemStack containerForCraft(Recipe<?> recipe, int operations) {
        ItemStack prototype = declaredContainer(recipe);
        if (prototype.isEmpty()) return ItemStack.EMPTY;
        long total = (long) containerPerCraft(recipe) * Math.max(1, operations);
        return prototype.copyWithCount((int) Math.min(Integer.MAX_VALUE, total));
    }

    /** 每份成品消耗的容器数量（原生按输出堆叠数扣容器）。 */
    public static int containerPerCraft(Recipe<?> recipe) {
        if (recipe == null) return 1;
        ItemStack result = ModRecipeHandlers.tryGetResultItem(recipe, RegistryAccess.EMPTY);
        return result.isEmpty() ? 1 : Math.max(1, result.getCount());
    }
}
