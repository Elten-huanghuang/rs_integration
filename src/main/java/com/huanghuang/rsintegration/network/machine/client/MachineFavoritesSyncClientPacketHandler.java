package com.huanghuang.rsintegration.network.machine.client;
import com.huanghuang.rsintegration.network.machine.MachineFavoritesSyncPacket;

import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.MachineHub;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

@OnlyIn(Dist.CLIENT)
public final class MachineFavoritesSyncClientPacketHandler {
    private MachineFavoritesSyncClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(
                MachineFavoritesSyncPacket.class, MachineFavoritesSyncClientPacketHandler::handle);
    }

    public static void handle(MachineFavoritesSyncPacket packet) {        MachinePreferenceClient.update(packet.favorites(), packet.blocked());
        MachineHub.refreshMachines();
    }
}
