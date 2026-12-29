package com.huanghuang.rsintegration.feature.foodorder;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.function.Supplier;

/** 无配方时只交付成品。背包本身是交付目的地，已有一份就无需再搬运。 */
public enum FoodOrderStock {
    CARRIED("rsi.food_order.result.carried"),
    TAKEN("rsi.food_order.result.taken"),
    MISSING("rsi.food_order.error.no_stock"),
    FULL("rsi.food_order.error.inventory_full");

    public final String key;

    FoodOrderStock(String key) {
        this.key = key;
    }

    public static FoodOrderStock takeOne(ServerPlayer player, ItemStack product,
                                         Supplier<CraftStorageEndpoint> storage) {
        if (product.isEmpty()) return MISSING;
        ItemStack one = product.copyWithCount(1);
        for (ItemStack stack : PlayerUtils.allCarriedStacks(player)) {
            if (!stack.isEmpty() && ItemStack.isSameItemSameTags(stack, one)) return CARRIED;
        }
        CraftStorageEndpoint endpoint = storage.get();
        if (endpoint == null || !StorageRestockSupport.canExtract(endpoint, player)) return MISSING;
        var inventory = player.getInventory();
        if (inventory.getFreeSlot() < 0 && inventory.getSlotWithRemainingSpace(one) < 0) return FULL;
        ItemStack taken = StorageRestockSupport.extractStackable(endpoint, player, one, 1);
        if (taken.isEmpty()) return MISSING;
        if (taken.getCount() != 1 || !inventory.add(taken)) {
            StorageRestockSupport.refund(endpoint, player, List.of(taken), "product pickup");
            return FULL;
        }
        inventory.setChanged();
        return TAKEN;
    }

    public boolean delivered() {
        return this == CARRIED || this == TAKEN;
    }
}
