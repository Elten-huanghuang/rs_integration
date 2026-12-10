package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class DollFlightSync {

    public enum State {
        DISABLED, NO_CURIOS, LOCKED, UNLOCKED, EQUIPPED, FLYING;

        public boolean hasWings() {
            return this == EQUIPPED || this == FLYING;
        }
    }

    public record Update(int entityId, State state) {}

    private static volatile Consumer<Update> clientReceiver = update -> {};

    private DollFlightSync() {}

    static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.DOLL_FLIGHT_STATE,
                Update.class, DollFlightSync::encode, DollFlightSync::decode, DollFlightSync::receive,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    /** 仅由客户端初始化入口绑定，公共网络类不引用客户端类型。 */
    public static void bindClient(Consumer<Update> receiver) {
        clientReceiver = receiver;
    }

    static void send(ServerPlayer viewer, ServerPlayer subject, State state) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> viewer),
                new Update(subject.getId(), state));
    }

    static void broadcast(ServerPlayer subject, State state) {
        NetworkHandler.CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> subject),
                new Update(subject.getId(), state));
    }

    static void encode(Update update, FriendlyByteBuf buffer) {
        buffer.writeVarInt(update.entityId());
        buffer.writeEnum(update.state());
    }

    static Update decode(FriendlyByteBuf buffer) {
        return new Update(buffer.readVarInt(), buffer.readEnum(State.class));
    }

    private static void receive(Update update, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> clientReceiver.accept(update));
        context.setPacketHandled(true);
    }
}
