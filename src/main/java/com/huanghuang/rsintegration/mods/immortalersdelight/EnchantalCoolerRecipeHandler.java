package com.huanghuang.rsintegration.mods.immortalersdelight;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class EnchantalCoolerRecipeHandler extends SimpleModRecipeHandler {

    private static final String RECIPE_CLASS =
            "com.renyigesai.immortalers_delight.recipe.EnchantalCoolerRecipe";
    private static final String SPECIAL_RECIPE_CLASS =
            "com.renyigesai.immortalers_delight.recipe.PillagerKnifeAddPotionRecipe";

    static {
        registerRecipePrefixes(EnchantalCoolerRecipeHandler.class, RECIPE_CLASS, SPECIAL_RECIPE_CLASS);
    }

    public EnchantalCoolerRecipeHandler() {
        super(ModType.byId("immortalers_delight"));
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> specs = getInputSpecs(recipe);
        return specs == null ? null : appendContainerSpec(specs, getContainerItem(recipe));
    }

    @Nullable
    public static List<IngredientSpec> getInputSpecs(Recipe<?> recipe) {
        NonNullList<Ingredient> items = getInputItems(recipe);
        if (items == null || items.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(items.size());
        for (Ingredient ing : items) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }

    static List<IngredientSpec> appendContainerSpec(List<IngredientSpec> inputSpecs, ItemStack container) {
        List<IngredientSpec> specs = new ArrayList<>(inputSpecs.size() + 1);
        specs.addAll(inputSpecs);
        if (container != null && !container.isEmpty()) {
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), 1));
        }
        return List.copyOf(specs);
    }

    public static ItemStack getContainerItem(Recipe<?> recipe) {
        if (recipe == null) return ItemStack.EMPTY;
        ItemStack stack = callItemStackMethod(recipe, "getContainer");
        if (!stack.isEmpty()) return stack;
        Object value = Reflect.read(Reflect.getterHandle(recipe.getClass(), "container"), recipe);
        return value instanceof ItemStack s && !s.isEmpty() ? s.copy() : ItemStack.EMPTY;
    }

    @Override public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) { return hasRuntimeDependentPrimaryNbt(recipe); }
    @Override public boolean hasStructuredOutputContract(Recipe<?> recipe) { return hasRuntimeDependentPrimaryNbt(recipe); }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        // 暴露的产物模板不能证明刀和药水涉及的标签只来自单一材料槽。
        return SPECIAL_RECIPE_CLASS.equals(recipe.getClass().getName());
    }

    public static boolean isSupportedRecipeClassName(String className) {
        return RECIPE_CLASS.equals(className) || SPECIAL_RECIPE_CLASS.equals(className);
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static NonNullList<Ingredient> getInputItems(Recipe<?> recipe) {
        if (recipe == null) return null;
        Class<?> c = Reflect.forName(RECIPE_CLASS).orElse(null);
        if (c == null || !c.isInstance(recipe)) return null;
        Object value = Reflect.read(Reflect.getterHandle(c, "inputItems"), recipe);
        return value instanceof NonNullList<?> list ? (NonNullList<Ingredient>) list : null;
    }
}
