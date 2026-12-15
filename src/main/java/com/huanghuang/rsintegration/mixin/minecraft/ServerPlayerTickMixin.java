package com.huanghuang.rsintegration.mixin.minecraft;


import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.DollFlight;
import com.huanghuang.rsintegration.network.gui.RemoteGuiAuth;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerTickMixin {

    @Inject(method = "tick", at = @At("TAIL"))
    private void rsi$flushDeferredInventorySync(CallbackInfo ci) {
        PlayerUtils.flushDeferredInventorySync((ServerPlayer) (Object) this);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    public void rsi$tickHead(CallbackInfo ci) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        DollFlight.recordFlying(self);
        if (RemoteGuiAuth.isAuthorizedCurrentMenu(self)) {
            RsiCore.LOGGER.debug("[RSI-Tick] Auth active for player={}, container={}",
                    self.getName().getString(),
                    self.containerMenu != null ? self.containerMenu.getClass().getSimpleName() : "null");
        }
    }

    @Inject(method = "onUpdateAbilities", at = @At("HEAD"))
    private void rsi$preserveDollFlightBeforeAbilitySync(CallbackInfo ci) {
        DollFlight.preserveBeforeAbilitySync((ServerPlayer) (Object) this);
    }

    @WrapOperation(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;stillValid(Lnet/minecraft/world/entity/player/Player;)Z"
            )
    )
    public boolean rsi$wrapStillValidTick(AbstractContainerMenu menu, Player player,
                                          Operation<Boolean> original) {
        if (RemoteGuiAuth.isAuthorized((ServerPlayer) player, menu)) {
            RsiCore.LOGGER.debug("[RSI-Tick] stillValid bypassed for {}",
                    player.getName().getString());
            return true;
        }
        boolean result = original.call(menu, player);
        if (!result) {
            RsiCore.LOGGER.debug("[RSI-Tick] stillValid=FALSE for {} menu={} (no auth)",
                    player.getName().getString(), menu.getClass().getSimpleName());
        }
        return result;
    }
}
