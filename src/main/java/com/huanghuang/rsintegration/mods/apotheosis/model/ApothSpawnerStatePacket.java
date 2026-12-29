package com.huanghuang.rsintegration.mods.apotheosis.model;

import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerModels.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

public record ApothSpawnerStatePacket(ResourceLocation dimension, BlockPos pos,
                                      List<Entry> entries, String message) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(dimension);
        buf.writeBlockPos(pos);
        ApothSpawnerModels.writeEntries(buf, entries);
        buf.writeUtf(message == null ? "" : message, ApothSpawnerModels.MAX_MESSAGE);
    }

    public static ApothSpawnerStatePacket decode(FriendlyByteBuf buf) {
        return new ApothSpawnerStatePacket(buf.readResourceLocation(), buf.readBlockPos(),
                ApothSpawnerModels.readEntries(buf), buf.readUtf(ApothSpawnerModels.MAX_MESSAGE));
    }

}
