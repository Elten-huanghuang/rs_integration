package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import net.minecraft.world.item.ItemStack;

/** 累计重复合成结果，拒绝过时结果及不同产物变体混入。 */
public final class RepeatedCraftingOutputAccumulator {

    private ItemStack combined = ItemStack.EMPTY;

    boolean add(ItemStack output) {
        if (output == null || output.isEmpty()) return false;
        if (combined.isEmpty()) {
            combined = output.copy();
            return true;
        }
        if (!MaterialMatcher.equivalentRuntimeFragment(combined, output)) return false;
        combined.grow(output.getCount());
        return true;
    }

    ItemStack result() {
        return combined.copy();
    }
}
