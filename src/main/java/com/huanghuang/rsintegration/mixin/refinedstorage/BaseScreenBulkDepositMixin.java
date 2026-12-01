package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.feature.unifiedgrid.client.UnifiedGridClient;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BaseScreen.class, remap = false)
public abstract class BaseScreenBulkDepositMixin {
    // 跟 AE 一样在槽位点击阶段替换操作，保留原版的按下、松开和拖拽状态。
    @Inject(method = {"slotClicked", "m_6597_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$depositPlayerRegion(Slot slot, int slotId, int button, ClickType type, CallbackInfo ci) {
        if ((Object) this instanceof GridScreen screen && UnifiedGridClient.bulkDeposit(screen, slot, button, type)) {
            ci.cancel();
        }
    }
}
