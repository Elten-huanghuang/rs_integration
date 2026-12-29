package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.network.gui.PlaceboRemoteMenuSnapshotPacket;
import com.huanghuang.rsintegration.network.gui.ReturnToRSPacket;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraftforge.network.NetworkDirection;

public final class RSSidePanelModule {
    private static boolean packetsRegistered;

    private RSSidePanelModule() {}

    public static boolean isEnabled() {
        return RSSidePanelFeatureFlag.isEnabled();
    }

    public static void initCommon() {
        if (!packetsRegistered) {
            packetsRegistered = true;
            PacketRegistrar.registerS2C(NetworkPacketIds.SIDE_PANEL_ITEM_FRAGMENT, RSSidePanelFragmentPacket.class,
                    RSSidePanelFragmentPacket::encode, RSSidePanelFragmentPacket::decode);
            PacketRegistrar.register(NetworkPacketIds.SIDE_PANEL_REQUEST, RSSidePanelRequestPacket.class,
                    RSSidePanelRequestPacket::encode, RSSidePanelRequestPacket::decode,
                    RSSidePanelRequestPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.registerS2C(NetworkPacketIds.SIDE_PANEL_SYNC, RSSidePanelSyncPacket.class,
                    RSSidePanelSyncPacket::encode, RSSidePanelSyncPacket::decode);
            PacketRegistrar.register(NetworkPacketIds.SIDE_PANEL_CLICK, RSSidePanelClickPacket.class,
                    RSSidePanelClickPacket::encode, RSSidePanelClickPacket::decode,
                    RSSidePanelClickPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.registerS2C(NetworkPacketIds.SIDE_PANEL_DELTA, RSSidePanelDeltaPacket.class,
                    RSSidePanelDeltaPacket::encode, RSSidePanelDeltaPacket::decode);
            PacketRegistrar.register(NetworkPacketIds.INVENTORY_TRANSFER, RSInventoryTransferPacket.class,
                    RSInventoryTransferPacket::encode, RSInventoryTransferPacket::decode,
                    RSInventoryTransferPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.register(NetworkPacketIds.RETURN_TO_RS, ReturnToRSPacket.class,
                    ReturnToRSPacket::encode, ReturnToRSPacket::decode,
                    ReturnToRSPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.registerS2C(NetworkPacketIds.SIDE_PANEL_OPERATION_RESULT, RSSidePanelOperationResultPacket.class,
                    RSSidePanelOperationResultPacket::encode, RSSidePanelOperationResultPacket::decode);
            PacketRegistrar.register(NetworkPacketIds.PLACEBO_REMOTE_MENU_SNAPSHOT, PlaceboRemoteMenuSnapshotPacket.class,
                    PlaceboRemoteMenuSnapshotPacket::encode, PlaceboRemoteMenuSnapshotPacket::decode,
                    PlaceboRemoteMenuSnapshotPacket::handle, NetworkDirection.PLAY_TO_CLIENT);
        }
        RSSidePanelNetworkHandler.registerEvents();
    }
}
