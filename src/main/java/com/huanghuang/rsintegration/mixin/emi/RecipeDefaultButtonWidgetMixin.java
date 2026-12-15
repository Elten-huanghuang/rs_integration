package com.huanghuang.rsintegration.mixin.emi;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.plan.client.ClientRecipeExclusions;
import com.huanghuang.rsintegration.mods.emi.EmiCraftButtonResolver;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.widget.RecipeButtonWidget;
import dev.emi.emi.widget.RecipeDefaultButtonWidget;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/** 右键 EMI 配方默认/书签按钮时切换递归禁用偏好，并补充对应 Tooltip。 */
@Mixin(value = RecipeDefaultButtonWidget.class, remap = false)
public abstract class RecipeDefaultButtonWidgetMixin extends RecipeButtonWidget {

    protected RecipeDefaultButtonWidgetMixin(int x, int y, int u, int v, EmiRecipe recipe) {
        super(x, y, u, v, recipe);
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void rsi$toggleExclusionOnRightClick(int mouseX, int mouseY, int button,
                                                 CallbackInfoReturnable<Boolean> cir) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_RIGHT || recipe == null) return;
        ResourceLocation recipeId = EmiCraftButtonResolver.recipeId(recipe);
        if (!ClientRecipeExclusions.isStableRecipeId(recipeId)) {
            cir.setReturnValue(true);
            return;
        }
        if (!ClientRecipeExclusions.toggle(recipeId)) {
            RsiCore.LOGGER.warn("[RSI-EMI-Bookmark] 无法保存递归禁用偏好 recipe={}", recipeId);
        }
        playButtonSound();
        cir.setReturnValue(true);
    }

    @Inject(method = "getTooltip", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void rsi$appendExclusionTooltip(int mouseX, int mouseY,
                                            CallbackInfoReturnable<List<ClientTooltipComponent>> cir) {
        if (recipe == null || cir.getReturnValue() == null) return;
        ResourceLocation recipeId = EmiCraftButtonResolver.recipeId(recipe);
        String key;
        if (!ClientRecipeExclusions.isStableRecipeId(recipeId)) {
            key = "rsi.jei.bookmark.tooltip.unavailable";
        } else if (ClientRecipeExclusions.isExcluded(recipeId)) {
            key = "rsi.jei.bookmark.tooltip.restore";
        } else {
            key = "rsi.jei.bookmark.tooltip.exclude";
        }
        List<ClientTooltipComponent> updated = new ArrayList<>(cir.getReturnValue());
        updated.add(ClientTooltipComponent.create(Component.translatable(key).getVisualOrderText()));
        cir.setReturnValue(updated);
    }
}
