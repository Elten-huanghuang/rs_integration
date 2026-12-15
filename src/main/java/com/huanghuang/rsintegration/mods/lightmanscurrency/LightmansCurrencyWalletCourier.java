package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.mods.lightmanscurrency.LightmansCurrencyBridge.Wallet;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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

    static void runForPlayer(ServerPlayer player) {
        Wallet wallet = LightmansCurrencyBridge.open(player);
        if (wallet == null) return;
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        if (endpoint == null) return;

        int budget = RSIntegrationConfig.LC_WALLET_COURIER_MAX_ITEMS.get();
        int pushed = RSIntegrationConfig.LC_WALLET_PUSH_BACK.get()
                ? pushBack(player, endpoint, wallet, budget) : 0;
        if (pushed < 0) return;

        // 钱包写回前，只有网络实际提取的原始栈可用于退款，不能退压缩后的整份快照。
        List<ItemStack> pending = new ArrayList<>();
        try {
            if (budget > pushed) pullCoins(player, endpoint, wallet.inventory(), budget - pushed, pending);
            if (pending.isEmpty() && pushed == 0) return;
            if (RSIntegrationConfig.LC_WALLET_SORT.get()) {
                LightmansCurrencyBridge.sortByValue(wallet.inventory());
            }
            if (wallet.save()) pending.clear();
        } finally {
            if (!pending.isEmpty()) {
                var recovery = CraftItemRecovery.get(player.server);
                for (ItemStack stack : pending) recovery.retain(player.getUUID(), stack);
            }
        }
    }

    /** 先扣钱包，再执行一次入库。负数表示中止本轮，禁止重放结果不明的写入。 */
    private static int pushBack(ServerPlayer player, CraftStorageEndpoint endpoint, Wallet wallet, int budget) {
        List<? extends String> chains = RSIntegrationConfig.LC_WALLET_PUSH_BACK_CHAINS.get();
        if (chains.isEmpty()) return 0;
        SimpleContainer inventory = wallet.inventory();
        int moved = 0;
        for (int slot = 0; slot < inventory.getContainerSize() && moved < budget; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            String chain = LightmansCurrencyBridge.chainOf(stack);
            if (chain == null || !chains.contains(chain)) continue;

            ItemStack request = stack.split(budget - moved);
            if (!wallet.save()) return -1;
            Optional<ItemStack> result;
            try {
                result = CraftStorageEndpoint.insertInternal(endpoint, player, request.copy(), false).remainder();
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.error("[RSI-Wallet] 钱包回存异常", failure);
                result = Optional.empty();
            }
            if (result.isEmpty()) {
                var auditId = MaterialTransferAuditLedger.get(player.server).recordUnknownStack(
                        UUID.randomUUID(), player.getUUID(), request, "钱包回存结果不明，停止自动重试");
                RsiCore.LOGGER.error("[RSI-Wallet] 回存结果不明，待核对：{}", auditId);
                return -1;
            }
            ItemStack remainder = result.get();
            moved += request.getCount() - remainder.getCount();
            if (!remainder.isEmpty()) {
                inventory.setItem(slot, stack.isEmpty() ? remainder.copy()
                        : stack.copyWithCount(stack.getCount() + remainder.getCount()));
                if (!wallet.save()) {
                    CraftItemRecovery.get(player.server).retain(player.getUUID(), remainder);
                    return -1;
                }
            }
        }
        return moved;
    }

    /** 存储网络核心硬币搬入钱包；钱包满时先压缩再继续。 */
    private static void pullCoins(ServerPlayer player, CraftStorageEndpoint endpoint,
                                  SimpleContainer inventory, int budget, List<ItemStack> pending) {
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

                ItemStack extracted = StorageRestockSupport.extractStackable(endpoint, player, template, want);
                if (extracted.isEmpty()) break;

                pending.add(extracted);
                ItemStack remainder = insertIntoContainer(inventory, extracted);
                moved += extracted.getCount() - remainder.getCount();
                if (!remainder.isEmpty()) {
                    // 实际容量发生变化，放弃未落盘的快照，将本批原始提取物全部交给恢复队列。
                    throw new IllegalStateException("钱包剩余空间不足");
                }
                inventory.setChanged();
                if (extracted.getCount() < want) break;
            }
        }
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
