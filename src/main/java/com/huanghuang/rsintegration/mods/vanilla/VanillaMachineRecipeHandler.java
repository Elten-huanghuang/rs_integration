package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class VanillaMachineRecipeHandler implements ModRecipeHandler {

    @Override public boolean isStaticVanillaHandler() { return true; }

    @Override
    public ModType modType() { return ModType.byId("vanilla_furnace"); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return recipe instanceof AbstractCookingRecipe
                || recipe instanceof StonecutterRecipe;
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_VANILLA_FAMILY;
    }

    @Override
    public boolean supportsBackgroundPlanning(Recipe<?> recipe) {
        return canHandle(recipe);
    }

    @Override
    public boolean supportsFixedBranchPlanning(Recipe<?> recipe) {
        Class<?> type = recipe.getClass();
        return type == SmeltingRecipe.class || type == BlastingRecipe.class
                || type == SmokingRecipe.class || type == StonecutterRecipe.class;
    }

    @Override
    public Map<Integer, MachineSlotBinding> machineSlotBindings(Recipe<?> recipe) {
        Class<?> type = recipe.getClass();
        if (type == CampfireCookingRecipe.class) return Map.of(0, MachineSlotBinding.SINGLE_OPERATION);
        return type == SmeltingRecipe.class || type == BlastingRecipe.class || type == SmokingRecipe.class
                ? Map.of(0, MachineSlotBinding.SHARED_BUFFER)
                : Map.of();
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return recipe.getResultItem(access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ing = ingredients.get(i);
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }
}
