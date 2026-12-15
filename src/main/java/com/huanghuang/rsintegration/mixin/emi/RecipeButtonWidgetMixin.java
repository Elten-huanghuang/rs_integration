package com.huanghuang.rsintegration.mixin.emi;

import com.huanghuang.rsintegration.crafting.plan.client.ClientRecipeExclusions;
import com.huanghuang.rsintegration.mods.emi.EmiCraftButtonResolver;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.widget.Bounds;
import dev.emi.emi.widget.RecipeButtonWidget;
import dev.emi.emi.widget.RecipeDefaultButtonWidget;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 当配方处于递归禁用状态时，在 EMI 默认/书签按钮上绘制红色半透明标记。 */
@Mixin(value = RecipeButtonWidget.class, remap = false)
public abstract class RecipeButtonWidgetMixin {
    @Shadow @Final protected EmiRecipe recipe;
    @Shadow public abstract Bounds getBounds();

    @Inject(method = {"render", "m_88315_"}, at = @At("TAIL"), remap = false, require = 0)
    private void rsi$drawExclusionOverlay(GuiGraphics graphics, int mouseX, int mouseY,
                                          float delta, CallbackInfo ci) {
        if (!((Object) this instanceof RecipeDefaultButtonWidget)) return;
        if (recipe == null || !ClientRecipeExclusions.isExcluded(EmiCraftButtonResolver.recipeId(recipe))) return;
        Bounds bounds = getBounds();
        graphics.fill(bounds.x(), bounds.y(),
                bounds.x() + bounds.width(), bounds.y() + bounds.height(), 0x44FF0000);
    }
}
