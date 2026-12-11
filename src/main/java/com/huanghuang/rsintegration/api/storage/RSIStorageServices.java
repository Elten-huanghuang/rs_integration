package com.huanghuang.rsintegration.api.storage;

import com.huanghuang.rsintegration.api.ApiServiceRegistry;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

/** RSI 内部的服务安装点；功能模块只调用公共 API。 */
@ApiStatus.Internal
public final class RSIStorageServices {
    private RSIStorageServices() {}

    public static void install(RSIStorageApi implementation) {
        ApiServiceRegistry.install(RSIStorageApi.class, implementation);
    }

    public static void clear() {
        ApiServiceRegistry.clear(RSIStorageApi.class);
    }

    public static Optional<RSIStorageApi> get() {
        return ApiServiceRegistry.get(RSIStorageApi.class);
    }
}
