package com.huanghuang.rsintegration.mixin.obscuretooltips;

import com.huanghuang.rsintegration.client.storage.DiskTooltipBackground;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/** 兼容 Obscure Tooltips 2.x（com.obscuria.tooltips）：让 RSI 自定义底板物品回退原版提示框流程。 */
@Pseudo
@Mixin(targets = "com.obscuria.tooltips.client.StyleManager", remap = false)
public abstract class ObscureTooltipLegacyStyleMixin {
    @Inject(method = "getStyleFor(Lnet/minecraft/world/item/ItemStack;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void rsi$keepCustomBackground(ItemStack stack, CallbackInfoReturnable<Optional<?>> cir) {
        if (RSIntegrationConfig.enabled(RSIntegrationConfig.CLIENT_SPEC,
                RSIntegrationConfig.TOOLTIP_OBSCURE_COMPAT)
                && stack != null && !stack.isEmpty()
                && DiskTooltipBackground.hasCustomBackground(stack.getItem())) {
            cir.setReturnValue(Optional.empty());
        }
    }
}
