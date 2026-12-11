package com.huanghuang.rsintegration.network.transfer;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import java.util.Optional;
import net.minecraftforge.network.NetworkDirection;

public final class ContainerTransferNetworkHandler {

    private static boolean registered;

    private ContainerTransferNetworkHandler() {}

    public static void send(StoreAllPacket packet) {
        NetworkHandler.CHANNEL.sendToServer(packet);
    }

    public static void register() {
        if (registered) return;
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.STORE_ALL, StoreAllPacket.class,
                StoreAllPacket::encode, StoreAllPacket::decode, StoreAllPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        registered = true;
    }
}
