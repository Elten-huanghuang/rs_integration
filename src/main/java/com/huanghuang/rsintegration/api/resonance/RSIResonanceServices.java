package com.huanghuang.rsintegration.api.resonance;

import com.huanghuang.rsintegration.api.ApiServiceRegistry;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

@ApiStatus.Internal
public final class RSIResonanceServices {
    private RSIResonanceServices() {}

    public static void install(RSIResonanceApi implementation) {
        ApiServiceRegistry.install(RSIResonanceApi.class, implementation);
    }

    public static void clear() {
        ApiServiceRegistry.clear(RSIResonanceApi.class);
    }

    static Optional<RSIResonanceApi> current() {
        return ApiServiceRegistry.get(RSIResonanceApi.class);
    }
}
