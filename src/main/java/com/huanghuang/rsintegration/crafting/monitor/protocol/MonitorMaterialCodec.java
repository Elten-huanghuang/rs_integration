package com.huanghuang.rsintegration.crafting.monitor.protocol;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenPacketCodec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import net.minecraft.network.FriendlyByteBuf;

public final class MonitorMaterialCodec {
    private MonitorMaterialCodec() {}

    public static void writeRow(FriendlyByteBuf buffer, CraftMaterialView.Row row) {
        FluidTokenPacketCodec.write(buffer, row.material().toStack(1));
        buffer.writeVarLong(row.available()).writeVarLong(row.processing()).writeVarLong(row.crafting())
                .writeVarLong(row.scheduled()).writeVarLong(row.toExtract()).writeVarLong(row.produced())
                .writeBoolean(row.uncertain());
    }

    public static CraftMaterialView.Row readRow(FriendlyByteBuf buffer) {
        return new CraftMaterialView.Row(readKey(buffer), buffer.readVarLong(), buffer.readVarLong(),
                buffer.readVarLong(), buffer.readVarLong(), buffer.readVarLong(), buffer.readVarLong(), buffer.readBoolean());
    }

    public static MaterialKey readKey(FriendlyByteBuf buffer) {
        var stack = FluidTokenPacketCodec.read(buffer);
        if (stack.isEmpty()) throw new IllegalArgumentException("empty monitor material");
        return MaterialKey.of(stack);
    }

    public static int readCount(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > CraftMaterialView.MAX_ROWS) throw new IllegalArgumentException("invalid material count");
        return count;
    }
}
