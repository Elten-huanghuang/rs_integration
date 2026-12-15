package com.huanghuang.rsintegration.mixin.minecraft;

import com.huanghuang.rsintegration.feature.doll.client.DollFlightClient;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在客户端向服务端同步飞行状态前保护晃晃玩偶的飞行权限，防止其他模组双端清零时误报停飞。 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerDollFlightMixin {

    @Inject(method = "onUpdateAbilities", at = @At("HEAD"))
    private void rsi$preserveDollFlightBeforeLocalSync(CallbackInfo ci) {
        DollFlightClient.preserveLocalFlight((LocalPlayer) (Object) this);
    }
}
