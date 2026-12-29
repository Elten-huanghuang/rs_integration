package com.huanghuang.rsintegration.network.packet;

import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ConfigSyncPacketTest {

    @ParameterizedTest
    @ValueSource(ints = {512, 10_000, 10_001, Integer.MAX_VALUE})
    void repeatLimitRoundTripsAndIsAppliedOnTheClient(int limit) {
        ConfigSyncPacket packet = packetWithRepeatLimit(limit);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ConfigSyncPacket.encode(packet, buffer);
            ConfigSyncPacket decoded = ConfigSyncPacket.decode(buffer);
            assertEquals(limit, decoded.repeatCountMax);
            assertEquals(false, decoded.enableUnifiedDisk);
            assertEquals(false, decoded.enableEmbersAlchemySeedMode);
            ClientSyncedConfig.apply(decoded);
            assertEquals(limit, ClientSyncedConfig.repeatCountMax());
            assertEquals(false, ClientSyncedConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE);
        } finally {
            ClientSyncedConfig.reset();
            buffer.release();
        }
    }

    @Test
    void nonPositiveRepeatLimitIsClampedAtProtocolBoundary() {
        FriendlyByteBuf lowBuffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ConfigSyncPacket.encode(packetWithRepeatLimit(0), lowBuffer);
            assertEquals(1, ConfigSyncPacket.decode(lowBuffer).repeatCountMax);
        } finally {
            lowBuffer.release();
        }
    }

    private record DispatchProbe(int request) {}

    @Test
    void sharedClientHandlerQueuesOneRealPacketAndHonorsPhysicalSide() {
        var context = mock(NetworkEvent.Context.class);
        var work = ArgumentCaptor.forClass(Runnable.class);
        var supplierCalls = new AtomicInteger();
        var received = new ArrayList<DispatchProbe>();
        ClientPacketBridge.bind(DispatchProbe.class, received::add);
        var packet = new DispatchProbe(41);
        PacketRegistrar.handleS2C(packet, () -> {
            supplierCalls.incrementAndGet();
            return context;
        });
        assertEquals(1, supplierCalls.get());
        verify(context).enqueueWork(work.capture());
        verify(context).setPacketHandled(true);
        assertEquals(List.of(), received, "网络线程只排队，不能提前执行客户端回调");
        work.getValue().run();
        assertEquals(FMLEnvironment.dist == Dist.CLIENT ? List.of(packet) : List.of(), received,
                "仅真实物理客户端执行排队的同一个消息");
    }

    private static ConfigSyncPacket packetWithRepeatLimit(int repeatLimit) {
        return new ConfigSyncPacket(true, 5, false, true, true, true, true, true, true, true,
                true, true, false, true, true, repeatLimit, false);
    }
}
