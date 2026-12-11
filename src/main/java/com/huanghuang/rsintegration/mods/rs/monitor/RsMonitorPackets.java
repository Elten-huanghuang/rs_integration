package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/** 仅在 Refined Storage 已加载时注册的监控网络包。 */
public final class RsMonitorPackets {
    private static boolean registered;

    private RsMonitorPackets() {}

    public static void register(SimpleChannel ch) {
        if (registered) return;
        ch.registerMessage(NetworkPacketIds.RS_NETWORK_MONITOR_SELECT, RsNetworkMonitorSelectPacket.class,
                RsNetworkMonitorSelectPacket::encode, RsNetworkMonitorSelectPacket::decode,
                RsNetworkMonitorSelectPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.RS_OPEN_CRAFTING_MONITOR, RsOpenCraftingMonitorPacket.class,
                RsOpenCraftingMonitorPacket::encode, RsOpenCraftingMonitorPacket::decode,
                RsOpenCraftingMonitorPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.RS_RETURN_TO_CRAFTING_TERMINAL, RsReturnToCraftingTerminalPacket.class,
                RsReturnToCraftingTerminalPacket::encode, RsReturnToCraftingTerminalPacket::decode,
                RsReturnToCraftingTerminalPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.RS_MONITOR_MATERIALS, RsMonitorMaterialsPacket.class,
                RsMonitorMaterialsPacket::encode, RsMonitorMaterialsPacket::decode,
                RsMonitorMaterialsPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.RS_MONITOR_SCOPE, RsMonitorScopePacket.class,
                RsMonitorScopePacket::encode, RsMonitorScopePacket::decode, RsMonitorScopePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.RS_MONITOR_CANCEL, RsMonitorCancelPacket.class,
                RsMonitorCancelPacket::encode, RsMonitorCancelPacket::decode, RsMonitorCancelPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        registered = true;
    }
}
