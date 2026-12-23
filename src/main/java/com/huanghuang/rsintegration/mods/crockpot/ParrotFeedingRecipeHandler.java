package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/** 普通喂食按必出下限参与递归；换蛋和可能空产的喂食只保证执行动作。 */
public final class ParrotFeedingRecipeHandler extends AbstractRecipeHandler {
    private static final String RECIPE_CLASS = "com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe";

    static {
        registerRecipePrefixes(ParrotFeedingRecipeHandler.class, RECIPE_CLASS);
    }

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.byId("crockpot_birdcage");
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (recipe instanceof BirdcageEggRecipe eggRecipe) {
            return eggRecipe.getResultItem(access);
        }
        var range = outputRange(recipe);
        return range == null ? ItemStack.EMPTY : range.display();
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return !(recipe instanceof BirdcageEggRecipe);
    }

    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(Recipe<?> recipe, RegistryAccess access) {
        if (recipe instanceof BirdcageEggRecipe) return super.getDeclaredOutputs(recipe, access);
        var range = outputRange(recipe);
        if (range == null) return List.of();
        var display = range.display();
        return List.of(RecipeOutputSpec.item(MaterialKey.of(display), display.getCount(),
                range.min(), range.max(), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, null));
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (recipe instanceof BirdcageEggRecipe eggRecipe) {
            return List.of(new IngredientSpec(eggRecipe.ingredient(), 1));
        }
        try {
            Object ingredient = recipe.getClass().getMethod("getIngredient").invoke(recipe);
            return ingredient instanceof Ingredient value && !value.isEmpty()
                    ? List.of(new IngredientSpec(value, 1)) : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @Override
    public boolean hasDeterministicPrimaryOutput(@Nonnull Recipe<?> recipe) {
        return !(recipe instanceof BirdcageEggRecipe) && super.hasDeterministicPrimaryOutput(recipe);
    }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.SIDE_EFFECT;
    }

    @Override
    public boolean indexPrimaryOutput(@Nonnull Recipe<?> recipe) {
        // 蛋的颜色由绑定笼中的鹦鹉决定，不能索引为指定颜色的供给。
        return !(recipe instanceof BirdcageEggRecipe);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof BirdcageEggRecipe || super.canHandle(recipe);
    }

    private record OutputRange(Item item, int min, int max) {
        // 零保底配方仍需可点击的展示物品，不能把展示数量当作必出数量。
        ItemStack display() { return new ItemStack(item, Math.max(1, min)); }
    }

    @Nullable
    private static OutputRange outputRange(Recipe<?> recipe) {
        try {
            Object ranged = recipe.getClass().getMethod("getResult").invoke(recipe);
            if (ranged == null) return null;
            Class<?> type = ranged.getClass();
            Object item = type.getField("item").get(ranged);
            int min = type.getField("min").getInt(ranged);
            int max = type.getField("max").getInt(ranged);
            return item instanceof Item result && min >= 0 && max > 0 && max >= min
                    ? new OutputRange(result, min, max) : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    public static boolean canProduceNoOutput(@Nonnull Recipe<?> recipe) {
        if (recipe instanceof BirdcageEggRecipe eggRecipe) return eggRecipe.monsterMeat();
        var range = outputRange(recipe);
        return range != null && range.min() == 0;
    }
}
