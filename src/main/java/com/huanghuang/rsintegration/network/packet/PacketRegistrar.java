package com.huanghuang.rsintegration.network.packet;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Concise packet registration & dispatch helpers over {@link NetworkHandler#CHANNEL}.
 * Eliminates repeated {@code enqueueWork / FakePlayer / DistExecutor / setPacketHandled} boilerplate.
 */
public final class PacketRegistrar {
    private PacketRegistrar() {}

    public static <P> void register(int id, Class<P> type,
                                    BiConsumer<P, FriendlyByteBuf> encoder,
                                    Function<FriendlyByteBuf, P> decoder,
                                    BiConsumer<P, Supplier<NetworkEvent.Context>> handler,
                                    NetworkDirection direction) {
        NetworkHandler.CHANNEL.registerMessage(id, type, encoder, decoder, handler, Optional.of(direction));
    }

    public static <P> void registerC2S(int id, Class<P> type, WireCodec<P> codec,
                                       BiConsumer<ServerPlayer, P> handler) {
        registerC2S(id, type, codec::encode, codec::decode, handler);
    }

    public static <P> void registerC2S(int id, Class<P> type,
                                       BiConsumer<P, FriendlyByteBuf> encoder,
                                       Function<FriendlyByteBuf, P> decoder,
                                       BiConsumer<ServerPlayer, P> handler) {
        NetworkHandler.CHANNEL.registerMessage(id, type, encoder, decoder,
                (pkt, ctxSupplier) -> handleC2S(pkt, ctxSupplier, handler),
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    public static <P> void registerS2C(int id, Class<P> type, WireCodec<P> codec) {
        registerS2C(id, type, codec::encode, codec::decode);
    }

    public static <P> void registerS2C(int id, Class<P> type,
                                       BiConsumer<P, FriendlyByteBuf> encoder,
                                       Function<FriendlyByteBuf, P> decoder) {
        NetworkHandler.CHANNEL.registerMessage(id, type, encoder, decoder,
                PacketRegistrar::handleS2C,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static <P> void handleC2S(P packet, Supplier<NetworkEvent.Context> ctxSupplier,
                                     BiConsumer<ServerPlayer, P> handler) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer sender = ctx.getSender();
            if (sender != null && !(sender instanceof FakePlayer)) {
                handler.accept(sender, packet);
            }
        });
        ctx.setPacketHandled(true);
    }

    public static void handleS2C(Object packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        ctx.setPacketHandled(true);
    }

    public static void sendToPlayer(ServerPlayer player, Object packet) {
        if (player != null) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }

    public static void sendToServer(Object packet) {
        NetworkHandler.CHANNEL.sendToServer(packet);
    }
}
