package com.huanghuang.rsintegration.crafting.monitor.protocol;

import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.Items;

public final class MonitorMaterialCodec {
    private MonitorMaterialCodec() {}

    public static void writeRow(FriendlyByteBuf buffer, CraftMaterialView.Row row) {
        writeKey(buffer, row.material());
        buffer.writeVarLong(row.available()).writeVarLong(row.processing()).writeVarLong(row.crafting())
                .writeVarLong(row.scheduled()).writeVarLong(row.toExtract()).writeVarLong(row.produced())
                .writeBoolean(row.uncertain());
    }

    public static CraftMaterialView.Row readRow(FriendlyByteBuf buffer) {
        return new CraftMaterialView.Row(readKey(buffer), buffer.readVarLong(), buffer.readVarLong(),
                buffer.readVarLong(), buffer.readVarLong(), buffer.readVarLong(), buffer.readVarLong(), buffer.readBoolean());
    }

    /** 直接同步材料身份，避免构造物品栈时补写 Damage:0，导致计划材料和实物变成同一个键。 */
    public static void writeKey(FriendlyByteBuf buffer, MaterialKey key) {
        buffer.writeId(BuiltInRegistries.ITEM, key.item());
        buffer.writeNbt(CanonicalNbt.readOnlyTag(key.tag()));
    }

    public static MaterialKey readKey(FriendlyByteBuf buffer) {
        var item = buffer.readById(BuiltInRegistries.ITEM);
        if (item == null || item == Items.AIR) throw new IllegalArgumentException("empty monitor material");
        return MaterialKey.fromCanonical(item, CanonicalNbt.exactSnbt(buffer.readNbt()));
    }

    public static int readCount(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > CraftMaterialView.MAX_ROWS) throw new IllegalArgumentException("invalid material count");
        return count;
    }
}
