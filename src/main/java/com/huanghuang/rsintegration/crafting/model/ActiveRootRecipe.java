package com.huanghuang.rsintegration.crafting.model;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import java.util.Objects;

/** 本次递归正在为其解析根材料的终端配方。 */
public record ActiveRootRecipe(ResourceLocation recipeId, ItemStack output, int durabilityOperations) {
    public ActiveRootRecipe(ResourceLocation recipeId, ItemStack output) {
        this(recipeId, output, 0);
    }

    public ActiveRootRecipe {
        Objects.requireNonNull(recipeId, "recipeId");
        output = Objects.requireNonNull(output, "output").copy();
    }

    @Override
    public ItemStack output() {
        return output.copy();
    }
}
