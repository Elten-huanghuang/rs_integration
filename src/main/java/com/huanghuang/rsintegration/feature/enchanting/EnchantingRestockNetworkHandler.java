package com.huanghuang.rsintegration.feature.enchanting;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

public final class EnchantingRestockNetworkHandler {
    private static boolean registered;
    private EnchantingRestockNetworkHandler() {}

    public static void register() {
        if (registered) return;
        registered = true;
        PacketRegistrar.registerC2S(NetworkPacketIds.ENCHANTING_RESTOCK_REQUEST,
                EnchantingRestockRequestPacket.class, EnchantingRestockRequestPacket::encode,
                EnchantingRestockRequestPacket::decode, (player, pkt) -> EnchantingRestockRequestPacket.runFor(player));
        PacketRegistrar.registerS2C(NetworkPacketIds.ENCHANTING_RESTOCK_RESULT,
                EnchantingRestockResultPacket.class, EnchantingRestockResultPacket::encode,
                EnchantingRestockResultPacket::decode);
    }
}
