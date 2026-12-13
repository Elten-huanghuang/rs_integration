package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.feature.craftingstation.StonecutterScreenAccess;
import com.huanghuang.rsintegration.feature.craftingstation.client.GridScreenSmithingController;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** RS 终端底部多工作站区域混入；具体绘制与交互已收口到 {@link GridScreenSmithingController}。 */
@Mixin(value = GridScreen.class, remap = false)
public abstract class GridScreenSmithingMixin implements StonecutterScreenAccess {
    @Unique
    private final GridScreenSmithingController rsi$controller = new GridScreenSmithingController();

    @Override
    public int rsi$getStonecutterStartIndex() {
        return rsi$controller.stonecutterStartIndex();
    }

    @Inject(method = "renderBackground", at = @At("TAIL"), remap = false)
    private void rsi$renderSmithingBackground(GuiGraphics graphics, int guiLeft, int guiTop,
                                              int mouseX, int mouseY, CallbackInfo ci) {
        GridScreen screen = (GridScreen) (Object) this;
        if (screen.getMenu().getGrid().getGridType() != GridType.CRAFTING) return;
        rsi$controller.renderBackground(screen, graphics, guiLeft, guiTop, mouseX, mouseY);
    }

    @Inject(method = "tick", at = @At("TAIL"), remap = false)
    private void rsi$tickSmithingSlots(int guiLeft, int guiTop, CallbackInfo ci) {
        GridContainerMenu menu = ((GridScreen) (Object) this).getMenu();
        if (menu.getGrid().getGridType() != GridType.CRAFTING) return;
        rsi$controller.tick(menu);
    }

    @Inject(method = "renderForeground", at = @At("TAIL"), remap = false)
    private void rsi$renderSmithingButton(GuiGraphics graphics, int mouseX, int mouseY, CallbackInfo ci) {
        GridScreen screen = (GridScreen) (Object) this;
        if (screen.getGrid().getGridType() != GridType.CRAFTING) return;
        rsi$controller.renderForeground(screen, graphics, mouseX, mouseY);
    }

    @Inject(method = "m_6375_", at = @At("HEAD"), cancellable = true)
    private void rsi$clickSmithingButton(double mouseX, double mouseY, int button,
                                         CallbackInfoReturnable<Boolean> cir) {
        if (button != 0) return;
        GridScreen screen = (GridScreen) (Object) this;
        // 样板终端的写入按钮、输出槽与工作站按钮重叠，必须先排除非合成终端。
        if (screen.getGrid().getGridType() != GridType.CRAFTING) return;
        if (rsi$controller.mouseClicked(screen, mouseX, mouseY)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_7933_", at = @At("HEAD"), cancellable = true, remap = false)
    private void rsi$handleAnvilNameKey(int keyCode, int scanCode, int modifiers,
                                        CallbackInfoReturnable<Boolean> cir) {
        GridScreen screen = (GridScreen) (Object) this;
        if (screen.getGrid().getGridType() != GridType.CRAFTING) return;
        if (rsi$controller.keyPressed(screen, keyCode, scanCode, modifiers)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_5534_", at = @At("HEAD"), cancellable = true, remap = false)
    private void rsi$handleAnvilNameCharacter(char character, int modifiers,
                                              CallbackInfoReturnable<Boolean> cir) {
        GridScreen screen = (GridScreen) (Object) this;
        if (screen.getGrid().getGridType() != GridType.CRAFTING) return;
        if (rsi$controller.charTyped(screen, character, modifiers)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_6050_", at = @At("HEAD"), cancellable = true)
    private void rsi$scrollStonecutterRecipes(double mouseX, double mouseY, double scroll,
                                              CallbackInfoReturnable<Boolean> cir) {
        GridScreen screen = (GridScreen) (Object) this;
        if (screen.getGrid().getGridType() != GridType.CRAFTING) return;
        if (rsi$controller.mouseScrolled(screen, mouseX, mouseY, scroll)) {
            cir.setReturnValue(true);
        }
    }
}
