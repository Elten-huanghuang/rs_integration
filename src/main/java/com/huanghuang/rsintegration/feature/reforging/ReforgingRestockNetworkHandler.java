package com.huanghuang.rsintegration.feature.reforging;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

public final class ReforgingRestockNetworkHandler {
    private static boolean registered;
    private ReforgingRestockNetworkHandler() {}

    public static void register() {
        if (registered) return;
        registered = true;
        PacketRegistrar.registerC2S(NetworkPacketIds.REFORGING_RESTOCK_REQUEST,
                ReforgingRestockRequestPacket.class, ReforgingRestockRequestPacket::encode,
                ReforgingRestockRequestPacket::decode, (player, pkt) -> ReforgingRestockRequestPacket.runFor(player));
        PacketRegistrar.registerS2C(NetworkPacketIds.REFORGING_RESTOCK_RESULT,
                ReforgingRestockResultPacket.class, ReforgingRestockResultPacket::encode,
                ReforgingRestockResultPacket::decode);
    }
}
