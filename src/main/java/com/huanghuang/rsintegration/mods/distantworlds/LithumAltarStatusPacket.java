package com.huanghuang.rsintegration.mods.distantworlds;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.fml.DistExecutor;

import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

public final class LithumAltarStatusPacket {
    private final LithumAltarStatusSnapshot snapshot;

    public LithumAltarStatusPacket(LithumAltarStatusSnapshot snapshot) {
        this.snapshot = snapshot;
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(snapshot.dimension());
        buf.writeBlockPos(snapshot.pos());
        buf.writeUtf(snapshot.currentRecipe(), 128);
        buf.writeDouble(snapshot.currentEnergy());
        buf.writeDouble(snapshot.maxEnergy());
        buf.writeDouble(snapshot.recovery());
    }

    public static LithumAltarStatusPacket decode(FriendlyByteBuf buf) {
        return new LithumAltarStatusPacket(new LithumAltarStatusSnapshot(
                buf.readResourceLocation(), buf.readBlockPos(), buf.readUtf(128),
                buf.readDouble(), buf.readDouble(), buf.readDouble()));
    }

    /**
     * Must NOT be {@code @OnlyIn(Dist.CLIENT)}: Forge strips such methods from the
     * class on a dedicated server, while {@code registerNetworkPackets} references
     * this as a method ref during {@code common_setup} — the JVM then raises
     * {@link NoSuchMethodError} and mod loading fails outright. The method stays on
     * both sides; the client-only cache update is deferred behind DistExecutor so
     * its implementation class is never linked on the server.
     */
    public LithumAltarStatusSnapshot snapshot() { return snapshot; }

    public static void handle(LithumAltarStatusPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT, () -> () -> ClientPacketBridge.dispatch(packet)));
        ctx.get().setPacketHandled(true);
    }
}
