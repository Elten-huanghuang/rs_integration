package com.huanghuang.rsintegration.feature.villager.client;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class VillagerRestockClientPacketHandler {
    private VillagerRestockClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                VillagerRestockResultPacket.class, VillagerRestockClientPacketHandler::handle);
    }

    public static void handle(VillagerRestockResultPacket packet) {        VillagerRestockClient.accept(packet);
    }
}
