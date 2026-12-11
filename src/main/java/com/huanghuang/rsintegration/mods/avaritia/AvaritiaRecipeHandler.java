package com.huanghuang.rsintegration.mods.avaritia;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.recipe.InstantRecipePolicy;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class AvaritiaRecipeHandler extends SimpleModRecipeHandler {

    private static final String RECIPE_PKG = "committee.nova.mods.avaritia.common.crafting.recipe.";
    private static final int EXTREME_SMITHING_ADDITION_SLOTS = 3;

    static {
        registerRecipePrefixes(AvaritiaRecipeHandler.class, RECIPE_PKG);
    }

    public AvaritiaRecipeHandler() {
        super(ModType.byId(ModIds.ID_AVARITIA_CRAFTING));
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        // The neutron compressor integration is intentionally not supported.
        return !recipe.getClass().getName().endsWith("CompressorRecipe") && super.canHandle(recipe);
    }

    @Override
    public boolean isCompatibleBinding(Recipe<?> recipe, @Nullable String blockKey) {
        int recipeTier = CraftingTableBatchDelegate.recipeTier(recipe);
        if (recipeTier <= 0) return true;
        int machineTier = CraftingTableBatchDelegate.machineTierFromBindingKey(blockKey);
        return machineTier <= 0 || machineTier == recipeTier;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        String name = recipe.getClass().getName();
        return name.endsWith("ExtremeSmithingRecipe")
                ? getSmithingIngredients(recipe)
                : tableIngredients(name, recipe.getIngredients());
    }

    @Nullable
    static List<IngredientSpec> tableIngredients(String recipeClassName, List<Ingredient> ingredients) {
        if (recipeClassName.endsWith("ShapedTableCraftingRecipe")
                || recipeClassName.endsWith("ShapedExtremeCraftingRecipe")) {
            // 定型配方必须保留空槽，否则后续材料会按紧凑索引落到错误坐标。
            return CraftingTableBatchDelegate.fixedSlotLayout(ingredients);
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }

    private List<IngredientSpec> getSmithingIngredients(Recipe<?> recipe) {
        Class<?> cls = recipe.getClass();
        List<IngredientSpec> specs = new ArrayList<>();
        if (Reflect.read(Reflect.getterHandle(cls, "template"), recipe) instanceof Ingredient template && !template.isEmpty()) {
            specs.add(new IngredientSpec(template, 1));
        }
        if (Reflect.read(Reflect.getterHandle(cls, "base"), recipe) instanceof Ingredient base && !base.isEmpty()) {
            specs.add(new IngredientSpec(base, 1));
        }
        if (Reflect.read(Reflect.getterHandle(cls, "additions"), recipe) instanceof Ingredient additions && !additions.isEmpty()) {
            specs.addAll(getSmithingAdditionSpecs(additions));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public InstantRecipePolicy instantRecipePolicy(Recipe<?> recipe) {
        return stableBatchPolicy(recipe == null ? null : recipe.getClass().getName());
    }

    static InstantRecipePolicy stableBatchPolicy(@Nullable String recipeClassName) {
        return CraftingTableBatchDelegate.supportsStableBatchClass(recipeClassName)
                ? InstantRecipePolicy.simulatedAssembly(CraftingTableBatchDelegate.stableBatchLimit())
                : InstantRecipePolicy.none();
    }

    /** Restore positional contract when Re-Avaritia packs three concrete addition entries into one Ingredient. */
    static List<IngredientSpec> getSmithingAdditionSpecs(Ingredient additions) {
        ItemStack[] entries = additions.getItems();
        if (entries.length == EXTREME_SMITHING_ADDITION_SLOTS) {
            List<IngredientSpec> specs = new ArrayList<>(EXTREME_SMITHING_ADDITION_SLOTS);
            for (ItemStack entry : entries) {
                if (entry.isEmpty()) return repeatedAdditionSpecs(additions);
                specs.add(new IngredientSpec(Ingredient.of(entry.copyWithCount(1)), 1));
            }
            return specs;
        }
        return repeatedAdditionSpecs(additions);
    }

    private static List<IngredientSpec> repeatedAdditionSpecs(Ingredient additions) {
        List<IngredientSpec> specs = new ArrayList<>(EXTREME_SMITHING_ADDITION_SLOTS);
        for (int i = 0; i < EXTREME_SMITHING_ADDITION_SLOTS; i++) {
            specs.add(new IngredientSpec(additions, 1));
        }
        return specs;
    }
}
