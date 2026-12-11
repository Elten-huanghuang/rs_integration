package com.huanghuang.rsintegration.network.sync.client;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryPacket;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Dist-isolated bridge for the JEI inventory packet. */
@OnlyIn(Dist.CLIENT)
public final class JeiNetworkInventoryClientPacketHandler {
    private JeiNetworkInventoryClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(JeiNetworkInventoryPacket.class, JeiNetworkInventoryClientPacketHandler::accept);
    }

    public static void accept(JeiNetworkInventoryPacket packet) {
        JeiNetworkItemCache.INSTANCE.accept(packet);
    }
}
