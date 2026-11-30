package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.graph.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;
import java.util.function.Supplier;

public record MonitorMaterialsResponse(long request, UUID craft, int revision, CraftMaterialView materials) {
    public MonitorMaterialsResponse {
        if (request <= 0 || revision < 0) throw new IllegalArgumentException("invalid material response");
    }

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(request).writeUUID(craft).writeVarInt(revision).writeBoolean(materials.complete());
        buffer.writeVarInt(materials.rows().size());
        for (var row : materials.rows()) MonitorMaterialCodec.writeRow(buffer, row);
    }

    public static MonitorMaterialsResponse decode(FriendlyByteBuf buffer) {
        long request = buffer.readVarLong();
        UUID craft = buffer.readUUID();
        int revision = buffer.readVarInt();
        boolean complete = buffer.readBoolean();
        int count = MonitorMaterialCodec.readCount(buffer);
        var rows = new ArrayList<CraftMaterialView.Row>(count);
        var keys = new HashSet<MaterialKey>();
        for (int i = 0; i < count; i++) {
            var row = MonitorMaterialCodec.readRow(buffer);
            if (!keys.add(row.material())) throw new IllegalArgumentException("duplicate monitor material");
            rows.add(row);
        }
        return new MonitorMaterialsResponse(request, craft, revision, new CraftMaterialView(rows, complete));
    }

    public static void handle(MonitorMaterialsResponse packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            if (Minecraft.getInstance().screen instanceof CraftProgressScreen screen) screen.acceptMaterials(packet);
        }));
        context.setPacketHandled(true);
    }
}
