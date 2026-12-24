package com.huanghuang.rsintegration.feature.autoeat.model;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

public class AutoEatSyncPacket {
    public final AutoEatMode mode;
    public final int count;
    public final Component message;

    public AutoEatSyncPacket(AutoEatMode mode, int count, Component message) {
        this.mode = mode;
        this.count = count;
        this.message = message;
    }

    public static void encode(AutoEatSyncPacket packet, FriendlyByteBuf buf) {
        buf.writeEnum(packet.mode);
        buf.writeVarInt(packet.count);
        buf.writeComponent(packet.message);
    }

    public static AutoEatSyncPacket decode(FriendlyByteBuf buf) {
        return new AutoEatSyncPacket(
                buf.readEnum(AutoEatMode.class),
                buf.readVarInt(),
                buf.readComponent()
        );
    }

    public static void handle(AutoEatSyncPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        ctx.get().setPacketHandled(true);
    }
}
