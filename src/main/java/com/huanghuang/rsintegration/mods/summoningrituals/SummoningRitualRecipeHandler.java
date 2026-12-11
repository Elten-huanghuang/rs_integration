package com.huanghuang.rsintegration.mods.summoningrituals;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import org.apache.logging.log4j.util.TriConsumer;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/**
 * 读取 Summoning Rituals 的公开配方访问器。
 * 产物仅用于直接配方页面展示，绝不加入递归配方索引。
 */
public final class SummoningRitualRecipeHandler extends SimpleModRecipeHandler {
    public static final String RECIPE_CLASS =
            "com.almostreliable.summoningrituals.recipe.AltarRecipe";
    private static final String RECIPE_OUTPUT_BASE_CLASS =
            "com.almostreliable.summoningrituals.recipe.component.RecipeOutputs$RecipeOutput";

    static {
        registerRecipePrefixes(SummoningRitualRecipeHandler.class, RECIPE_CLASS);
    }

    public SummoningRitualRecipeHandler() {
        super(ModType.byId(ModIds.ID_SUMMONING_RITUALS));
    }

    @Override public boolean canHandle(@Nonnull Recipe<?> recipe) { return RECIPE_CLASS.equals(recipe.getClass().getName()); }
    @Override public boolean preferHandlerIngredients() { return true; }
    @Override public boolean hasDeterministicPrimaryOutput(@Nonnull Recipe<?> recipe) { return false; }
    @Override public TerminalMode terminalMode(Recipe<?> recipe) { return TerminalMode.SIDE_EFFECT; }
    @Override public boolean indexPrimaryOutput(@Nonnull Recipe<?> recipe) { return false; }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        // getResultItem 对祭坛配方恒为空；通过公开父类访问器提取第一个物品仅作直接页面图标。
        Object outputs = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getOutputs"), recipe);
        Class<?> outputBase = outputs == null ? null : Reflect.forName(RECIPE_OUTPUT_BASE_CLASS).orElse(null);
        if (outputs == null || outputBase == null) return ItemStack.EMPTY;
        MethodHandle getOutput = Reflect.methodHandle(outputBase, "getOutput");
        MethodHandle getCount = Reflect.methodHandle(outputBase, "getCount");
        MethodHandle forEach = Reflect.methodHandle(outputs.getClass(), "forEach", TriConsumer.class);
        if (getOutput == null || getCount == null || forEach == null) return ItemStack.EMPTY;
        List<ItemStack> items = new ArrayList<>();
        TriConsumer<Object, Object, Integer> consumer = (type, output, index) -> {
            if (output == null || !"ITEM".equals(String.valueOf(type))) return;
            Object value = Reflect.call(getOutput, output);
            Object count = Reflect.call(getCount, output);
            if (value instanceof ItemStack stack && !stack.isEmpty()
                    && count instanceof Number number && number.intValue() > 0) {
                items.add(stack.copyWithCount(number.intValue()));
            }
        };
        Reflect.callWithArgs(forEach, outputs, consumer);
        return items.isEmpty() ? ItemStack.EMPTY : items.get(0);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(@Nonnull Recipe<?> recipe) {
        List<IngredientSpec> result = new ArrayList<>();
        Ingredient catalyst = catalyst(recipe);
        if (!catalyst.isEmpty()) result.add(new IngredientSpec(catalyst, 1, DemandRole.CATALYST));
        result.addAll(inputs(recipe));
        return result.isEmpty() ? null : result;
    }

    static Ingredient catalyst(Recipe<?> recipe) {
        Object value = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getCatalyst"), recipe);
        return value instanceof Ingredient ingredient ? ingredient : Ingredient.EMPTY;
    }

    static List<IngredientSpec> inputs(Recipe<?> recipe) {
        List<IngredientSpec> result = new ArrayList<>();
        if (!(Reflect.call(Reflect.methodHandle(recipe.getClass(), "getInputs"), recipe) instanceof Iterable<?> inputs)) {
            return result;
        }
        for (Object input : inputs) {
            if (input == null) continue;
            Class<?> c = input.getClass();
            Object ing = Reflect.call(Reflect.methodHandle(c, "ingredient"), input);
            Object count = Reflect.call(Reflect.methodHandle(c, "count"), input);
            if (ing instanceof Ingredient ingredient && !ingredient.isEmpty()
                    && count instanceof Number number && number.intValue() > 0) {
                result.add(new IngredientSpec(ingredient, number.intValue()));
            }
        }
        return result;
    }
}
