package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

/** Client-side binding backend detection without linking RS packet classes. */
public final class BindingBackendResolver {
    private BindingBackendResolver() {}

    public static boolean isBeyondDimensionsBinding(ResourceLocation dim, BlockPos pos) {
        if (!ModList.get().isLoaded("beyonddimensions")) return false;
        var player = Minecraft.getInstance().player;
        if (player == null || dim == null || pos == null) return false;
        for (ItemStack stack : PlayerUtils.allCarriedStacks(player)) {
            if (stack.isEmpty()) continue;
            ResourceLocation itemId = ForgeRegistries.ITEMS
                    .getKey(stack.getItem());
            if (itemId == null || !"beyonddimensions".equals(itemId.getNamespace())
                    || !"net_terminal_item".equals(itemId.getPath())) continue;
            if (ClientBindingLookup.hasBinding(stack, dim, pos)) return true;
        }
        return false;
    }
}
