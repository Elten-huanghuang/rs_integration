package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.core.RsiItems;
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
        return com.huanghuang.rsintegration.storage.rs.RefinedStorageFluidTokens.snapshot(network, itemTypes);
    }

    public static ItemStack extract(INetwork network, ItemStack template, int amount, boolean simulate) {
        return com.huanghuang.rsintegration.storage.rs.RefinedStorageFluidTokens.extract(network, template, amount, simulate);
    }

    public static ItemStack insert(INetwork network, ItemStack stack, boolean simulate) {
        return com.huanghuang.rsintegration.storage.rs.RefinedStorageFluidTokens.insert(network, stack, simulate);
    }
}
