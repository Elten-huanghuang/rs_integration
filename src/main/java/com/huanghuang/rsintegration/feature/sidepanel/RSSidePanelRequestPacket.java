package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

public final class RSSidePanelRequestPacket {
    final boolean forceFullSync;
    final boolean isClosing;
    final long cachedGeneration;

    RSSidePanelRequestPacket() {
        this(false, false);
    }

    RSSidePanelRequestPacket(boolean forceFullSync, boolean isClosing) {
        this(forceFullSync, isClosing, 0);
    }

    RSSidePanelRequestPacket(boolean forceFullSync, boolean isClosing, long cachedGeneration) {
        if (cachedGeneration < 0 || cachedGeneration > 0 && (isClosing || forceFullSync))
            throw new IllegalArgumentException("无效的侧栏恢复请求");
        this.cachedGeneration = cachedGeneration;
        this.forceFullSync = forceFullSync;
        this.isClosing = isClosing;
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeBoolean(forceFullSync);
        buf.writeBoolean(isClosing);
        buf.writeVarLong(cachedGeneration);
    }

    static RSSidePanelRequestPacket decode(FriendlyByteBuf buf) {
        boolean forceFullSync = buf.readBoolean();
        boolean isClosing = buf.readBoolean();
        return new RSSidePanelRequestPacket(forceFullSync, isClosing, buf.readVarLong());
    }

    public static void sendResume(long generation) {
        if (RSSidePanelFeatureFlag.isEnabled())
            NetworkHandler.CHANNEL.sendToServer(new RSSidePanelRequestPacket(false, false, generation));
    }

    public static void sendRequestSync() {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        NetworkHandler.CHANNEL.sendToServer(
                new RSSidePanelRequestPacket(true, false));
    }

    public static void sendCloseRequest() {
        NetworkHandler.CHANNEL.sendToServer(
                new RSSidePanelRequestPacket(false, true));
    }

    public static void sendHeartbeat() {
        if (RSSidePanelFeatureFlag.isEnabled())
            NetworkHandler.CHANNEL.sendToServer(new RSSidePanelRequestPacket(false, false));
    }

    static void handle(RSSidePanelRequestPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player == null || player instanceof FakePlayer) {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> {
            if (packet.isClosing) {
                // 关闭界面不能使最后一次校验通过的 RS 网络失效；面板隐藏后合成仍可继续，
                // 安装了 BD 也不能改变这一点。
                RSSidePanelNetworkHandler.closeSession(player);
                return;
            }
            if (SidePanelRequestRateLimiter.isRateLimited(player.getUUID())) {
                if ((packet.forceFullSync || packet.cachedGeneration > 0) && !RSSidePanelNetworkHandler.hasListener(player.getUUID()))
                    RSSidePanelNetworkHandler.deferOpen(player, packet.cachedGeneration);
                return;
            }
            if (!RSSidePanelFeatureFlag.isEnabled()) {
                RSSidePanelNetworkHandler.disabled(player);
                return;
            }
            RSSidePanelNetworkHandler.startRefresh(player, packet.forceFullSync, packet.cachedGeneration);
        });
        context.setPacketHandled(true);
    }

}
