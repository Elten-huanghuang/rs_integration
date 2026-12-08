package com.huanghuang.rsintegration.mixin.jei;

import com.huanghuang.rsintegration.mods.jei.client.JeiRecipeLayoutButtons;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.gui.recipes.RecipeGuiLayouts;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

@Mixin(value = RecipeGuiLayouts.class, remap = false)
public class RecipeGuiLayoutsMixin {
    @Shadow
    private List<?> recipeLayoutsWithButtons;

    @Unique
    private final JeiRecipeLayoutButtons rsi$buttons = new JeiRecipeLayoutButtons();

    @Inject(method = "setRecipeLayoutsWithButtons", at = @At("HEAD"))
    private void rsi$onLayoutsSetHead(List<?> layouts, CallbackInfo ci) {
        rsi$buttons.onLayoutsSetHead(layouts);
    }

    @Inject(method = "setRecipeLayoutsWithButtons", at = @At("RETURN"))
    private void rsi$onLayoutsSet(CallbackInfo ci) {
        rsi$buttons.onLayoutsSet(recipeLayoutsWithButtons);
    }

    @Inject(method = "updateRecipeButtonPositions", at = @At("RETURN"), require = 0)
    private void rsi$updatePositions(CallbackInfo ci) {
        rsi$buttons.refreshButtonPositions(recipeLayoutsWithButtons);
    }

    // 新版 JEI 更换了布局参数；只需在原方法返回后刷新按钮。
    @Inject(method = "updateLayout", at = @At("RETURN"), require = 0)
    private void rsi$updatePositionsNew(CallbackInfo ci) {
        rsi$buttons.refreshButtonPositions(recipeLayoutsWithButtons);
    }

    @Inject(method = "draw", at = @At("RETURN"))
    private void rsi$drawButtons(GuiGraphics guiGraphics, int mouseX, int mouseY,
                                  CallbackInfoReturnable<Optional<IRecipeLayoutDrawable<?>>> cir) {
        rsi$buttons.drawButtons(recipeLayoutsWithButtons, guiGraphics, mouseX, mouseY);
    }
}
