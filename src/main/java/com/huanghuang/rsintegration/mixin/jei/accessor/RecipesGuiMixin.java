package com.huanghuang.rsintegration.mixin.jei.accessor;

import mezz.jei.gui.recipes.RecipesGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = RecipesGui.class, remap = false)
public interface RecipesGuiMixin {

    @Invoker("updateLayout")
    void rsi$invokeUpdateLayout();
}
