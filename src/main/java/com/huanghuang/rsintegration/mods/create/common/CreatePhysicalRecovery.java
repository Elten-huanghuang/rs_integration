package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.UUID;

/**
 * Create 机器共用的无玩家上下文安全物理回收协作者。
 *
 * <p>当运行时在清理阶段传入 {@code player == null}（例如 {@code CraftNodeRuntime.cleanupFailure}）
 * 或玩家离线时，通过捕获的 {@code ownerPlayerId} 尝试解析在线玩家；无论是普通物品（含序列装配半成品
 * 完整 NBT、工具、催化剂、容器剩余物、副产物）还是流体凭据，都不会被静默吞掉，也绝不将裸
 * {@link FluidTokenItem} 掉落到世界或塞入玩家背包。</p>
 */
public final class CreatePhysicalRecovery {
    private static final String LOG_TAG = "[RSI-Create-Recovery]";

    private CreatePhysicalRecovery() {}

    /**
     * 尽量解析在线的归属玩家：优先复用调用方传入的在线玩家，其次按 {@code ownerPlayerId}
     * 从 {@link MinecraftServer} 查找，玩家离线时返回 {@code null}。
     */
    @Nullable
    public static ServerPlayer resolveOnlinePlayer(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId) {
        if (player != null && !player.hasDisconnected()) {
            return player;
        }
        MinecraftServer effectiveServer = server != null
                ? server
                : (player != null ? player.getServer() : null);
        if (effectiveServer == null || ownerPlayerId == null) {
            return null;
        }
        try {
            var playerList = effectiveServer.getPlayerList();
            if (playerList == null) return null;
            ServerPlayer online = playerList.getPlayer(ownerPlayerId);
            return online != null && !online.hasDisconnected() ? online : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * 安全归还一件已经实际取出的物理物品或流体凭据：
     * <ul>
     *     <li>若为 {@link FluidTokenItem}，强制走 {@link #returnPhysicalFluidTokenSafely}，绝不裸掉；</li>
     *     <li>若为普通物品：优先写回原 {@code endpoint}（有在线玩家时走授权内部写回，无玩家时走合法无玩家内部写回），
     *     若原网络满或断开，则余量交给在线玩家背包（{@link ItemHandlerHelper#giveItemToPlayer}）；
     *     玩家离线时优先掉落在已加载的机器坐标，无法掉落时由 {@link CraftItemRecovery} 暂存。</li>
     * </ul>
     */
    public static void returnPhysicalItemSafely(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ServerLevel dropLevel,
            @Nullable BlockPos dropPos,
            @Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        if (FluidTokenItem.isToken(stack)) {
            returnPhysicalFluidTokenSafely(player, server, ownerPlayerId, endpoint, stack);
            return;
        }

        ServerPlayer online = resolveOnlinePlayer(player, server, ownerPlayerId);
        ItemStack leftover = stack.copy();

        if (endpoint != null) {
            StorageOperationResult result = online != null
                    ? CraftStorageEndpoint.insertInternal(endpoint, online, leftover, false)
                    : CraftStorageEndpoint.insertInternal(endpoint, leftover, false);
            leftover = result != null
                    ? result.remainder().orElse(ItemStack.EMPTY)
                    : leftover;
        }
        if (leftover.isEmpty()) return;

        if (online != null) {
            ItemHandlerHelper.giveItemToPlayer(online, leftover);
            return;
        }

        if (dropLevel != null && dropPos != null && CreateKineticSupport.isPosLoaded(dropLevel, dropPos)) {
            RsiCore.LOGGER.warn(
                    "{} 玩家离线且原存储无法接收，物理物品已安全掉落至 {} @ {}：{}x{}",
                    LOG_TAG, dropPos, dropLevel.dimension().location(),
                    leftover.getCount(), leftover.getItem());
            Containers.dropItemStack(
                    dropLevel,
                    dropPos.getX() + 0.5D,
                    dropPos.getY() + 0.5D,
                    dropPos.getZ() + 0.5D,
                    leftover);
            return;
        }

        // 离线且机器所在区块已卸载时，按归属玩家暂存，登录后由统一退款流程领取。
        if (server != null && ownerPlayerId != null) {
            CraftItemRecovery.get(server).retain(ownerPlayerId, leftover);
            return;
        }
        RsiCore.LOGGER.error(
                "{} 无法投递已取出物理物品（玩家离线、原存储不可用且目标坐标未加载）：owner={} item={}x{}",
                LOG_TAG, ownerPlayerId, leftover.getCount(), leftover.getItem());
    }

    /** 批量安全归还已取出的物理物品/流体凭据集合。 */
    public static void returnPhysicalItemsSafely(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ServerLevel dropLevel,
            @Nullable BlockPos dropPos,
            @Nullable Collection<ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) return;
        for (ItemStack stack : stacks) {
            returnPhysicalItemSafely(player, server, ownerPlayerId, endpoint, dropLevel, dropPos, stack);
        }
    }

    /**
     * 安全归还一份实际抽出的流体：转换为内部流体凭据后委托 {@link #returnPhysicalFluidTokenSafely}。
     */
    public static void returnPhysicalFluidSafely(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable FluidStack fluid) {
        if (fluid == null || fluid.isEmpty()) return;
        ItemStack token = CreateFluidIngredients.tokenFromFluid(fluid);
        if (token.isEmpty()) {
            RsiCore.LOGGER.error(
                    "{} 无法构造流体恢复凭据，放弃裸投递：owner={} fluid={}x{}mB",
                    LOG_TAG, ownerPlayerId, fluid.getFluid(), fluid.getAmount());
            return;
        }
        returnPhysicalFluidTokenSafely(player, server, ownerPlayerId, endpoint, token);
    }

    /**
     * 安全归还一个流体凭据（{@link FluidTokenItem}）：
     * <ol>
     *     <li>若存在在线玩家与原 {@code endpoint}，先尝试 {@link TaskFluidAccess#refundNetwork} 写回原流体存储；</li>
     *     <li>若无在线玩家但原 {@code endpoint} 仍可用，再尝试无玩家 {@link CraftStorageEndpoint#insertInternal(CraftStorageEndpoint, ItemStack, boolean)}；</li>
     *     <li>仍有余量时，强制交由 {@link CraftFluidRecovery#retainToEndpoint} 走在线退款凭据或离线持久化恢复，
     *     绝不向玩家背包或世界掉落裸 {@link FluidTokenItem}。</li>
     * </ol>
     */
    public static void returnPhysicalFluidTokenSafely(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ItemStack token) {
        if (token == null || token.isEmpty() || !FluidTokenItem.isToken(token)) return;

        ServerPlayer online = resolveOnlinePlayer(player, server, ownerPlayerId);
        MinecraftServer effectiveServer = server != null
                ? server
                : (online != null ? online.getServer()
                        : (player != null ? player.getServer() : null));
        UUID effectiveOwner = ownerPlayerId != null
                ? ownerPlayerId
                : (online != null ? online.getUUID()
                        : (player != null ? player.getUUID() : null));

        ItemStack leftover = token.copy();
        if (endpoint != null) {
            StorageOperationResult result = online != null
                    ? TaskFluidAccess.refundNetwork(endpoint, online, leftover)
                    : CraftStorageEndpoint.insertInternal(endpoint, leftover, false);
            leftover = result != null
                    ? result.remainder().orElse(ItemStack.EMPTY)
                    : leftover;
        }
        if (leftover.isEmpty()) return;

        if (online != null) {
            CraftFluidRecovery.retainToEndpoint(online, leftover, endpoint);
            return;
        }
        if (effectiveServer != null && effectiveOwner != null) {
            CraftFluidRecovery.retainToEndpoint(effectiveServer, effectiveOwner, null, leftover, endpoint);
            return;
        }
        RsiCore.LOGGER.error(
                "{} 无法暂存流体恢复凭据（缺少服务端或归属玩家 UUID），已阻止裸凭据泄漏：amount={}mB",
                LOG_TAG, leftover.getCount());
    }
}
