package com.huanghuang.rsintegration.feature.villager;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

public final class VillagerRestockNetworkHandler {
    private static boolean registered;
    private VillagerRestockNetworkHandler() {}

    public static void register() {
        if (registered) return;
        registered = true;
        PacketRegistrar.registerC2S(NetworkPacketIds.VILLAGER_RESTOCK_REQUEST,
                VillagerRestockRequestPacket.class, VillagerRestockRequestPacket::encode,
                VillagerRestockRequestPacket::decode, (player, pkt) -> VillagerRestockRequestPacket.runFor(player, pkt.offerIndex()));
        PacketRegistrar.registerS2C(NetworkPacketIds.VILLAGER_RESTOCK_RESULT,
                VillagerRestockResultPacket.class, VillagerRestockResultPacket::encode,
                VillagerRestockResultPacket::decode);
    }
}
