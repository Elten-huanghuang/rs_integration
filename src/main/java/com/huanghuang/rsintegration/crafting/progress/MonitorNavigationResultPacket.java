package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.function.Supplier;

/** 按请求编号反馈导航结果，迟到响应不能把已关闭的任务中心重新打开。 */
public record MonitorNavigationResultPacket(long requestId, Result result, @Nullable StorageReference network) {
    public enum Result {
        OPENED(null), GENERIC(null), UNAVAILABLE("rsi.monitor.navigation.unavailable"),
        DENIED("rsi.monitor.navigation.denied"), NO_TERMINAL("rsi.monitor.navigation.no_terminal");

        @Nullable public final String messageKey;
        Result(@Nullable String messageKey) { this.messageKey = messageKey; }
    }

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(requestId);
        buffer.writeEnum(result);
        StorageReferenceCodec.write(buffer, network);
    }

    public static MonitorNavigationResultPacket decode(FriendlyByteBuf buffer) {
        return new MonitorNavigationResultPacket(buffer.readVarLong(), buffer.readEnum(Result.class), StorageReferenceCodec.read(buffer));
    }

    public static void handle(MonitorNavigationResultPacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ExecutionMonitorClient.accept(packet)));
        context.setPacketHandled(true);
    }
}
