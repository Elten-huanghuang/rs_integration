package com.huanghuang.rsintegration.api.consumer;

import com.huanghuang.rsintegration.api.ApiServiceRegistry;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

@ApiStatus.Internal
public final class RSIConsumerServices {
    private RSIConsumerServices() {}

    public static void install(RSICraftConsumerApi implementation) {
        ApiServiceRegistry.install(RSICraftConsumerApi.class, implementation);
    }

    public static void clear() {
        ApiServiceRegistry.clear(RSICraftConsumerApi.class);
    }

    static Optional<RSICraftConsumerApi> current() {
        return ApiServiceRegistry.get(RSICraftConsumerApi.class);
    }
}
