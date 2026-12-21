package com.huanghuang.rsintegration.mixin.touhoulittlemaid;

import com.huanghuang.rsintegration.mods.touhoulittlemaid.PersonalityResonance;
import com.huanghuang.rsintegration.mods.touhoulittlemaid.PersonalityResonance.Device;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = {
        "cn.blockforge.touhou_little_maid_personality.integration.BattleDeviceLastStand",
        "cn.blockforge.touhou_little_maid_personality.EternalVowPresence"
}, remap = false)
public abstract class PersonalityBattleDeviceMixin {
    @WrapOperation(method = {"onMaidDeath", "containVowMaid"}, at = {
            @At(value = "INVOKE", target = "Lcn/blockforge/touhou_little_maid_personality/integration/BattleDeviceLastStand;findDevice(Lnet/minecraft/server/level/ServerPlayer;)Lnet/minecraft/world/item/ItemStack;"),
            @At(value = "INVOKE", target = "Lcn/blockforge/touhou_little_maid_personality/EternalVowPresence;findUsableBattleDevice(Lnet/minecraft/server/level/ServerPlayer;)Lnet/minecraft/world/item/ItemStack;")
    }, require = 1)
    private static ItemStack rsi$findDevice(ServerPlayer player, Operation<ItemStack> original,
                                           @Share("device") LocalRef<Device> selected) {
        var carried = original.call(player);
        if (carried != null && !carried.isEmpty()) return carried;
        var device = PersonalityResonance.findDevice(player);
        selected.set(device);
        return device == null ? carried : device.template();
    }

    @WrapOperation(method = {"onMaidDeath", "containVowMaid"}, at = @At(value = "INVOKE", target =
            "Lcn/blockforge/touhou_little_maid_personality/item/MonsterBattleDeviceItem;tryStoreMaid(Lnet/minecraft/world/item/ItemStack;Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;)Z"),
            require = 1)
    private static boolean rsi$storeMaid(ItemStack stack, @Coerce Object maid, Operation<Boolean> original,
                                         @Share("device") LocalRef<Device> selected) {
        var device = selected.get();
        if (device == null || device.template() != stack) return original.call(stack, maid);
        return device.store(actual -> original.call(actual, maid));
    }
}
