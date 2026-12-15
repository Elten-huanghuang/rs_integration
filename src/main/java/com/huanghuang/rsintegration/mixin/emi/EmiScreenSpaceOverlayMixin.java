package com.huanghuang.rsintegration.mixin.emi;

import com.huanghuang.rsintegration.client.recipe.screen.JeiNetworkOverlayRenderer;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.runtime.EmiDrawContext;
import dev.emi.emi.screen.EmiScreenManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** 在 EMI 侧边栏（物品列表 / 收藏栏 / 可合成栏）槽位上叠加 RS/BD 网络库存与缺口角标。 */
@Mixin(value = EmiScreenManager.ScreenSpace.class, remap = false)
public abstract class EmiScreenSpaceOverlayMixin {
    @Shadow @Final public int th;
    @Shadow @Final public int pageSize;

    @Shadow public abstract List<? extends EmiIngredient> getStacks();
    @Shadow public abstract int getWidth(int y);
    @Shadow public abstract int getX(int x, int y);
    @Shadow public abstract int getY(int x, int y);

    @Inject(method = "render", at = @At("TAIL"), remap = false, require = 0)
    private void rsi$renderNetworkAmount(EmiDrawContext context, int mouseX, int mouseY,
                                         float delta, int startIndex, CallbackInfo ci) {
        if (pageSize <= 0 || !JeiNetworkOverlayRenderer.shouldRender()) return;
        List<? extends EmiIngredient> stacks = getStacks();
        if (stacks == null || stacks.isEmpty()) return;
        GuiGraphics graphics = context.raw();
        int index = startIndex;
        int size = stacks.size();
        for (int y = 0; y < th && index < size; y++) {
            int rowWidth = getWidth(y);
            for (int x = 0; x < rowWidth && index < size; x++) {
                EmiIngredient ingredient = stacks.get(index++);
                if (ingredient == null || ingredient.isEmpty()) continue;
                List<EmiStack> emiStacks = ingredient.getEmiStacks();
                if (emiStacks.size() != 1) continue;
                ItemStack item = emiStacks.get(0).getItemStack();
                if (item.isEmpty()) continue;
                JeiNetworkOverlayRenderer.render(graphics, item, getX(x, y) + 1, getY(x, y) + 1);
            }
        }
    }
}
