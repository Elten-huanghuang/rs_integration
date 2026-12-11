package com.huanghuang.rsintegration;

import com.huanghuang.rsintegration.api.RSIIntegrationServices;
import com.huanghuang.rsintegration.api.consumer.RSIConsumerServices;
import com.huanghuang.rsintegration.api.resonance.RSIResonanceServices;
import com.huanghuang.rsintegration.api.storage.RSIStorageServices;
import com.huanghuang.rsintegration.crafting.consumer.DefaultRSICraftConsumerApi;
import com.huanghuang.rsintegration.feature.resonance.bridge.DefaultRSIResonanceApi;
import com.huanghuang.rsintegration.storage.service.DefaultRSIStorageApi;
import com.huanghuang.rsintegration.storage.service.ItemRetrievalService;
import net.minecraft.server.level.ServerLevel;

import java.util.UUID;

/** 顶层公共 API 实现生命周期装配，保持 {@code api} 包不依赖任何内部业务包。 */
public final class RsiApiBootstrap {
    private static final DefaultRSICraftConsumerApi CONSUMER = new DefaultRSICraftConsumerApi();
    private static volatile boolean initialized;

    private RsiApiBootstrap() {}

    static synchronized void initialize() {
        initialized = true;
        RSIIntegrationServices.initialize();
        ItemRetrievalService.install();
        RSIResonanceServices.install(new DefaultRSIResonanceApi());
        RSIStorageServices.install(new DefaultRSIStorageApi());
        RSIConsumerServices.install(CONSUMER);
        CONSUMER.markIndexing();
    }

    static void stop() {
        RSIIntegrationServices.stop();
        CONSUMER.stop();
        RSIResonanceServices.clear();
        RSIStorageServices.clear();
    }

    static void resumeAfterStop() {
        RSIIntegrationServices.resumeAfterStop();
        RSIResonanceServices.install(new DefaultRSIResonanceApi());
        RSIStorageServices.install(new DefaultRSIStorageApi());
        CONSUMER.markIndexing();
    }

    static void tick(ServerLevel level) {
        if (initialized) {
            CONSUMER.tick(level);
        }
    }

    static void clearPlayer(UUID playerId) {
        CONSUMER.clearPlayer(playerId);
    }
}
