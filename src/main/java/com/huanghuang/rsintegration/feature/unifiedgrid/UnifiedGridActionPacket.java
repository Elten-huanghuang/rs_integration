package com.huanghuang.rsintegration.feature.unifiedgrid;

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

/** 请求只带会话身份和动作；资源及当前库存由服务端解析。 */
public record UnifiedGridActionPacket(int containerId, UUID session, GridResourceKind kind, int epoch,
                                      int serial, Action action, int flags) {
    public enum Action {
        EXTRACT, SCROLL, INSERT_ITEM, INSERT_FLUID, RESYNC, FILL_FLUID,
        /** 把容器里的魔法资源充入库存；serial 为 0。 */
        INSERT_MAGIC,
        /** 从库存吸取魔法资源填进容器；serial 必须命中对应资源条目。 */
        FILL_MAGIC,
        BULK_EXTRACT_ITEM
    }

    public static void encode(UnifiedGridActionPacket packet, FriendlyByteBuf buf) {
        buf.writeVarInt(packet.containerId);
        buf.writeUUID(packet.session);
        buf.writeByte(packet.kind.id());
        buf.writeVarInt(packet.epoch);
        buf.writeVarInt(packet.serial);
        buf.writeEnum(packet.action);
        buf.writeByte(packet.flags);
    }

    public static UnifiedGridActionPacket decode(FriendlyByteBuf buf) {
        return new UnifiedGridActionPacket(buf.readVarInt(), buf.readUUID(), GridResourceKind.fromId(buf.readUnsignedByte()),
                buf.readVarInt(), buf.readVarInt(), buf.readEnum(Action.class), buf.readUnsignedByte());
    }

    private static volatile java.util.function.BiConsumer<ServerPlayer, UnifiedGridActionPacket> serverHandler = (p, pkt) -> {};

    public static void registerServerHandler(java.util.function.BiConsumer<ServerPlayer, UnifiedGridActionPacket> handler) {
        if (handler != null) serverHandler = handler;
    }

    public static void handle(UnifiedGridActionPacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player != null) serverHandler.accept(player, packet);
        });
        context.setPacketHandled(true);
    }

    public static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.UNIFIED_GRID_ACTION, UnifiedGridActionPacket.class,
                UnifiedGridActionPacket::encode, UnifiedGridActionPacket::decode, UnifiedGridActionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }
}
