package com.huanghuang.rsintegration.feature.reforging;

import net.minecraft.network.FriendlyByteBuf;


public record ReforgingRestockResultPacket(Status status, int inserted, int missing) {
    public enum Status { COMPLETE, PARTIAL, NO_NETWORK, NO_PERMISSION, INVALID }

    public static void encode(ReforgingRestockResultPacket packet, FriendlyByteBuf buffer) {
        buffer.writeEnum(packet.status);
        buffer.writeVarInt(packet.inserted);
        buffer.writeVarInt(packet.missing);
    }

    public static ReforgingRestockResultPacket decode(FriendlyByteBuf buffer) {
        Status status = buffer.readEnum(Status.class);
        int inserted = buffer.readVarInt();
        int missing = buffer.readVarInt();
        if (inserted < 0 || inserted > 64 || missing < 0 || missing > 64) {
            throw new IllegalArgumentException("invalid reforging restock counts");
        }
        return new ReforgingRestockResultPacket(status, inserted, missing);
    }

}
