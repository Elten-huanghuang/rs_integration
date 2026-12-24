package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskSummary;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

/** 摘要通过客户端专用分发器进入缓存，不在服务器注册阶段链接屏幕类型。 */
public record UnifiedDiskTooltipResponsePacket(UUID world, UUID disk, UnifiedDiskSummary summary, UnifiedDiskFailure failure) {
    public static void encode(UnifiedDiskTooltipResponsePacket packet, FriendlyByteBuf buf) {
        buf.writeUUID(packet.world); buf.writeUUID(packet.disk); buf.writeBoolean(packet.summary != null);
        if (packet.summary != null) {
            UnifiedDiskSummary summary = packet.summary;
            buf.writeVarLong(summary.items()); buf.writeVarLong(summary.fluids());
            for (long amount : summary.magicAmounts()) buf.writeVarLong(amount);
            buf.writeVarInt(summary.itemTypes()); buf.writeVarInt(summary.fluidTypes());
            buf.writeVarInt(summary.itemCapacity()); buf.writeVarInt(summary.fluidCapacity());
        }
        buf.writeBoolean(packet.failure != null);
        if (packet.failure != null) {
            buf.writeComponent(packet.failure.reason()); buf.writeComponent(packet.failure.action());
        }
    }
    public static UnifiedDiskTooltipResponsePacket decode(FriendlyByteBuf buf) {
        UUID world = buf.readUUID(), disk = buf.readUUID();
        UnifiedDiskSummary summary = null;
        if (buf.readBoolean()) {
            long items = buf.readVarLong(), fluids = buf.readVarLong();
            long[] magic = new long[MagicResourceKind.values().length];
            for (int index = 0; index < magic.length; index++) magic[index] = buf.readVarLong();
            summary = new UnifiedDiskSummary(items, fluids, magic,
                    buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
        }
        UnifiedDiskFailure failure = buf.readBoolean() ? new UnifiedDiskFailure(buf.readComponent(), buf.readComponent()) : null;
        return new UnifiedDiskTooltipResponsePacket(world, disk, summary, failure);
    }
    public static void handle(UnifiedDiskTooltipResponsePacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
