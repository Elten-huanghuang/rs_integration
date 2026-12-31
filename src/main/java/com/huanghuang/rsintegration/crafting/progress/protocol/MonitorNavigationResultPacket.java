package com.huanghuang.rsintegration.crafting.progress.protocol;

import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.function.Supplier;

/** 按请求编号反馈导航结果，迟到响应不能把已关闭的任务中心重新打开。 */
public record MonitorNavigationResultPacket(long requestId, Result result, @Nullable StorageReference network,
                                            int taskCount) {
    public MonitorNavigationResultPacket(long requestId, Result result, @Nullable StorageReference network) {
        this(requestId, result, network, -1);
    }

    public enum Result {
        OPENED(null), GENERIC(null), UNAVAILABLE("rsi.monitor.navigation.unavailable"),
        DENIED("rsi.monitor.navigation.denied"), NO_TERMINAL("rsi.monitor.navigation.no_terminal"), COUNT(null);

        @Nullable public final String messageKey;
        Result(@Nullable String messageKey) { this.messageKey = messageKey; }
    }

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(requestId);
        buffer.writeEnum(result);
        StorageReferenceCodec.write(buffer, network);
        buffer.writeVarInt(taskCount);
    }

    public static MonitorNavigationResultPacket decode(FriendlyByteBuf buffer) {
        return new MonitorNavigationResultPacket(buffer.readVarLong(), buffer.readEnum(Result.class), StorageReferenceCodec.read(buffer), buffer.readVarInt());
    }

    public static void handle(MonitorNavigationResultPacket packet, Supplier<NetworkEvent.Context> supplier) {
        CraftClientPacketBridge.enqueue(packet, supplier);
    }
}
