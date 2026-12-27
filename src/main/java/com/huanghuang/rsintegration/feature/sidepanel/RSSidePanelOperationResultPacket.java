package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;

/** 服务端对一次已受理侧栏操作的回执。 */
public final class RSSidePanelOperationResultPacket {
    public enum ErrorCode {
        NONE, INVALID_REQUEST, NO_NETWORK, NO_PERMISSION, NETWORK_STOPPED,
        ITEM_NOT_FOUND, INSUFFICIENT_AMOUNT, CURSOR_CONFLICT, CURSOR_FULL,
        CURSOR_DESYNC, NOTHING_TRANSFERRED, PARTIAL_TRANSFER, INTERNAL_ERROR, INDETERMINATE
    }

    public record ShelfCount(long generation, int remaining) {
        public ShelfCount {
            if (generation <= 0 || remaining < 0) throw new IllegalArgumentException("无效的快速取物栏回执");
        }
    }
    private final ShelfCount shelfCount;
    public ShelfCount shelfCount() { return shelfCount; }
    final long operationId;
    final boolean success;
    final UUID stackId;
    final int actualCount;
    final ErrorCode errorCode;

    public RSSidePanelOperationResultPacket(long operationId, boolean success,
                                            UUID stackId, int actualCount,
                                            ErrorCode errorCode) {
        this(operationId, success, stackId, actualCount, errorCode, null);
    }

    RSSidePanelOperationResultPacket(long operationId, boolean success, UUID stackId, int actualCount,
                                     ErrorCode errorCode, ShelfCount shelfCount) {
        this.shelfCount = shelfCount;
        if (operationId < 0) throw new IllegalArgumentException("operationId must be non-negative");
        if (actualCount < 0) throw new IllegalArgumentException("actualCount must be non-negative");
        this.operationId = operationId;
        this.success = success;
        this.stackId = stackId;
        this.actualCount = actualCount;
        this.errorCode = errorCode == null ? ErrorCode.INTERNAL_ERROR : errorCode;
    }

    public long operationId() { return operationId; }
    public boolean success() { return success; }
    public UUID stackId() { return stackId; }
    public int actualCount() { return actualCount; }
    public ErrorCode errorCode() { return errorCode; }

    void encode(FriendlyByteBuf buf) {
        buf.writeVarLong(operationId);
        buf.writeBoolean(success);
        buf.writeBoolean(stackId != null);
        if (stackId != null) buf.writeUUID(stackId);
        buf.writeVarInt(actualCount);
        buf.writeEnum(errorCode);
        if (shelfCount != null) {
            buf.writeVarLong(shelfCount.generation());
            buf.writeVarInt(shelfCount.remaining());
        }
    }

    static void send(ServerPlayer player, long operationId,
                     boolean success, @Nullable UUID stackId, int actualCount, ErrorCode errorCode) {
        NetworkHandler.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new RSSidePanelOperationResultPacket(operationId, success, stackId, actualCount, errorCode));
    }

    static void sendShelf(ServerPlayer player, long operationId, UUID row, int actualCount, ShelfCount count) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new RSSidePanelOperationResultPacket(operationId, true, row, actualCount, ErrorCode.NONE, count));
    }

    static RSSidePanelOperationResultPacket decode(FriendlyByteBuf buf) {
        long id = buf.readVarLong();
        if (id < 0) throw new IllegalArgumentException("negative operationId");
        boolean success = buf.readBoolean();
        UUID stackId = buf.readBoolean() ? buf.readUUID() : null;
        int count = buf.readVarInt();
        if (count < 0) throw new IllegalArgumentException("negative actualCount");
        ErrorCode code = buf.readEnum(ErrorCode.class);
        ShelfCount shelf = null;
        if (buf.isReadable() && success && stackId != null)
            shelf = new ShelfCount(buf.readVarLong(), buf.readVarInt());
        if (buf.readableBytes() != 0) {
            throw new IllegalArgumentException("trailing side-panel operation result bytes");
        }
        return new RSSidePanelOperationResultPacket(id, success, stackId, count, code, shelf);
    }

    static void handle(RSSidePanelOperationResultPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
