package com.huanghuang.rsintegration.feature.enchanting.client;
import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockResultPacket;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class EnchantingRestockClientPacketHandler {
    private EnchantingRestockClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                EnchantingRestockResultPacket.class, EnchantingRestockClientPacketHandler::handle);
    }

    public static void handle(EnchantingRestockResultPacket packet) {        EnchantingRestockClient.accept(packet);
    }
}
