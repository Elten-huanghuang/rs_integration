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
    /** 批次中的单条增量。 */
    public static final class Entry {
        public final UUID stackId;
        public final ItemStack stack;
        public final long timestamp;
        public final boolean craftable;
        public final long operationId;
        private final ItemStack identityStack;
        // 同一条目可发给多个订阅者，编码结果仅随本次增量存活，不维护全局缓存。
        private volatile byte[] encoded;
        public Entry(UUID stackId, ItemStack stack, long timestamp, boolean craftable) {
            this(stackId, stack, timestamp, craftable, 0L);
        }

        public Entry(UUID stackId, ItemStack stack, long timestamp, boolean craftable, long operationId) {
            this(stackId, stack, stack.getCount(), timestamp, craftable, operationId);
        }

        Entry(UUID stackId, ItemStack stack, int count, long timestamp,
              boolean craftable, long operationId) {
            this.stackId = stackId;
            // 仅在数量归零时额外保留 count=1 的物品身份，正数量条目直接复用 stack，避免构造期双份深拷贝 NBT。
            if (count <= 0 || stack == null || stack.isEmpty()) {
                this.stack = ItemStack.EMPTY;
                this.identityStack = (stack == null || stack.isEmpty())
                        ? ItemStack.EMPTY : stack.copyWithCount(1);
            } else {
                this.stack = stack.copyWithCount(count);
                this.identityStack = null;
            }
            this.timestamp = timestamp;
            this.craftable = craftable;
            this.operationId = operationId;
        }

        private byte[] encoded() {
            byte[] result = encoded;
            if (result != null) return result;
            synchronized (this) {
                if (encoded != null) return encoded;
                FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    ItemStack wireIdentity = identityStack != null
                            ? identityStack
                            : (stack.getCount() == 1 ? stack : stack.copyWithCount(1));
                    buffer.writeUUID(stackId);
                    buffer.writeItem(wireIdentity);
                    buffer.writeVarInt(stack.getCount());
                    buffer.writeVarLong(timestamp);
                    buffer.writeBoolean(craftable);
                    buffer.writeVarLong(operationId);
                    result = new byte[buffer.readableBytes()];
                    buffer.readBytes(result);
                    encoded = result;
                    return result;
                } finally {
                    buffer.release();
                }
            }
        }
    }

    public final List<Entry> entries;
    public RSSidePanelDeltaPacket(List<Entry> entries) {
        this.entries = entries;
    }

    /** 手动增量发送使用的单条便捷入口。 */
    public static void send(ServerPlayer player, UUID stackId, ItemStack stack,
                            long timestamp, boolean craftable) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        NetworkHandler.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new RSSidePanelDeltaPacket(List.of(new Entry(stackId, stack, timestamp, craftable))));
    }

    /** 发送一个刷新窗口内收集的增量批次。 */
    public static void sendBatch(ServerPlayer player, List<Entry> entries) {
        if (!RSSidePanelFeatureFlag.isEnabled() || entries.isEmpty()) return;
        for (int from = 0; from < entries.size(); from += MAX_ENTRIES) {
            int to = Math.min(from + MAX_ENTRIES, entries.size());
            NetworkHandler.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> player),
                    new RSSidePanelDeltaPacket(new ArrayList<>(entries.subList(from, to))));
        }
    }

    public void encode(FriendlyByteBuf buf) {
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("too many side-panel delta entries: " + entries.size());
        }
        buf.writeVarInt(entries.size());
        for (Entry e : entries) {
            buf.writeBytes(e.encoded());
        }
    }

    public static RSSidePanelDeltaPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new DecoderException("side-panel delta entry count out of bounds: " + count);
        }
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID id = buf.readUUID();
            ItemStack stack = buf.readItem();
            int realCount = buf.readVarInt();
            long timestamp = buf.readVarLong();
            boolean craftable = buf.readBoolean();
            long operationId = buf.isReadable() ? buf.readVarLong() : 0L;
            entries.add(new Entry(id, stack, realCount, timestamp, craftable, operationId));
        }
        return new RSSidePanelDeltaPacket(entries);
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
