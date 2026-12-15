package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.feature.ftbquests.QuestWalletSources;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 把 Lightman's Currency 钱包暴露为 FTB 任务的额外材料来源。
 */
public final class LightmansCurrencyQuestWalletSource implements QuestWalletSources.Source {

    public static final LightmansCurrencyQuestWalletSource INSTANCE = new LightmansCurrencyQuestWalletSource();

    private LightmansCurrencyQuestWalletSource() {}

    @Override
    public Map<StackKey, Long> available(ServerPlayer player) {
        Map<StackKey, Long> counts = new HashMap<>();
        if (player == null || !LightmansCurrencyBridge.isAvailable()) return counts;

        ItemStack wallet = LightmansCurrencyBridge.getWallet(player);
        if (wallet.isEmpty()) return counts;
        SimpleContainer inventory = LightmansCurrencyBridge.walletInventory(wallet);
        if (inventory == null) return counts;

        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !LightmansCurrencyBridge.isCoin(stack)) continue;
            counts.merge(StackKey.of(stack, true), (long) stack.getCount(), Long::sum);
        }
        return counts;
    }

    @Override
    public int moveToInventory(ServerPlayer player, Predicate<ItemStack> matcher, int limit) {
        if (player == null || matcher == null || limit <= 0) return 0;
        if (!LightmansCurrencyBridge.isAvailable()) return 0;

        ItemStack wallet = LightmansCurrencyBridge.getWallet(player);
        if (wallet.isEmpty()) return 0;
        SimpleContainer inventory = LightmansCurrencyBridge.walletInventory(wallet);
        if (inventory == null) return 0;

        int moved = 0;
        for (int slot = 0; slot < inventory.getContainerSize() && moved < limit; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !matcher.test(stack)) continue;

            int take = Math.min(stack.getCount(), limit - moved);
            ItemStack taken = stack.split(take);
            player.getInventory().add(taken);
            int movedNow = take - taken.getCount();
            if (movedNow > 0) moved += movedNow;
            if (!taken.isEmpty()) {
                // 背包放不下的部分放回钱包原槽，防止物品丢失。
                stack.grow(taken.getCount());
                inventory.setItem(slot, stack);
                break;
            }
            inventory.setItem(slot, stack);
        }

        if (moved > 0) {
            inventory.setChanged();
            LightmansCurrencyBridge.saveWallet(wallet, inventory);
            LightmansCurrencyBridge.notifyUpdated(player);
        }
        return moved;
    }
}
