package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStatusSyncPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import net.minecraft.Util;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import javax.annotation.Nullable;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** 客户端向服务端补取本人任务状态；无任务 ID 时请求所有进行中的任务。 */
public final class CraftStatusRequestPacket {

    @Nullable
    private final UUID craftId;

    private static final PlayerRateLimiter STATUS_COOLDOWN = new PlayerRateLimiter();
    private static final long STATUS_COOLDOWN_MS = 500;

    public CraftStatusRequestPacket() {
        this(null);
    }

    public CraftStatusRequestPacket(@Nullable UUID craftId) {
        this.craftId = craftId;
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeBoolean(craftId != null);
        if (craftId != null) buf.writeUUID(craftId);
    }

    public static CraftStatusRequestPacket decode(FriendlyByteBuf buf) {
        return new CraftStatusRequestPacket(buf.readBoolean() ? buf.readUUID() : null);
    }

    public static void handle(CraftStatusRequestPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) return;
            if (!tryAcceptRequest(player.getUUID(), Util.getMillis())) return;

            AsyncCraftManager manager = AsyncCraftManager.getInstance();
            if (packet.craftId != null) {
                AsyncCraftChain chain = manager.getCraft(packet.craftId);
                if (chain == null || !chain.belongsTo(player.getUUID())) {
                    if (chain != null) {
                        RsiCore.LOGGER.warn("[RSI-Status] Player {} requested craft {} owned by {}",
                                player.getGameProfile().getName(), packet.craftId, chain.getPlayerId());
                    } else {
                        sendSync(player, CraftStatusSyncPacket.notFound(packet.craftId));
                    }
                    return;
                }
                sendStatus(player, chain);
                return;
            }
            List<AsyncCraftChain> active = manager.activeCraftsFor(player.getUUID());
            for (AsyncCraftChain chain : active) sendStatus(player, chain);
            sendSync(player, CraftStatusSyncPacket.full(
                    active.stream().map(AsyncCraftChain::getCraftId).toList()));
        });
        ctx.setPacketHandled(true);
    }

    private static void sendSync(ServerPlayer player, CraftStatusSyncPacket packet) {
        NetworkHandler.CHANNEL.sendTo(packet,
                player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    public static void sendStatus(ServerPlayer player, AsyncCraftChain chain) {
        NetworkHandler.CHANNEL.sendTo(
                new CraftStartedPacket(chain.getCraftId(), chain.stepsCount(),
                        chain.isGraphExecution(), chain.displayTarget(), chain.outputProgress(),
                        chain.confirmedPreviewRequestId(), chain.monitorStorageReference()),
                player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        NetworkHandler.CHANNEL.sendTo(
                new CraftProgressPacket(chain.nextSentStatusSnapshot()),
                player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    @Nullable
    public UUID craftId() {
        return craftId;
    }

    public boolean requestsAll() {
        return craftId == null;
    }

    // 请求和登出均在服务端线程处理，拒绝的请求不能刷新冷却时间。
    public static boolean tryAcceptRequest(UUID playerId, long now) {
        return !STATUS_COOLDOWN.isRateLimited(playerId, now, STATUS_COOLDOWN_MS);
    }

    public static void onPlayerLogout(UUID playerId) {
        STATUS_COOLDOWN.remove(playerId);
        MonitorOpenPacket.onPlayerLogout(playerId);
    }

    public static void clearServerState() {
        STATUS_COOLDOWN.clear();
        MonitorOpenPacket.clearServerState();
    }
}
