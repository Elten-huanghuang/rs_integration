package com.huanghuang.rsintegration.mixin.beyonddimensions;

import com.huanghuang.rsintegration.machine.client.MachineHubPage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.8 的侧边栏页签点击最终都会走到 {@code BdPageSelection#open(String)}。
 *
 * <p>RSI 的入口在切页前由 {@link MachineHubPage#handleRailClick(String)} 处理，
 * 避免存储内容被空页面替换。其余页签沿用 BD 行为。</p>
 */
@Pseudo
@Mixin(targets = "com.wintercogs.beyonddimensions.client.ui.base.BdPageSelection", remap = false)
public abstract class BdPageSelectionMixin {

    @Inject(method = "open", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void rsi$interceptRailClick(String pageId, CallbackInfo ci) {
        if (MachineHubPage.handleRailClick(pageId)) {
            ci.cancel();
        }
    }
}
