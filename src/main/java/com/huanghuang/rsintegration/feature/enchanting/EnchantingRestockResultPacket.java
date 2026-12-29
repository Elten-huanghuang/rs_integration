package com.huanghuang.rsintegration.feature.enchanting;

import net.minecraft.network.FriendlyByteBuf;


public record EnchantingRestockResultPacket(Status status, int inserted, int missing) {
    public enum Status { COMPLETE, PARTIAL, NO_NETWORK, NO_PERMISSION, INVALID }

    public EnchantingRestockResultPacket {
        if (status == null || inserted < 0 || inserted > 64 || missing < 0 || missing > 64) {
            throw new IllegalArgumentException("invalid enchanting restock result");
        }
    }

    public static void encode(EnchantingRestockResultPacket packet, FriendlyByteBuf buffer) {
        buffer.writeEnum(packet.status);
        buffer.writeVarInt(packet.inserted);
        buffer.writeVarInt(packet.missing);
    }

    public static EnchantingRestockResultPacket decode(FriendlyByteBuf buffer) {
        return new EnchantingRestockResultPacket(
                buffer.readEnum(Status.class), buffer.readVarInt(), buffer.readVarInt());
    }

}
