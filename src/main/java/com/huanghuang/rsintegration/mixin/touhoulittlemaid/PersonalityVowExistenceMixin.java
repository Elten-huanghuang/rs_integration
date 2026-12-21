package com.huanghuang.rsintegration.mixin.touhoulittlemaid;

import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "cn.blockforge.touhou_little_maid_personality.EternalVowExistence", remap = false)
public abstract class PersonalityVowExistenceMixin {
    @Shadow
    private static boolean stackContains(ItemStack stack, String token) {
        throw new AssertionError();
    }

    @Inject(method = "foundInOnlinePlayer(Lnet/minecraft/server/MinecraftServer;Ljava/lang/String;)Z",
            at = @At("RETURN"), cancellable = true)
    private static void rsi$findStoredMaid(MinecraftServer server, String token, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() || server == null || token == null || token.isBlank()) return;
        for (var player : server.getPlayerList().getPlayers()) {
            if (ResonanceInventoryBridge.hasItem(player, stack -> stackContains(stack, token))) {
                cir.setReturnValue(true);
                return;
            }
        }
    }
}
