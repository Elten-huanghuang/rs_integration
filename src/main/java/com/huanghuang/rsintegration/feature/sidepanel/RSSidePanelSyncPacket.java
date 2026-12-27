package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

public final class RSSidePanelSyncPacket {

    // 分片：条目数超过 CHUNK_SIZE 时分多个包发送；客户端按 totalChunks > 1
    // 累积，全部到齐后才应用。
    public static final int CHUNK_SIZE = 120;
    public static final int CLOSED_SESSION = -1;
    public final List<UUID> ids;
    public final List<ItemStack> items;
    public final List<Long> timestamps;
    public final List<Boolean> craftableFlags;
    public final int totalSlotCount;
    public final boolean networkAvailable;
    public final String networkName;
    public final int chunkIndex;
    public final int totalChunks;
    /** 服务端单调递增的快照代际，防止旧分片集合覆盖较新状态。 */
    public final long generation;
    private RSSidePanelSyncPacket sharedPage;

    /** 不同读者共享不可变页的编码，只在尾部写各自的代际。 */
    RSSidePanelSyncPacket forGeneration(long nextGeneration) {
        var result = new RSSidePanelSyncPacket(ids, items, timestamps, craftableFlags,
                totalSlotCount, networkAvailable, networkName, chunkIndex, totalChunks, nextGeneration);
        result.sharedPage = this;
        return result;
    }

    public RSSidePanelSyncPacket(List<UUID> ids, List<ItemStack> items, List<Long> timestamps,
                          List<Boolean> craftableFlags,
                          int totalSlotCount, boolean networkAvailable, String networkName) {
        this(ids, items, timestamps, craftableFlags, totalSlotCount, networkAvailable,
                networkName, 0, 1, 0L);
    }

    public RSSidePanelSyncPacket(List<UUID> ids, List<ItemStack> items, List<Long> timestamps,
                          List<Boolean> craftableFlags,
                          int totalSlotCount, boolean networkAvailable, String networkName,
                          int chunkIndex, int totalChunks) {
        this(ids, items, timestamps, craftableFlags, totalSlotCount, networkAvailable,
                networkName, chunkIndex, totalChunks, 0L);
    }

    public RSSidePanelSyncPacket(List<UUID> ids, List<ItemStack> items, List<Long> timestamps,
                          List<Boolean> craftableFlags,
                          int totalSlotCount, boolean networkAvailable, String networkName,
                          int chunkIndex, int totalChunks, long generation) {
        this.ids = ids;
        this.items = items;
        this.timestamps = timestamps;
        this.craftableFlags = craftableFlags;
        this.totalSlotCount = totalSlotCount;
        this.networkAvailable = networkAvailable;
        this.networkName = networkName;
        this.chunkIndex = chunkIndex;
        this.totalChunks = totalChunks;
        this.generation = generation;
    }

    public void encode(FriendlyByteBuf buf) {
        if (sharedPage == null) writePage(buf); else SidePanelWireCache.write(sharedPage, buf, sharedPage::writePage);
        buf.writeVarLong(generation);
    }

    private void writePage(FriendlyByteBuf buf) {
        buf.writeVarInt(items.size());
        for (int i = 0; i < items.size(); i++) {
            buf.writeUUID(ids != null && i < ids.size() ? ids.get(i) : UUID.randomUUID());
            ItemStack stack = items.get(i);
            int realCount = stack.getCount();
            ItemStack sent = stack.copy();
            sent.setCount(1);
            buf.writeItem(sent);
            buf.writeVarInt(realCount);
            buf.writeVarLong(timestamps != null && i < timestamps.size() ? timestamps.get(i) : 0L);
            buf.writeBoolean(craftableFlags != null && i < craftableFlags.size() && craftableFlags.get(i));
        }
        buf.writeVarInt(totalSlotCount);
        buf.writeBoolean(networkAvailable);
        buf.writeUtf(networkName, 256);
        buf.writeVarInt(chunkIndex);
        buf.writeVarInt(totalChunks);
    }

    public static RSSidePanelSyncPacket decode(FriendlyByteBuf buf) {
        int count = Math.max(0, Math.min(buf.readVarInt(), 4096));
        List<UUID> ids = new ArrayList<>(count);
        List<ItemStack> items = new ArrayList<>(count);
        List<Long> timestamps = new ArrayList<>(count);
        List<Boolean> craftable = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(buf.readUUID());
            ItemStack stack = buf.readItem();
            int realCount = buf.readVarInt();
            stack.setCount(realCount);
            items.add(stack);
            timestamps.add(buf.readVarLong());
            craftable.add(buf.readBoolean());
        }
        int total = buf.readVarInt();
        boolean available = buf.readBoolean();
        String name = buf.readUtf(256);
        int chunkIdx = 0;
        int totalChunks = 1;
        long generation = 0L;
        if (buf.readableBytes() >= 2) {
            chunkIdx = buf.readVarInt();
            totalChunks = buf.readVarInt();
            if (buf.readableBytes() > 0) generation = buf.readVarLong();
        }
        return new RSSidePanelSyncPacket(ids, items, timestamps, craftable, total, available,
                name, chunkIdx, totalChunks, generation);
    }

    public boolean isChunked() { return totalChunks > 1; }
    @SuppressWarnings("resource")
    public static void handle(RSSidePanelSyncPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT, () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
