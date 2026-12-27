package com.huanghuang.rsintegration.storage;

import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/**
 * 仅按物品或流体身份唤醒任务：入库和出库都可能触发重试，无需绝对数量。
 * 旧后端继续调用原有数量回调；支持身份通知的后端可以跳过查询库存。
 */
public interface StorageIdentityChangeListener extends StorageItemChangeListener {
    void onItemIdentityChanged(ItemStack stack);
    void onFluidIdentityChanged(FluidStack stack);

    @Override
    default void onChanged(ItemStack stack, long amount) {
        onItemIdentityChanged(stack);
    }

    @Override
    default void onFluidChanged(FluidStack stack, long amount) {
        onFluidIdentityChanged(stack);
    }
}
