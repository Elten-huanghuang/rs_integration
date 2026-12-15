package com.huanghuang.rsintegration.mixin.enigmaticaddons;

import auviotre.enigmatic.addon.contents.items.RevivalLeaf;
import com.huanghuang.rsintegration.feature.doll.DollFlight;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.theillusivec4.curios.api.SlotContext;

/**
 * 避免使用独占式 @Redirect 拦截 hasCurio，改用可叠加的 @ModifyVariable 与 @Inject：
 * 佩戴有效晃晃玩偶时压制复苏之叶的局部 flying 标记（跳过 -0.012 下沉拉扯与飞行粒子）
 * 并跳过 handleFlight 飞行接管，保留其解毒/挂毒/催熟等其余效果。
 */
@Mixin(value = RevivalLeaf.class, remap = false)
public abstract class RevivalLeafMixin {

    @ModifyVariable(method = "curioTick", at = @At("STORE"), ordinal = 0, require = 0)
    private boolean rsi$suppressRevivalSinkAndParticles(boolean flying, SlotContext slotContext, ItemStack stack) {
        if (!flying) return false;
        return !(slotContext.entity() instanceof Player player && DollFlight.hasActiveFlight(player));
    }

    @Inject(method = "handleFlight", at = @At("HEAD"), cancellable = true, require = 0)
    private void rsi$skipRevivalFlightControl(Player player, CallbackInfo ci) {
        if (DollFlight.hasActiveFlight(player)) {
            ci.cancel();
        }
    }
}
