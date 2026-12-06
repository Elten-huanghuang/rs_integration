package com.huanghuang.rsintegration.crafting.planning;

import net.minecraft.network.FriendlyByteBuf;

/** 仅取消发送玩家的指定预览，不影响已开始执行的订单。 */
public record PlanningCancelPacket(long requestId) {
    public void encode(FriendlyByteBuf buffer) { buffer.writeVarLong(requestId); }
    public static PlanningCancelPacket decode(FriendlyByteBuf buffer) {
        return new PlanningCancelPacket(buffer.readVarLong());
    }
}
