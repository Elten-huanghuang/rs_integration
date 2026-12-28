package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import javax.annotation.Nullable;

/** 鹅玩偶临时动作的双端消息。 */
public record GooseReaction(BlockPos pos, int action, @Nullable ResourceLocation fedType, int wearerId) {
    public static final int FIRST_FEED = 1;
    public static final int REPEAT_FEED = 2;
    public static final int PET = 3;
    public static final int WORN_FEED = 4;

    public GooseReaction(BlockPos pos, int action, @Nullable ResourceLocation fedType) {
        this(pos, action, fedType, -1);
    }

    static void encode(GooseReaction reaction, FriendlyByteBuf buffer) {
        buffer.writeBlockPos(reaction.pos);
        buffer.writeByte(reaction.action);
        if (reaction.action != PET) buffer.writeResourceLocation(reaction.fedType);
        if (reaction.action == WORN_FEED) buffer.writeVarInt(reaction.wearerId);
    }

    static GooseReaction decode(FriendlyByteBuf buffer) {
        BlockPos pos = buffer.readBlockPos();
        int action = buffer.readUnsignedByte();
        return new GooseReaction(pos, action, action == PET ? null : buffer.readResourceLocation(),
                action == WORN_FEED ? buffer.readVarInt() : -1);
    }
}
