package com.huanghuang.rsintegration.mods.apotheosis.model;

import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerModels.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.List;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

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

    public static void handle(ApothSpawnerStatePacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
