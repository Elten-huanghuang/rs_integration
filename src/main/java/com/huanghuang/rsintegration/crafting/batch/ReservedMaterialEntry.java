package com.huanghuang.rsintegration.crafting.batch;

import net.minecraft.world.item.ItemStack;

/** 已预留输入材料的最小视图，供缓冲计划绑定而不反向依赖 OperationStartContext。 */
public interface ReservedMaterialEntry {
    String entryId();
    ItemStack stack();
}
