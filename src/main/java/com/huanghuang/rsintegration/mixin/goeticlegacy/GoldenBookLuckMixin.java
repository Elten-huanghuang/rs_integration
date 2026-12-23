package com.huanghuang.rsintegration.mixin.goeticlegacy;

import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.mods.goety.GoldenBookResonance;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** 让共振盘中的黄金之书同样参与幸运值加成计算。 */
@Pseudo
@Mixin(targets = "com.qoocies.goeticlegacy.common.goldenbook.GoldenBookLuck", remap = false)
public abstract class GoldenBookLuckMixin {

    @Shadow(remap = false)
    private static int bonus(ServerPlayer player, ItemStack stack) {
        throw new AssertionError();
    }

    @WrapOperation(
            method = "highest",
            at = @At(value = "INVOKE", target = "Lcom/qoocies/goeticlegacy/common/goldenbook/GoldenBookLuck;scaledBonus(I)D")
    )
    private static double rsi$includeResonanceGoldenBookLuck(int existingMax, Operation<Double> original,
                                                             @Local(argsOnly = true) ServerPlayer player) {
        int max = GoldenBookResonance.maxLuckCount(
                existingMax, ResonanceInventoryBridge.getViews(player), stack -> bonus(player, stack));
        return original.call(max);
    }
}
