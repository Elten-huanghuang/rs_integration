package com.huanghuang.rsintegration.mixin.touhoulittlemaid;

import com.huanghuang.rsintegration.mods.touhoulittlemaid.PersonalityResonance;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

@Pseudo
@Mixin(targets = "cn.blockforge.touhou_little_maid_personality.integration.EchoesOfDaysPastFeature", remap = false)
public abstract class PersonalityRecordsMixin {
    // 两个循环都从背包第 9 格开始。追加唱片后仍由原模组按种类去重并建立播放列表。
    @ModifyExpressionValue(method = {"entries", "recordTypes"}, at = @At(value = "INVOKE",
            target = "Ljava/lang/Math;min(II)I"), require = 2)
    private static int rsi$recordLimit(int limit, Player player, @Share("records") LocalRef<List<ItemStack>> records) {
        if (!(player instanceof ServerPlayer serverPlayer)) return limit;
        if (records.get() == null) records.set(PersonalityResonance.records(serverPlayer));
        return limit + records.get().size();
    }

    @WrapOperation(method = {"entries", "recordTypes"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;"), require = 2)
    private static Object rsi$recordAt(NonNullList<ItemStack> inventory, int index, Operation<Object> original,
                                       @Share("records") LocalRef<List<ItemStack>> records) {
        int offset = index - Math.min(36, inventory.size());
        return offset >= 0 && records.get() != null ? records.get().get(offset) : original.call(inventory, index);
    }
}
