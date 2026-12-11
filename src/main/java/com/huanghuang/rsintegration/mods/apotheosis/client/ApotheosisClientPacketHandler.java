package com.huanghuang.rsintegration.mods.apotheosis.client;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerStatePacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryImportResultPacket;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApotheosisLibraryScanResponsePacket;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class ApotheosisClientPacketHandler {
    private ApotheosisClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                ApotheosisLibraryImportResultPacket.class, ApotheosisClientPacketHandler::onImportResult);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                ApotheosisLibraryScanResponsePacket.class, ApotheosisClientPacketHandler::onScanResponse);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                ApothSpawnerStatePacket.class, ApotheosisClientPacketHandler::onSpawnerState);
    }

    public static void onImportResult(ApotheosisLibraryImportResultPacket packet) {        ApotheosisLibraryClientEvents.acceptImportResult(packet);
    }

    public static void onScanResponse(ApotheosisLibraryScanResponsePacket packet) {        ApotheosisLibraryClientEvents.acceptScan(packet);
    }

    public static void onSpawnerState(ApothSpawnerStatePacket packet) {        ApothSpawnerUpgradeScreen.accept(packet);
    }
}
