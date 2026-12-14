package com.huanghuang.rsintegration.feature.sidepanel;


public final class RSSidePanelModule {
    private static boolean packetsRegistered;

    private RSSidePanelModule() {}

    public static boolean isEnabled() {
        return RSSidePanelFeatureFlag.isEnabled();
    }

    public static void initCommon() {
        if (!packetsRegistered) {
            packetsRegistered = true;
            var ch = com.huanghuang.rsintegration.network.packet.NetworkHandler.CHANNEL;
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.SIDE_PANEL_REQUEST,
                    RSSidePanelRequestPacket.class, RSSidePanelRequestPacket::encode, RSSidePanelRequestPacket::decode,
                    RSSidePanelRequestPacket::handle, java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.SIDE_PANEL_SYNC,
                    RSSidePanelSyncPacket.class, RSSidePanelSyncPacket::encode, RSSidePanelSyncPacket::decode,
                    RSSidePanelSyncPacket::handle, java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.SIDE_PANEL_CLICK,
                    RSSidePanelClickPacket.class, RSSidePanelClickPacket::encode, RSSidePanelClickPacket::decode,
                    RSSidePanelClickPacket::handle, java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.SIDE_PANEL_DELTA,
                    RSSidePanelDeltaPacket.class, RSSidePanelDeltaPacket::encode, RSSidePanelDeltaPacket::decode,
                    RSSidePanelDeltaPacket::handle, java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.INVENTORY_TRANSFER,
                    RSInventoryTransferPacket.class,
                    RSInventoryTransferPacket::encode,
                    RSInventoryTransferPacket::decode,
                    RSInventoryTransferPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.RETURN_TO_RS,
                    com.huanghuang.rsintegration.network.gui.ReturnToRSPacket.class,
                    com.huanghuang.rsintegration.network.gui.ReturnToRSPacket::encode,
                    com.huanghuang.rsintegration.network.gui.ReturnToRSPacket::decode,
                    com.huanghuang.rsintegration.network.gui.ReturnToRSPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.SIDE_PANEL_OPERATION_RESULT,
                    RSSidePanelOperationResultPacket.class, RSSidePanelOperationResultPacket::encode,
                    RSSidePanelOperationResultPacket::decode, RSSidePanelOperationResultPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.PLACEBO_REMOTE_MENU_SNAPSHOT,
                    com.huanghuang.rsintegration.network.gui.PlaceboRemoteMenuSnapshotPacket.class,
                    com.huanghuang.rsintegration.network.gui.PlaceboRemoteMenuSnapshotPacket::encode,
                    com.huanghuang.rsintegration.network.gui.PlaceboRemoteMenuSnapshotPacket::decode,
                    com.huanghuang.rsintegration.network.gui.PlaceboRemoteMenuSnapshotPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT));
            RSSidePanelNetworkHandler.registerRefreshHooks(
                    RSSidePanelRequestPacket::advanceRefreshTasks,
                    RSSidePanelRequestPacket::refreshOnServerThread,
                    RSSidePanelRequestPacket::cancelRefresh,
                    RSSidePanelRequestPacket::cancelAllRefreshTasks,
                    RSSidePanelRequestPacket::hasRefresh);
            RSSidePanelNetworkHandler.registerDragHooks(
                    RSSidePanelClickPacket::advanceDragJobs,
                    RSSidePanelClickPacket::onPlayerLogout,
                    RSSidePanelClickPacket::cancelAllDragJobs);
        }
        RSSidePanelNetworkHandler.registerEvents();
    }
}
