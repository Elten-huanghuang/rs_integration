package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;

import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class RSSidePanelClientPacketHandler {
    private RSSidePanelClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                RSSidePanelSyncPacket.class, RSSidePanelClientPacketHandler::onSync);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                RSSidePanelDeltaPacket.class, RSSidePanelClientPacketHandler::onDelta);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                RSSidePanelOperationResultPacket.class, RSSidePanelClientPacketHandler::onOperationResult);
    }

    public static void onSync(RSSidePanelSyncPacket packet) {        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        if (Minecraft.getInstance().player == null) return;
        RSSidePanelClient.onSyncReceived(packet);
    }

    public static void onDelta(RSSidePanelDeltaPacket packet) {        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        if (Minecraft.getInstance().player == null) return;
        for (RSSidePanelDeltaPacket.Entry entry : packet.entries) {
            RSSidePanelClient.onDeltaReceived(
                    entry.stackId, entry.stack, entry.timestamp, entry.craftable);
        }
    }

    public static void onOperationResult(RSSidePanelOperationResultPacket packet) {        WorldPickClient.onOperationResult(
                packet.operationId(), packet.errorCode() == RSSidePanelOperationResultPacket.ErrorCode.ITEM_NOT_FOUND);
        if (RSSidePanelFeatureFlag.isEnabled()) RSSidePanelClient.onOperationResult(packet);
    }
}
