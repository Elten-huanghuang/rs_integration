package com.huanghuang.rsintegration.mods.rs;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** 普通网格按物品缓存 UUID 取出，所有网格按玩家槽位确定存入区域。 */
public record RSBulkTransferPacket(int containerId, UUID itemId, int slotId) {
    public static RSBulkTransferPacket extract(int containerId, UUID itemId) {
        return new RSBulkTransferPacket(containerId, itemId, -1);
    }

    public static RSBulkTransferPacket deposit(int containerId, int slotId) {
        return new RSBulkTransferPacket(containerId, null, slotId);
    }

    static void encode(RSBulkTransferPacket packet, FriendlyByteBuf buf) {
        buf.writeVarInt(packet.containerId);
        buf.writeBoolean(packet.itemId != null);
        if (packet.itemId != null) buf.writeUUID(packet.itemId);
        else buf.writeVarInt(packet.slotId);
    }

    static RSBulkTransferPacket decode(FriendlyByteBuf buf) {
        int containerId = buf.readVarInt();
        return buf.readBoolean() ? extract(containerId, buf.readUUID()) : deposit(containerId, buf.readVarInt());
    }

    static void handle(RSBulkTransferPacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> packet.handle(context.getSender()));
        context.setPacketHandled(true);
    }

    void handle(ServerPlayer player) {
        if (player == null || !(player.containerMenu instanceof GridContainerMenu menu)
                || menu.containerId != containerId) return;
        if (itemId != null) RSBulkTransfer.extract(player, menu, itemId);
        else RSBulkTransfer.deposit(player, menu, slotId);
    }

    public static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.RS_BULK_TRANSFER, RSBulkTransferPacket.class,
                RSBulkTransferPacket::encode, RSBulkTransferPacket::decode, RSBulkTransferPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }
}
