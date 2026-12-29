package com.huanghuang.rsintegration.mixin.refinedstorage.accessor;

import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingPattern;
import net.minecraft.world.item.crafting.CraftingRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 只核实原生选中的真实确定性工作台配方，不再查找或选择另一条路线。 */
@Mixin(value = CraftingPattern.class, remap = false)
public interface PatternRecipeAccessor {
    @Accessor("recipe")
    CraftingRecipe rsi$getRecipe();
}