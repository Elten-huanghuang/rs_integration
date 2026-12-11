package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 玩家请求取消正在执行的自动合成任务（服务端校验归属、幂等与冷却）。 */
public final class CraftCancelPacket {

    private final UUID craftId;

    public CraftCancelPacket(UUID craftId) {
        this.craftId = craftId;
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeUUID(craftId);
    }

    public static CraftCancelPacket decode(FriendlyByteBuf buf) {
        return new CraftCancelPacket(buf.readUUID());
    }

    private static final PlayerRateLimiter CANCEL_COOLDOWN = new PlayerRateLimiter();
    private static final long CANCEL_COOLDOWN_MS = 500;

    public static void handle(CraftCancelPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (CANCEL_COOLDOWN.isRateLimited(player.getUUID(), CANCEL_COOLDOWN_MS)) return;
            AsyncCraftManager mgr = AsyncCraftManager.getInstance();
            AsyncCraftChain chain = mgr.getCraft(packet.craftId);
            if (chain == null) {
                CraftChatNotifier.sendWarn(player, "rsi.async.no_chain");
                return;
            }
            if (!chain.belongsTo(player.getUUID())) {
                RsiCore.LOGGER.warn("[RSI-Cancel] Player {} tried to cancel craft {} owned by {}",
                        player.getGameProfile().getName(), packet.craftId, chain.getPlayerId());
                return;
            }
            if (chain.isDone()) return;
            chain.cancel("Player cancelled the craft",
                    Component.translatable("rsi.async.abort.player_cancelled"));
        });
        ctx.get().setPacketHandled(true);
    }

    public UUID craftId() { return craftId; }

    public static void onPlayerLogout(UUID playerId) {
        CANCEL_COOLDOWN.remove(playerId);
    }

    public static void clearServerState() {
        CANCEL_COOLDOWN.clear();
    }
}
