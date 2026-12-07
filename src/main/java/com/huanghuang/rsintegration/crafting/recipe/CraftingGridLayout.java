package com.huanghuang.rsintegration.crafting.recipe;

import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.ShapedRecipe;

/** 将配方材料下标映射到三列工作台的槽位。 */
final class CraftingGridLayout {
    private CraftingGridLayout() {}

    static int craftingGridSlot(CraftingRecipe recipe, int ingredientIndex) {
        if (recipe instanceof ShapedRecipe shaped) {
            int width = shaped.getWidth();
            if (width > 0 && width <= 3) {
                return (ingredientIndex / width) * 3 + ingredientIndex % width;
            }
        }
        return ingredientIndex;
    }
}
