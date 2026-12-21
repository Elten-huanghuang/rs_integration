package com.huanghuang.rsintegration.mixin.touhoulittlemaid;

import com.huanghuang.rsintegration.mods.touhoulittlemaid.PersonalityResonance;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "cn.blockforge.touhou_little_maid_personality.ripple.Memories", remap = false)
public abstract class PersonalityMemoriesMixin {
    // 仅补充玩家背包遍历，女仆双手仍由原模组单独处理。
    @WrapOperation(method = "visit", at = @At(value = "INVOKE", ordinal = 0, target =
            "Lcn/blockforge/touhou_little_maid_personality/ripple/Memories;visitBow(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;Lcn/blockforge/touhou_little_maid_personality/ripple/Memories$Work;)V"),
            require = 0)
    private static void rsi$visitDiskBows(ServerPlayer player, ItemStack stack, LivingEntity witness,
                                         @Coerce Object work, Operation<Void> original,
                                         @Share("visitedDisk") LocalBooleanRef visited) {
        original.call(player, stack, witness, work);
        if (visited.get()) return;
        visited.set(true);
        PersonalityResonance.visitBows(player, bow -> original.call(player, bow, witness, work));
    }
}
