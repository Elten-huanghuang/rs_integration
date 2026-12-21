package com.huanghuang.rsintegration.mixin.touhoulittlemaid;

import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.UUID;

@Pseudo
@Mixin(targets = "cn.blockforge.touhou_little_maid_personality.EternalVow", remap = false)
public abstract class PersonalityVowMixin {
    @Shadow
    private static boolean stackCarriesBoundVowFor(ItemStack stack, UUID owner) {
        throw new AssertionError();
    }

    @Inject(method = "playerCarriesStoredVowMaid(Lnet/minecraft/server/level/ServerPlayer;)Z",
            at = @At("RETURN"), cancellable = true)
    private static void rsi$checkCarriedMaid(ServerPlayer player, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && ResonanceInventoryBridge.hasItem(player,
                stack -> stackCarriesBoundVowFor(stack, player.getUUID()))) cir.setReturnValue(true);
    }

    @Inject(method = "hasAnyTraceOfVowMaid(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;)Z",
            at = @At("RETURN"), cancellable = true)
    private static void rsi$checkStoredMaid(MinecraftServer server, UUID owner, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() || server == null || owner == null) return;
        for (var player : server.getPlayerList().getPlayers()) {
            if (ResonanceInventoryBridge.hasItem(player, stack -> stackCarriesBoundVowFor(stack, owner))) {
                cir.setReturnValue(true);
                return;
            }
        }
    }
}
