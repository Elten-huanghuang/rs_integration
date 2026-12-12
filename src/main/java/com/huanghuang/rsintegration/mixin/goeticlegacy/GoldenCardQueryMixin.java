package com.huanghuang.rsintegration.mixin.goeticlegacy;

import com.huanghuang.rsintegration.feature.resonance.bridge.ClientDiskData;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.mods.goety.GoldenCardResonance;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.qoocies.goeticlegacy.common.cards.GoldenCardQuery", remap = false)
public abstract class GoldenCardQueryMixin {
    @Inject(method = "activeMask", at = @At("RETURN"), cancellable = true)
    private static void rsi$includeResonanceCards(Player player, CallbackInfoReturnable<Integer> cir) {
        if (player == null || !player.isAlive() || player.isSpectator()) return;
        int mask = 0;
        if (player instanceof ServerPlayer serverPlayer) {
            mask = GoldenCardResonance.activeMask(ResonanceInventoryBridge.getViews(serverPlayer));
        } else if (player.level().isClientSide && player.isLocalPlayer()) {
            mask = ClientDiskData.goldenCardMask();
        }
        cir.setReturnValue(cir.getReturnValueI() | mask);
    }
}
