package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** RS 原生流体与递归合成物品账本之间的边界，绝不把流体凭据当作 RS 物品存储。 */
public final class InkFluidSupport {
    public static final int BOTTLE_AMOUNT = 250;
    private InkFluidSupport() {}

    public static boolean isInk(FluidStack fluid) {
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(fluid.getFluid());
        return id != null && id.getNamespace().equals("irons_spellbooks")
                && Set.of("common_ink", "uncommon_ink", "rare_ink", "epic_ink", "legendary_ink")
                .contains(id.getPath());
    }

    public static List<ItemStack> snapshot(INetwork network, Set<Item> itemTypes) {
        if (!ModItems.ALCHEMIST_INK_FLUID.isPresent()
                || (itemTypes != null && !itemTypes.contains(ModItems.ALCHEMIST_INK_FLUID.get()))) return List.of();
        var cache = network.getFluidStorageCache();
        if (cache == null || cache.getList() == null) return List.of();
        List<ItemStack> result = new ArrayList<>();
        for (var entry : cache.getList().getStacks()) {
            FluidStack fluid = entry.getStack();
            // 炼金机也使用这套流体账本，包括水、熔岩和模组流体。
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
