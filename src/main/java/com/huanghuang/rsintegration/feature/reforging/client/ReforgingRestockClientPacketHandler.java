package com.huanghuang.rsintegration.feature.reforging.client;
import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockResultPacket;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class ReforgingRestockClientPacketHandler {
    private ReforgingRestockClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                ReforgingRestockResultPacket.class, ReforgingRestockClientPacketHandler::handle);
    }

    public static void handle(ReforgingRestockResultPacket packet) {        ReforgingRestockClient.accept(packet);
    }
}
