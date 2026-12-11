package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;

/** 与可被下游消耗的任务库存分开，只累计真实产出。 */
public final class CraftProductionHistory {
    private final Map<IntegrationResourceKey, Long> produced = new HashMap<>();

    public void record(ItemStack stack) {
        record(stack, stack.getCount());
    }

    public void record(ItemStack stack, long amount) {
        if (amount > 0 && !stack.isEmpty() && !FluidTokenItem.isToken(stack)) {
            add(IntegrationResourceKey.item(stack), amount);
        }
    }

    public void record(ItemStack stack, OutputKind kind) {
        if (isProduction(kind)) record(stack);
    }

    public void record(CollectedOutput output) {
        if (output.resource().kind() != IntegrationResourceKey.ResourceKind.ITEM) return;
        switch (output.outputKind()) {
            case PRIMARY, SECONDARY, TRANSFORMED, DYNAMIC -> add(output.resource(), output.amount());
            default -> {}
        }
    }

    public static boolean isProduction(OutputKind kind) {
        return switch (kind) {
            case PRIMARY, SECONDARY, TRANSFORMED, DYNAMIC -> true;
            default -> false;
        };
    }

    private void add(IntegrationResourceKey key, long count) {
        produced.merge(key, count, SaturatingLongMath::add);
    }

    public Map<IntegrationResourceKey, Long> snapshot() {
        return Map.copyOf(produced);
    }
}
