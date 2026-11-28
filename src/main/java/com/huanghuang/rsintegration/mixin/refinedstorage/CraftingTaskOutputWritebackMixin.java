package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.crafting.NetworkOutputReception;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;

/** 原生合成已经核销的产物及取消退款不能再被 RSI 等待项认领。 */
@Mixin(value = CraftingTask.class, remap = false)
public abstract class CraftingTaskOutputWritebackMixin {
    // 按方法签名隔离原生任务；其他模组替换内部回写调用时也不影响注入。
    @WrapMethod(method = "update()Z", require = 1)
    private boolean rsi$update(Operation<Boolean> original) {
        return NetworkOutputReception.internal(original::call);
    }

    @WrapMethod(method = "onCancelled()V", require = 1)
    private void rsi$cancel(Operation<Void> original) {
        NetworkOutputReception.internal(original::call);
    }

    @WrapMethod(method = "onTrackedInsert(Lnet/minecraft/world/item/ItemStack;I)I", require = 1)
    private int rsi$trackItem(ItemStack stack, int amount, Operation<Integer> original) {
        return NetworkOutputReception.internal(() -> original.call(stack, amount));
    }

    @WrapMethod(method = "onTrackedInsert(Lnet/minecraftforge/fluids/FluidStack;I)I", require = 1)
    private int rsi$trackFluid(FluidStack stack, int amount, Operation<Integer> original) {
        return NetworkOutputReception.internal(() -> original.call(stack, amount));
    }
}
