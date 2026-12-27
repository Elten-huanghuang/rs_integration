package com.huanghuang.rsintegration.feature.sidepanel;



import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraft.network.FriendlyByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import io.netty.handler.codec.DecoderException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;

/**
 * 服务端→客户端增量批量更新。单包携带多条增量（对应 RS 原生
 * {@code GridItemDeltaMessage}），每条使用 RS {@code StackListEntry} 的 UUID 作为稳定身份。
 */
public final class RSSidePanelDeltaPacket {

    /** 与全量快照一样限制增量批次大小。 */
    public static final int MAX_ENTRIES = 120;
    private static final int REMOVE = 0, FULL = 1, QUANTITY = 2;
    private static final int CRAFT = 4, TIME = 8, OPERATION = 16;
    /** 批次中的单条增量。 */
    public static final class Entry {
        public final UUID stackId;
        public final ItemStack stack;
        public final long timestamp;
        public final boolean craftable;
        public final long operationId;
        private final int count;
        private final int kind;
        public int count() { return count; }
        public boolean quantityOnly() { return kind == QUANTITY; }

        public static Entry quantity(UUID id, int count, long time, boolean craft, long operation) {
            if (count <= 0) throw new IllegalArgumentException("数量更新必须为正");
            return new Entry(id, ItemStack.EMPTY, count, time, craft, operation, QUANTITY);
        }
        public Entry(UUID stackId, ItemStack stack, long timestamp, boolean craftable) {
            this(stackId, stack, timestamp, craftable, 0L);
        }

        public Entry(UUID stackId, ItemStack stack, long timestamp, boolean craftable, long operationId) {
            this(stackId, stack, stack.getCount(), timestamp, craftable, operationId);
        }

        Entry(UUID stackId, ItemStack stack, int count, long timestamp,
              boolean craftable, long operationId) {
            this(stackId, stack, count, timestamp, craftable, operationId,
                    count > 0 && stack != null && !stack.isEmpty() ? FULL : REMOVE);
        }

        private Entry(UUID stackId, ItemStack stack, int count, long timestamp,
                      boolean craftable, long operationId, int kind) {
            this(stackId, stack, count, timestamp, craftable, operationId, kind, false);
        }

        private Entry(UUID stackId, ItemStack stack, int count, long timestamp, boolean craftable,
                      long operationId, int kind, boolean shareTemplate) {
            this.stackId = stackId;
            this.kind = kind;
            this.count = kind == REMOVE ? 0 : count;
            this.stack = kind == FULL ? (shareTemplate ? stack : stack.copyWithCount(count)) : ItemStack.EMPTY;
            this.timestamp = timestamp;
            this.craftable = craftable;
            this.operationId = operationId;
        }

        private int size = -1;

        // 原生读取预算依赖标签结构，不等于序列化长度；每个新身份仅校验一次，数量变化复用。
        int wireSize() {
            if (size >= 0) return size;
            var tmp = new FriendlyByteBuf(Unpooled.buffer(256, SidePanelWireLimits.MAX_ROW_BYTES));
            try {
                write(tmp);
                int length = tmp.readableBytes();
                if (kind == FULL) {
                    tmp.skipBytes(16 + 1); // UUID 与种类之后是完整 Forge ItemStack。
                    if (tmp.readItem().isEmpty()) return size = Integer.MAX_VALUE;
                }
                return size = length;
            } catch (RuntimeException invalid) {
                return size = Integer.MAX_VALUE;
            } finally { tmp.release(); }
        }

        /** 同一原生身份只改绝对数量或标记；不为一次计数复制整个 NBT。 */
        Entry withMetadata(int nextCount, long time, boolean craft) {
            var result = new Entry(stackId, stack, nextCount, time, craft, 0, FULL, true);
            result.reuseIdentitySize(this);
            return result;
        }

        ItemStack snapshotStack() {
            return stack.getCount() == count ? stack : stack.copyWithCount(count);
        }

        private void reuseIdentitySize(Entry previous) {
            if (previous.size <= 0 || previous.size > SidePanelWireLimits.MAX_ROW_BYTES) return;
            size = previous.size + FriendlyByteBuf.getVarIntSize(count) - FriendlyByteBuf.getVarIntSize(previous.count)
                    + varLongBytes(timestamp) - varLongBytes(previous.timestamp)
                    + varLongBytes(operationId) - varLongBytes(previous.operationId);
        }

        private static int varLongBytes(long value) {
            if (value == 0) return 0;
            int n = 1;
            while ((value & ~127L) != 0) { value >>>= 7; n++; }
            return n;
        }

        private void write(FriendlyByteBuf buffer) {
            buffer.writeUUID(stackId);
            buffer.writeByte(kind | (kind != REMOVE && craftable ? CRAFT : 0)
                    | (kind != REMOVE && timestamp != 0 ? TIME : 0) | (operationId != 0 ? OPERATION : 0));
            if (kind != REMOVE) {
                if (kind == FULL) buffer.writeItem(stack.getCount() == 1 ? stack : stack.copyWithCount(1));
                buffer.writeVarInt(count);
                if (timestamp != 0) buffer.writeVarLong(timestamp);
            }
            if (operationId != 0) buffer.writeVarLong(operationId);
        }

        byte[] uncachedBytes() {
            var buffer = new FriendlyByteBuf(Unpooled.buffer(256, SidePanelWireLimits.MAX_ROW_BYTES));
            try {
                write(buffer);
                byte[] data = new byte[buffer.readableBytes()];
                buffer.readBytes(data);
                return data;
            } finally { buffer.release(); }
        }

    }

    public final List<Entry> entries;
    public final long generation;
    public RSSidePanelDeltaPacket(List<Entry> entries) { this(entries, 0); }
    RSSidePanelDeltaPacket(List<Entry> entries, long generation) {
        this.entries = entries;
        this.generation = generation;
    }

    /** 手动增量发送使用的单条便捷入口。 */
    public static void send(ServerPlayer player, UUID stackId, ItemStack stack,
                            long timestamp, boolean craftable, long generation) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        NetworkHandler.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new RSSidePanelDeltaPacket(List.of(new Entry(stackId, stack, timestamp, craftable)),
                        generation));
    }

    /** 发送一个刷新窗口内收集的增量批次。 */
    public static void sendBatch(ServerPlayer player, List<Entry> entries, long generation) {
        if (!RSSidePanelFeatureFlag.isEnabled() || entries.isEmpty()) return;
        for (int from = 0; from < entries.size(); from += MAX_ENTRIES) {
            int to = Math.min(from + MAX_ENTRIES, entries.size());
            NetworkHandler.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> player),
                    new RSSidePanelDeltaPacket(new ArrayList<>(entries.subList(from, to)),
                            generation));
        }
    }

    public void encode(FriendlyByteBuf buf) {
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("too many side-panel delta entries: " + entries.size());
        }
        buf.writeVarLong(generation);
        buf.writeVarInt(entries.size());
        for (Entry e : entries) {
            if (e.kind == FULL) SidePanelWireCache.write(e, buf, e::write);
            else e.write(buf);
        }
    }

    public static RSSidePanelDeltaPacket decode(FriendlyByteBuf buf) {
        long generation = buf.readVarLong();
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new DecoderException("side-panel delta entry count out of bounds: " + count);
        }
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) entries.add(decodeRow(buf));
        return new RSSidePanelDeltaPacket(entries, generation);
    }

    public static Entry decodeRow(FriendlyByteBuf buf) {
        UUID id = buf.readUUID();
        int flags = buf.readUnsignedByte();
        int kind = flags & 3;
        if ((flags & ~31) != 0 || kind == REMOVE && (flags & (CRAFT | TIME)) != 0)
            throw new DecoderException("invalid side-panel row flags");
        if (kind == REMOVE) return new Entry(id, ItemStack.EMPTY, 0, 0L, false,
                (flags & OPERATION) != 0 ? buf.readVarLong() : 0L, REMOVE);
        if (kind != FULL && kind != QUANTITY) throw new DecoderException("unknown side-panel delta kind");
        ItemStack stack = kind == FULL ? buf.readItem() : ItemStack.EMPTY;
        int count = buf.readVarInt();
        if (count <= 0 || (kind == FULL && stack.isEmpty())) throw new DecoderException("invalid positive side-panel delta");
        return new Entry(id, stack, count, (flags & TIME) != 0 ? buf.readVarLong() : 0L,
                (flags & CRAFT) != 0, (flags & OPERATION) != 0 ? buf.readVarLong() : 0L, kind);
    }

    @SuppressWarnings("resource")
    public static void handle(RSSidePanelDeltaPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT, () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
