package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFragmentPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class RSSidePanelClientPacketHandler {
    private RSSidePanelClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(RSSidePanelFragmentPacket.class, packet -> {
            if (RSSidePanelFeatureFlag.isEnabled() && Minecraft.getInstance().player != null)
                SyncHandler.onFragmentReceived(packet);
        });
        ClientPacketBridge.bind(
                RSSidePanelSyncPacket.class, RSSidePanelClientPacketHandler::onSync);
        ClientPacketBridge.bind(
                RSSidePanelDeltaPacket.class, RSSidePanelClientPacketHandler::onDelta);
        ClientPacketBridge.bind(
                RSSidePanelOperationResultPacket.class, RSSidePanelClientPacketHandler::onOperationResult);
    }

    public static void onSync(RSSidePanelSyncPacket packet) {
        // 禁用时仍须消费关闭确认和撤权通知，否则重新启用后会一直等待旧会话。
        if (packet.networkAvailable && !RSSidePanelFeatureFlag.isEnabled()) return;
        if (Minecraft.getInstance().player == null) return;
        RSSidePanelClient.onSyncReceived(packet);
    }

    public static void onDelta(RSSidePanelDeltaPacket packet) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        if (Minecraft.getInstance().player == null) return;
        for (RSSidePanelDeltaPacket.Entry entry : packet.entries) {
            RSSidePanelClient.onDeltaReceived(entry);
        }
    }

    public static void onOperationResult(RSSidePanelOperationResultPacket packet) {
        if (RSSidePanelFeatureFlag.isEnabled()) RSSidePanelClient.onOperationResult(packet);
    }
}
