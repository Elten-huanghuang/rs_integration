package com.huanghuang.rsintegration.crafting.batch;

import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** 产物预期声明的只读视图，避免 OutputAccounting 与 IBatchDelegate 形成环。 */
public interface ProductionExpectation {
    interface Expected {
        ItemStack item();
        int count();
    }

    @Nullable ItemStack getExpectedOutput();

    @Nullable Expected getExpectedProduction();
}
