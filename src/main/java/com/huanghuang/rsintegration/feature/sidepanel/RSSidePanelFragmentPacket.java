package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import java.util.function.Supplier;

/** 仅传输无法装进常规页的一条已编码身份。重组后仍走标准全量/增量入口。 */
public final class RSSidePanelFragmentPacket {
    public static final int PART = SidePanelWireLimits.FRAGMENT_BYTES;
    public static final int MAX = SidePanelWireLimits.MAX_ROW_BYTES;
    public final boolean snapshot, quickFirst;
    public final long generation, transfer;
    public final int page, pages, slots, size, offset;
    public final String name;
    private final byte[] data;
    private final int sourceOffset;

    RSSidePanelFragmentPacket(boolean snapshot, long generation, long transfer, int page, int pages,
                              int slots, String name, int size, int offset, byte[] data, int sourceOffset) {
        this(snapshot, generation, transfer, page, pages, slots, name, size, offset, data, sourceOffset, false);
    }

    RSSidePanelFragmentPacket(boolean snapshot, long generation, long transfer, int page, int pages,
                              int slots, String name, int size, int offset, byte[] data, int sourceOffset, boolean quickFirst) {
        this.snapshot = snapshot; this.quickFirst = quickFirst;
        this.generation = generation; this.transfer = transfer;
        this.page = page; this.pages = pages; this.slots = slots; this.name = name;
        this.size = size; this.offset = offset; this.data = data; this.sourceOffset = sourceOffset;
    }

    public int length() { return Math.min(PART, size - offset); }
    public void copyPart(byte[] destination) {
        System.arraycopy(data, sourceOffset, destination, offset, length());
    }
    void encode(FriendlyByteBuf buf) {
        buf.writeByte((snapshot ? 1 : 0) | (quickFirst ? 2 : 0)); buf.writeVarLong(generation); buf.writeVarLong(transfer);
        buf.writeVarInt(page); buf.writeVarInt(pages); buf.writeVarInt(slots); buf.writeUtf(name, 256);
        buf.writeVarInt(size); buf.writeVarInt(offset); buf.writeBytes(data, sourceOffset, length());
    }
    static RSSidePanelFragmentPacket decode(FriendlyByteBuf buf) {
        int state = buf.readUnsignedByte();
        boolean snapshot = (state & 1) != 0, quick = (state & 2) != 0;
        long gen = buf.readVarLong(), transfer = buf.readVarLong();
        int page = buf.readVarInt(), pages = buf.readVarInt(), slots = buf.readVarInt();
        String name = buf.readUtf(256);
        int size = buf.readVarInt(), offset = buf.readVarInt();
        if (state > 3 || quick && (!snapshot || page != 0 || pages != 0)
                || size <= 0 || size > MAX || offset < 0 || offset >= size || offset % PART != 0
                || gen <= 0 || transfer <= 0 || (snapshot ? !RSSidePanelSyncPacket.validPage(page, pages, slots)
                        : page != 0 || pages != 1 || slots != 0)
                || buf.readableBytes() != Math.min(PART, size - offset)) {
            throw new DecoderException("invalid side-panel item fragment");
        }
        byte[] part = new byte[buf.readableBytes()]; buf.readBytes(part);
        return new RSSidePanelFragmentPacket(snapshot, gen, transfer, page, pages, slots, name, size, offset, part, 0, quick);
    }
    static void send(ServerPlayer player, RSSidePanelFragmentPacket packet) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }
    static void handle(RSSidePanelFragmentPacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
