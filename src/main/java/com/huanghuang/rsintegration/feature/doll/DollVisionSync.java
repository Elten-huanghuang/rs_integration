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

/**
 * 告知客户端「这只玩偶已经睁过眼了」。觉醒状态存在玩家持久 NBT 里，
 * 客户端只负责渲染，不自行判定。
 */
public final class DollVisionSync {

    public record Update(boolean unlocked) {}

    private static volatile Consumer<Update> clientReceiver = update -> {};

    private DollVisionSync() {}

    static void register() {
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.DOLL_VISION_UNLOCK,
                Update.class, DollVisionSync::encode, DollVisionSync::decode, DollVisionSync::receive,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    /** 仅由客户端初始化入口绑定，公共网络类不引用客户端类型。 */
    public static void bindClient(Consumer<Update> receiver) {
        clientReceiver = receiver;
    }

    static void send(ServerPlayer player, boolean unlocked) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new Update(unlocked));
    }

    static void encode(Update update, FriendlyByteBuf buffer) {
        buffer.writeBoolean(update.unlocked());
    }

    static Update decode(FriendlyByteBuf buffer) {
        return new Update(buffer.readBoolean());
    }

    private static void receive(Update update, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> clientReceiver.accept(update));
        context.setPacketHandled(true);
    }
}
