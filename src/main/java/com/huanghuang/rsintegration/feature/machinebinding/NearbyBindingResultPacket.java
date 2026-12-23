package com.huanghuang.rsintegration.feature.machinebinding;

import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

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

    public static void handle(NearbyBindingResultPacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }

    public static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.NEARBY_BINDING_RESULT,
                NearbyBindingResultPacket.class, NearbyBindingResultPacket::encode,
                NearbyBindingResultPacket::decode, NearbyBindingResultPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
}
