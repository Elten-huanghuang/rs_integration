package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;

import java.util.List;
import java.util.Optional;

/**
 * Lightman's Currency 钱包与 RS 网络之间的自动搬运。
 *
 * <p>每个周期对在线玩家执行：
 * <ol>
 *   <li>钱包中 {@code pushBackChains} 链（默认 emeralds，即绿宝石与绿宝石块）回存到存储网络；</li>
 *   <li>存储网络中的核心硬币搬进钱包；钱包放不下时先按硬币链向上兑换压缩再继续。</li>
 * </ol>
 * 所有存储读写都走 {@link CraftStorageEndpoint} 抽象，RS 与超越维度均可使用。
 */
public final class LightmansCurrencyWalletCourier {

    private static int tickCounter;

    private LightmansCurrencyWalletCourier() {}

    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!RSIntegrationConfig.LC_WALLET_COURIER.get()) return;

        int interval = Math.max(20, RSIntegrationConfig.LC_WALLET_COURIER_INTERVAL_TICKS.get());
        if (++tickCounter < interval) return;
        tickCounter = 0;

        MinecraftServer server = event.getServer();
        if (server == null) return;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;

        for (ServerPlayer player : players) {
            try {
                runForPlayer(player);
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.debug("[RSI-Wallet] Courier failed for player {}: {}",
                        player.getName().getString(), failure.toString());
            }
        }
    }

    private static void runForPlayer(ServerPlayer player) {
        if (!LightmansCurrencyBridge.isAvailable()) return;
        ItemStack wallet = LightmansCurrencyBridge.getWallet(player);
        if (wallet.isEmpty()) return;

        Optional<CraftStorageEndpoint> endpointOptional = StorageRestockSupport.resolve(player);
        if (endpointOptional.isEmpty()) return;
        CraftStorageEndpoint endpoint = endpointOptional.get();

        SimpleContainer inventory = LightmansCurrencyBridge.walletInventory(wallet);
        if (inventory == null) return;

        int budget = Math.max(1, RSIntegrationConfig.LC_WALLET_COURIER_MAX_ITEMS.get());
        int pushed = 0;
        int pulled = 0;
        if (RSIntegrationConfig.LC_WALLET_PUSH_BACK.get()) {
            pushed = pushBack(player, endpoint, inventory, budget);
            budget -= pushed;
        }
        if (budget > 0) {
            pulled = pullCoins(player, endpoint, inventory, budget);
        }

        if (pushed <= 0 && pulled <= 0) return;

        if (RSIntegrationConfig.LC_WALLET_SORT.get()) {
            LightmansCurrencyBridge.sortByValue(inventory);
        }
        inventory.setChanged();
        LightmansCurrencyBridge.saveWallet(wallet, inventory);
        LightmansCurrencyBridge.notifyUpdated(player);

        RsiCore.LOGGER.debug("[RSI-Wallet] Player {} courier: wallet->storage={}, storage->wallet={}",
                player.getName().getString(), pushed, pulled);
    }

    /** 钱包中的回存链物品（默认绿宝石 / 绿宝石块）写入存储网络。 */
    private static int pushBack(ServerPlayer player, CraftStorageEndpoint endpoint,
                                SimpleContainer inventory, int budget) {
        List<? extends String> chains = RSIntegrationConfig.LC_WALLET_PUSH_BACK_CHAINS.get();
        if (chains == null || chains.isEmpty()) return 0;

        int moved = 0;
        for (int slot = 0; slot < inventory.getContainerSize() && moved < budget; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            String chain = LightmansCurrencyBridge.chainOf(stack);
            if (chain == null || !chains.contains(chain)) continue;

            int take = Math.min(stack.getCount(), budget - moved);
            ItemStack request = stack.copyWithCount(take);
            StorageOperationResult result = endpoint.insert(player, request, false);
            Optional<ItemStack> remainderOptional = result.remainder();
            if (remainderOptional.isEmpty()) continue; // 结果不明时保留原物品，避免丢失

            ItemStack remainder = remainderOptional.get();
            int inserted = take - remainder.getCount();
            if (inserted <= 0) continue;

            int untouched = stack.getCount() - take;
            if (remainder.isEmpty()) {
                if (untouched <= 0) inventory.setItem(slot, ItemStack.EMPTY);
                else stack.setCount(untouched);
            } else {
                remainder.grow(untouched);
                inventory.setItem(slot, remainder);
            }
            inventory.setChanged();
            moved += inserted;
        }
        return moved;
    }

    /** 存储网络核心硬币搬入钱包；钱包满时先压缩再继续。 */
    private static int pullCoins(ServerPlayer player, CraftStorageEndpoint endpoint,
                                 SimpleContainer inventory, int budget) {
        List<? extends String> excluded = RSIntegrationConfig.LC_WALLET_PULL_EXCLUDED_CHAINS.get();
        List<Item> coins = LightmansCurrencyBridge.collectCoreCoinItems(
                excluded == null ? List.of() : excluded);
        int moved = 0;

        for (Item coin : coins) {
            if (moved >= budget) break;
            ItemStack template = new ItemStack(coin);

            for (int pass = 0; pass < 8 && moved < budget; pass++) {
                int capacity = capacityFor(inventory, template);
                if (capacity <= 0) {
                    if (!RSIntegrationConfig.LC_WALLET_COMPRESS.get()) break;
                    LightmansCurrencyBridge.compressUp(inventory);
                    inventory.setChanged();
                    capacity = capacityFor(inventory, template);
                    if (capacity <= 0) break;
                }

                int want = Math.min(budget - moved, Math.min(capacity, template.getMaxStackSize()));
                if (want <= 0) break;

                ItemStack extracted = StorageRestockSupport.extract(endpoint, player, template, want);
                if (extracted.isEmpty()) break;

                ItemStack remainder = insertIntoContainer(inventory, extracted);
                moved += extracted.getCount() - remainder.getCount();
                if (!remainder.isEmpty()) {
                    // 放不进钱包的余量退回存储网络，不能丢失。
                    endpoint.insert(player, remainder, false);
                    break;
                }
                inventory.setChanged();
                if (extracted.getCount() < want) break;
            }
        }
        return moved;
    }

    private static int capacityFor(SimpleContainer inventory, ItemStack template) {
        int capacity = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                capacity += template.getMaxStackSize();
            } else if (ItemStack.isSameItemSameTags(stack, template)) {
                int max = Math.min(stack.getMaxStackSize(), template.getMaxStackSize());
                capacity += Math.max(0, max - stack.getCount());
            }
        }
        return capacity;
    }

    private static ItemStack insertIntoContainer(SimpleContainer inventory, ItemStack source) {
        ItemStack remaining = source.copy();
        for (int slot = 0; slot < inventory.getContainerSize() && !remaining.isEmpty(); slot++) {
            ItemStack existing = inventory.getItem(slot);
            if (existing.isEmpty() || !ItemStack.isSameItemSameTags(existing, remaining)) continue;
            int max = Math.min(existing.getMaxStackSize(), remaining.getMaxStackSize());
            int space = max - existing.getCount();
            if (space <= 0) continue;
            int move = Math.min(space, remaining.getCount());
            existing.grow(move);
            remaining.shrink(move);
            inventory.setItem(slot, existing);
        }
        for (int slot = 0; slot < inventory.getContainerSize() && !remaining.isEmpty(); slot++) {
            if (!inventory.getItem(slot).isEmpty()) continue;
            inventory.setItem(slot, remaining.copy());
            remaining = ItemStack.EMPTY;
        }
        return remaining;
    }
}
