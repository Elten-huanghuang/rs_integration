package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import javax.annotation.Nullable;

/** 鹅玩偶临时动作的双端消息。 */
public record GooseReaction(BlockPos pos, int action, @Nullable ResourceLocation fedType) {
    public static final int FIRST_FEED = 1;
    public static final int REPEAT_FEED = 2;
    public static final int PET = 3;

    static void encode(GooseReaction reaction, FriendlyByteBuf buffer) {
        buffer.writeBlockPos(reaction.pos);
        buffer.writeByte(reaction.action);
        if (reaction.action != PET) buffer.writeResourceLocation(reaction.fedType);
    }

    static GooseReaction decode(FriendlyByteBuf buffer) {
        BlockPos pos = buffer.readBlockPos();
        int action = buffer.readUnsignedByte();
        return new GooseReaction(pos, action, action == PET ? null : buffer.readResourceLocation());
    }
}
