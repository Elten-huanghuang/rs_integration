package com.huanghuang.rsintegration.network.packet;

import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    private static ConfigSyncPacket packetWithRepeatLimit(int repeatLimit) {
        return new ConfigSyncPacket(true, 5, false, true, true, true, true, true, true, true,
                true, true, false, true, true, repeatLimit, false);
    }
}
