package com.huanghuang.rsintegration.feature.autoeat.client;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatSyncPacket;
import com.huanghuang.rsintegration.feature.autoeat.network.BlacklistSyncPacket;

import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class AutoEatClientPacketHandler {
    private AutoEatClientPacketHandler() {}

    public static void register() {
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                AutoEatSyncPacket.class, AutoEatClientPacketHandler::onSync);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                BlacklistSyncPacket.class, AutoEatClientPacketHandler::onBlacklistSync);
    }

    public static void onSync(AutoEatSyncPacket packet) {        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(packet.message, true);
    }

    public static void onBlacklistSync(BlacklistSyncPacket packet) {        ClientState.blacklistedItems.clear();
        ClientState.blacklistedItems.addAll(packet.blacklist);
        ClientState.blacklistedEffects.clear();
        ClientState.blacklistedEffects.addAll(packet.effectBlacklist);
        ClientState.applyPreferences(packet.mode, packet.selectedItems);
    }
}
