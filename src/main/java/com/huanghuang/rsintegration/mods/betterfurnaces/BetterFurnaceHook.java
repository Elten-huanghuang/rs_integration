package com.huanghuang.rsintegration.mods.betterfurnaces;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;

import javax.annotation.Nullable;
import java.util.Optional;

/** 只引用原版类型，未安装 BFR 或 Factory API 时也可以加载烹饪路由。 */
public interface BetterFurnaceHook {
    int getUpdatedType();
    int[] getInputs();
    int[] getOutputs();
    int[] getFuelIndexes();
    int[] getUpgradeIndexes();
    int rsi$burnTime();
    int getCookTime();
    int getAutoInput();

    RecipeType<?> rsi$recipeType();
    int rsi$cookTime();
    void rsi$resetProgress(int ticks);
    Optional<AbstractCookingRecipe> rsi$recipe(ItemStack input);
    ItemStack rsi$result(AbstractCookingRecipe recipe, ItemStack input);
    @Nullable BetterFurnaceOperation rsi$operation();
    void rsi$operation(@Nullable BetterFurnaceOperation operation);
}
