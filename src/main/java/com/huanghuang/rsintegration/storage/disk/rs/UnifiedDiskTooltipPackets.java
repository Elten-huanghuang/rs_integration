package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkDirection;

import java.util.Optional;
import java.util.UUID;

/** 只同步两类库存的摘要；不读取全部 Stack，也不改变物理盘 NBT。 */
public final class UnifiedDiskTooltipPackets {
    private UnifiedDiskTooltipPackets() {}

    public static boolean matches(ItemStack stack, UUID world, UUID disk) {
        return UnifiedDiskItem.matches(stack, world, disk);
    }

    public static boolean visible(Player player, UUID world, UUID disk) {
        return UnifiedDiskItem.visible(player, world, disk);
    }

    public static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.UNIFIED_DISK_TOOLTIP_REQUEST, UnifiedDiskTooltipRequestPacket.class,
                UnifiedDiskTooltipRequestPacket::encode, UnifiedDiskTooltipRequestPacket::decode, UnifiedDiskTooltipRequestPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.UNIFIED_DISK_TOOLTIP_RESPONSE, UnifiedDiskTooltipResponsePacket.class,
                UnifiedDiskTooltipResponsePacket::encode, UnifiedDiskTooltipResponsePacket::decode, PacketRegistrar::handleS2C, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
}
