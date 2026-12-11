package com.huanghuang.rsintegration.storage;

import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/** 长数量按多个流体栈交付，并限制单次操作物化的栈数。 */
public final class StorageFluidChunks {
    public static final long MAX_AMOUNT_PER_CALL = 1024L * Integer.MAX_VALUE;

    private StorageFluidChunks() {}

    public static List<FluidStack> split(FluidStack template, long amount) {
        if (amount < 0 || amount > MAX_AMOUNT_PER_CALL || (amount > 0 && template.isEmpty())) {
            throw new IllegalArgumentException("流体数量或模板无法物化");
        }
        if (amount == 0) return List.of();
        List<FluidStack> stacks = new ArrayList<>((int) ((amount - 1) / Integer.MAX_VALUE) + 1);
        for (long remaining = amount; remaining > 0L;) {
            int count = (int) Math.min(Integer.MAX_VALUE, remaining);
            FluidStack stack = template.copy();
            stack.setAmount(count);
            stacks.add(stack);
            remaining -= count;
        }
        return stacks;
    }
}
