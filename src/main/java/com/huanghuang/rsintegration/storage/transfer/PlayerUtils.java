package com.huanghuang.rsintegration.storage.transfer;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.inventory.PlayerInventorySupport;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

public final class PlayerUtils {

    @FunctionalInterface
    public interface FluidTokenRetainer {
        void retain(ServerPlayer player, ItemStack token, @Nullable CraftStorageEndpoint endpoint);
    }

    private static volatile Function<INetwork, CraftStorageEndpoint> networkEndpointResolver;
    private static volatile FluidTokenRetainer fluidTokenRetainer = (player, token, endpoint) -> {};

    private PlayerUtils() {}

    public static void registerNetworkEndpointResolver(Function<INetwork, CraftStorageEndpoint> resolver) {
        if (resolver != null) networkEndpointResolver = resolver;
    }

    public static CraftStorageEndpoint resolveNetworkEndpoint(INetwork network) {
        Function<INetwork, CraftStorageEndpoint> resolver = networkEndpointResolver;
        return resolver == null ? null : resolver.apply(network);
    }

    public static void registerFluidTokenRetainer(FluidTokenRetainer retainer) {
        if (retainer != null) fluidTokenRetainer = retainer;
    }

    @Nullable
    public static ServerPlayer getOnlinePlayer(MinecraftServer server, UUID playerId) {
        if (server == null || server.getPlayerList() == null) return null;
        return server.getPlayerList().getPlayer(playerId);
    }

    public static boolean isPlayerOnline(ServerPlayer player) {
        return player != null && !player.hasDisconnected();
    }

    /** 统一收集玩家随身全部槽位物品（主背包、副手、护甲及可选 Curios 饰品栏）。 */
    public static List<ItemStack> allCarriedStacks(@Nullable Player player) {
        if (player == null || player.getInventory() == null) return List.of();
        List<ItemStack> stacks = new ArrayList<>();
        stacks.addAll(player.getInventory().items);
        stacks.addAll(player.getInventory().offhand);
        stacks.addAll(player.getInventory().armor);
        try {
            stacks.addAll(CuriosAccess.stacks(player));
        } catch (RuntimeException ignored) {
            // Curios 为可选依赖，异常时保留背包/副手/护甲结果。
        }
        return stacks;
    }

    /**
     * Insert into the main inventory without ever presenting it with an
     * over-sized stack. Some modded inventory implementations place an input
     * stack into an empty slot verbatim instead of enforcing its item limit.
     */
    public static ItemStack insertIntoPlayerInventory(ServerPlayer player, ItemStack stack) {
        return PlayerInventorySupport.insertIntoPlayerInventory(player, stack);
    }

    public static ItemStack insertMaxSizedChunks(ItemStack stack, Consumer<ItemStack> insertion) {        return PlayerInventorySupport.insertMaxSizedChunks(stack, insertion);
    }

    /** 先尝试玩家背包，只把真实剩余量写入存储，存储也无法接收时才掉落。 */
    public static boolean safeGiveToPlayer(
            ServerPlayer player,
            ItemStack stack,
            @Nullable INetwork network
    ) {
        return safeGiveToStorage(player, stack,
                network == null ? null : resolveNetworkEndpoint(network));
    }

    /**
     * 后端无关的安全交付：玩家背包优先，背包满或区块未加载时写入所选存储端点。
     * 剩余物按正常堆叠大小掉落在玩家脚边；无法生成掉落物时才进入持久恢复队列。
     */
    public static boolean safeGiveToStorage(
            ServerPlayer player,
            ItemStack stack,
            @Nullable CraftStorageEndpoint endpoint
    ) {
        if (stack.isEmpty()) return true;
        if (FluidTokenItem.isToken(stack)) {
            fluidTokenRetainer.retain(player, stack, endpoint);
            return false;
        }

        ItemStack leftover = stack.copy();
        boolean playerChunkLoaded = player.level().hasChunkAt(player.blockPosition());
        if (playerChunkLoaded) {
            leftover = insertIntoPlayerInventory(player, leftover);
        }

        if (!leftover.isEmpty() && endpoint != null) {
            StorageOperationResult result = CraftStorageEndpoint.insertInternal(endpoint, player, leftover, false);
            if (result.remainder().isEmpty()) {
                RsiCore.LOGGER.error(
                        "[RSI] Storage outcome is unknown; not retrying to avoid duplication: {} x{}",
                        ItemStackUtils.registryId(leftover), leftover.getCount());
                return false;
            }
            ItemStack before = leftover.copy();
            leftover = result.remainder().orElseThrow();
            int stored = before.getCount() - leftover.getCount();
            if (stored > 0) {
                RsiCore.LOGGER.warn(
                        "[RSI] Player inventory could not accept item; redirected {} x{} to storage",
                        ItemStackUtils.registryId(before), stored);
            }
        }

        if (leftover.isEmpty()) return true;
        dropOrRetainItem(player, leftover, playerChunkLoaded);
        return false;
    }

    /** 处理背包和存储已拒收的普通物品，不重复尝试写入。 */
    public static void dropOrRetainItem(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) return;
        dropOrRetainItem(player, stack.copy(), player.level().hasChunkAt(player.blockPosition()));
    }

    private static void dropOrRetainItem(ServerPlayer player, ItemStack leftover, boolean playerChunkLoaded) {
        if (playerChunkLoaded && !player.hasDisconnected()) {
            int maxStackSize = Math.max(1, leftover.getMaxStackSize());
            while (!leftover.isEmpty()) {
                int count = Math.min(maxStackSize, leftover.getCount());
                ItemEntity drop = new ItemEntity(player.level(), player.getX(),
                        player.getY() + 0.5, player.getZ(), leftover.copyWithCount(count));
                // 标记为玩家掉落，避免被附近机器的产物捕获区再次收走。
                drop.setThrower(player.getUUID());
                drop.setDefaultPickUpDelay();
                if (!player.level().addFreshEntity(drop)) break;
                leftover.shrink(count);
            }
        }
        if (leftover.isEmpty()) return;
        MinecraftServer server = player.getServer();
        if (server == null) return;
        CraftItemRecovery recovery = CraftItemRecovery.get(server);
        boolean alreadyPending = recovery.hasPending(player.getUUID());
        recovery.retain(player.getUUID(), leftover);
        if (!alreadyPending) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.CRAFTING, "rsi.item_recovery.pending");
        }
        RsiCore.LOGGER.warn(
                "[RSI] Item retained in recovery because player inventory and storage rejected it: {} x{} owner={}",
                ItemStackUtils.registryId(leftover),
                leftover.getCount(),
                player.getUUID());
    }

    /** 无修改前快照时同步全部背包槽，扣料和退款也不能只依赖当前菜单的槽位。 */
    public static void broadcastInventoryChanges(ServerPlayer player) {
        PlayerInventorySupport.broadcastInventoryChanges(player);
    }

    public static void flushDeferredInventorySync(ServerPlayer player) {
        PlayerInventorySupport.flushDeferredInventorySync(player);
    }
}
