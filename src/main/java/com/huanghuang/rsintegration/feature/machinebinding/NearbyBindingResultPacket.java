package com.huanghuang.rsintegration.feature.machinebinding;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkDirection;

import java.util.Optional;
import java.util.UUID;

/** 每批扫描只占一条聊天消息，后续交互更新同一条消息。 */
public record NearbyBindingResultPacket(UUID batchId, Component message, boolean initial) {
    public static void encode(NearbyBindingResultPacket packet, FriendlyByteBuf buffer) {
        buffer.writeUUID(packet.batchId);
        buffer.writeComponent(packet.message);
        buffer.writeBoolean(packet.initial);
    }

    public static NearbyBindingResultPacket decode(FriendlyByteBuf buffer) {
        return new NearbyBindingResultPacket(buffer.readUUID(), buffer.readComponent(), buffer.readBoolean());
    }

    public static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.NEARBY_BINDING_RESULT,
                NearbyBindingResultPacket.class, NearbyBindingResultPacket::encode,
                NearbyBindingResultPacket::decode, PacketRegistrar::handleS2C,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
}
