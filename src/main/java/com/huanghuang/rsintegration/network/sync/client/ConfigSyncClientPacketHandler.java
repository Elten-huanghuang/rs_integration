package com.huanghuang.rsintegration.network.sync.client;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.ConfigSyncPacket;

import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.client.storage.UnifiedDiskClientVisibility;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class ConfigSyncClientPacketHandler {
    private ConfigSyncClientPacketHandler() {}

    public static void register() {
        ClientPacketBridge.bind(ConfigSyncPacket.class, ConfigSyncClientPacketHandler::handle);
    }

    public static void handle(ConfigSyncPacket packet) {        ClientSyncedConfig.apply(packet);
        UnifiedDiskClientVisibility.fromServer(packet.enableUnifiedDisk);
    }
}
