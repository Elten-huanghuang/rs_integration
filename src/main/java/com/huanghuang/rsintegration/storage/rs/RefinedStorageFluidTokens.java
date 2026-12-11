package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** RS 原生流体与合成流体凭据之间的边界，绝不把流体凭据当作 RS 物品存储。 */
public final class RefinedStorageFluidTokens {
    private RefinedStorageFluidTokens() {}

    public static List<ItemStack> snapshot(INetwork network, Set<Item> itemTypes) {
        if (!RsiItems.ALCHEMIST_INK_FLUID.isPresent()
                || (itemTypes != null && !itemTypes.contains(RsiItems.ALCHEMIST_INK_FLUID.get()))) return List.of();
        var cache = network.getFluidStorageCache();
        if (cache == null || cache.getList() == null) return List.of();
        List<ItemStack> result = new ArrayList<>();
        for (var entry : cache.getList().getStacks()) {
            FluidStack fluid = entry.getStack();
            if (!fluid.isEmpty()) result.add(FluidTokenItem.token(fluid));
        }
        return result;
    }

    public static ItemStack extract(INetwork network, ItemStack template, int amount, boolean simulate) {
        FluidStack requested = FluidTokenItem.fluid(template);
        if (requested.isEmpty() || amount <= 0) return ItemStack.EMPTY;
        FluidStack extracted = network.extractFluid(requested, amount, simulate ? Action.SIMULATE : Action.PERFORM);
        if (extracted == null) throw new IllegalStateException("RS 返回了无效的流体提取结果");
        return extracted.isEmpty() ? ItemStack.EMPTY : FluidTokenItem.token(template.getItem(), extracted);
    }

    public static ItemStack insert(INetwork network, ItemStack stack, boolean simulate) {
        FluidStack requested = FluidTokenItem.fluid(stack);
        if (requested.isEmpty()) return stack.copy();
        FluidStack remainder = network.insertFluid(requested, requested.getAmount(), simulate ? Action.SIMULATE : Action.PERFORM);
        if (remainder == null) throw new IllegalStateException("RS 返回了无效的流体存入结果");
        return remainder.isEmpty() ? ItemStack.EMPTY : FluidTokenItem.token(stack.getItem(), remainder);
    }
}
