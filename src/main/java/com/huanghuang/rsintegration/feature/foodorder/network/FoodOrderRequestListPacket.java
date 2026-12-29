package com.huanghuang.rsintegration.feature.foodorder.network;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.foodorder.FoodOrderListService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 客户端打开/刷新或关闭点餐目录。继续使用原有包编号。 */
public record FoodOrderRequestListPacket(boolean subscribed) {

    public FoodOrderRequestListPacket() {
        this(true);
    }

    public static void encode(FoodOrderRequestListPacket packet, FriendlyByteBuf buffer) {
        buffer.writeBoolean(packet.subscribed());
    }

    public static FoodOrderRequestListPacket decode(FriendlyByteBuf buffer) {
        return new FoodOrderRequestListPacket(buffer.readBoolean());
    }

    public static void handle(FoodOrderRequestListPacket packet,
                              Supplier<NetworkEvent.Context> context) {
        context.get().enqueueWork(() -> {
            ServerPlayer sender = context.get().getSender();
            if (sender != null && !(sender instanceof FakePlayer)) {
                try {
                    FoodOrderListService.updateSubscription(sender, packet.subscribed());
                } catch (Throwable throwable) {
                    RsiCore.LOGGER.warn(
                            "[RSI-FoodOrder] 构建点餐列表失败", throwable);
                }
            }
        });
        context.get().setPacketHandled(true);
    }
}
