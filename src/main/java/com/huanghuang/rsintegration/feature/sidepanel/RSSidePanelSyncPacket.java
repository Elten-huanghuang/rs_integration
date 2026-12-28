package com.huanghuang.rsintegration.feature.sidepanel;

import io.netty.handler.codec.DecoderException;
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
    // totalChunks：-1 是已认证的快速取物栏，0 是尚未封尾的普通页，正数为已知总页数。
    public static final int EARLY_SHELF = -1;
    public static final int RESUMED = -2;
    public static final long CACHE_NANOS = 30_000_000_000L;
    public static final int SHELF_ROWS = 8;

    public static boolean validPage(int index, int count, int total) {
        return total >= 0 && index >= 0 && index < Math.max(1, total)
                && (count == 0 ? total > 0 : count > index && count <= Math.max(1, total));
    }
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
    public final boolean quickFirst;
    public final long cachedGeneration;
    private RSSidePanelSyncPacket sharedPage;

    /** 不同读者共享不可变页的编码，只在尾部写各自的代际。 */
    RSSidePanelSyncPacket forGeneration(long nextGeneration) {
        var result = new RSSidePanelSyncPacket(ids, items, timestamps, craftableFlags,
                totalSlotCount, networkAvailable, networkName, chunkIndex, totalChunks, nextGeneration, quickFirst);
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
        this(ids, items, timestamps, craftableFlags, totalSlotCount, networkAvailable, networkName,
                chunkIndex, totalChunks, generation, false);
    }

    public RSSidePanelSyncPacket(List<UUID> ids, List<ItemStack> items, List<Long> timestamps,
                                List<Boolean> craftableFlags, int totalSlotCount, boolean networkAvailable,
                                String networkName, int chunkIndex, int totalChunks, long generation, boolean quickFirst) {
        this(ids, items, timestamps, craftableFlags, totalSlotCount, networkAvailable, networkName,
                chunkIndex, totalChunks, generation, quickFirst, 0);
    }

    static RSSidePanelSyncPacket resumed(int slots, String name, long generation, long cachedGeneration) {
        return new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                slots, true, name, 0, RESUMED, generation, false, cachedGeneration);
    }

    private RSSidePanelSyncPacket(List<UUID> ids, List<ItemStack> items, List<Long> timestamps,
                                  List<Boolean> craftableFlags, int totalSlotCount, boolean networkAvailable,
                                  String networkName, int chunkIndex, int totalChunks, long generation,
                                  boolean quickFirst, long cachedGeneration) {
        this.cachedGeneration = cachedGeneration;
        this.quickFirst = quickFirst;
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
        if (totalChunks == RESUMED) buf.writeVarLong(cachedGeneration);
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
            long time = timestamps != null && i < timestamps.size() ? timestamps.get(i) : 0;
            boolean craft = craftableFlags != null && i < craftableFlags.size() && craftableFlags.get(i);
            buf.writeByte((time != 0 ? 1 : 0) | (craft ? 2 : 0));
            if (time != 0) buf.writeVarLong(time);
        }
        buf.writeVarInt(totalSlotCount);
        buf.writeByte((networkAvailable ? 1 : 0) | (quickFirst ? 2 : 0));
        buf.writeUtf(networkName, 256);
        buf.writeVarInt(chunkIndex);
        buf.writeVarInt(totalChunks);
    }

    public static RSSidePanelSyncPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > 4096) throw new DecoderException("无效的侧栏行数");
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
            int flags = buf.readUnsignedByte();
            if ((flags & ~3) != 0) throw new IllegalArgumentException("无效的侧栏行标志");
            timestamps.add((flags & 1) != 0 ? buf.readVarLong() : 0L);
            craftable.add((flags & 2) != 0);
        }
        int total = buf.readVarInt();
        int state = buf.readUnsignedByte();
        boolean available = (state & 1) != 0, quick = (state & 2) != 0;
        String name = buf.readUtf(256);
        int chunkIdx = buf.readVarInt();
        int totalChunks = buf.readVarInt();
        long generation = buf.readVarLong();
        long cachedGeneration = totalChunks == RESUMED ? buf.readVarLong() : 0;
        boolean valid = available ? (totalChunks == RESUMED
                ? chunkIdx == 0 && count == 0 && total >= 0 && cachedGeneration > 0 && cachedGeneration < generation
                : totalChunks == EARLY_SHELF
                ? chunkIdx == 0 && count > 0 && count <= SHELF_ROWS && count == total
                : validPage(chunkIdx, totalChunks, total))
                : count == 0 && chunkIdx == 0 && totalChunks == 1 && (total == 0 || total == CLOSED_SESSION);
        if (!valid || state > 3 || quick && (!available || chunkIdx != 0 || totalChunks != 0 || count == 0)
                || generation <= 0 || buf.isReadable()) throw new DecoderException("无效的侧栏快照帧");
        return new RSSidePanelSyncPacket(ids, items, timestamps, craftable, total, available,
                name, chunkIdx, totalChunks, generation, quick, cachedGeneration);
    }

    public boolean isChunked() { return totalChunks == 0 || totalChunks > 1; }
    @SuppressWarnings("resource")
    public static void handle(RSSidePanelSyncPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT, () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
