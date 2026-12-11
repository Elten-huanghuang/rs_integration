package com.huanghuang.rsintegration.crafting.fluid;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.InstantRecipePolicy;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

public final class FluidContainerRecipeHandler implements ModRecipeHandler {
    private static volatile java.util.function.Predicate<FluidContainerRecipe> validator = r -> true;

    static void registerValidator(java.util.function.Predicate<FluidContainerRecipe> check) {
        if (check != null) validator = check;
    }

    @Override public ModType modType() { return ModType.FLUID_CONTAINER; }
    @Override public boolean canHandle(Recipe<?> recipe) { return recipe instanceof FluidContainerRecipe; }
    @Override public boolean preferHandlerIngredients() { return true; }
    @Override public boolean supportsBackgroundPlanning(Recipe<?> recipe) { return canHandle(recipe); }
    @Override public InstantRecipePolicy instantRecipePolicy(Recipe<?> recipe) {
        return InstantRecipePolicy.ledgerTransactionPolicy();
    }
    @Override public boolean isAvailableForPlanning(Recipe<?> recipe, @Nullable ServerPlayer player) {
        return player == null || validator.test((FluidContainerRecipe) recipe);
    }
    @Override public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return ((FluidContainerRecipe) recipe).output();
    }
    @Override public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return ((FluidContainerRecipe) recipe).specs();
    }
    @Override public boolean hasCustomSecondaryOutputs(Recipe<?> recipe) { return recipe instanceof FluidContainerRecipe; }

    @Override public List<ItemStack> getSecondaryOutputs(Recipe<?> recipe, RegistryAccess access) {
        return ((FluidContainerRecipe) recipe).secondaryOutputs();
    }
}
