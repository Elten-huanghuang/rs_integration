package com.huanghuang.rsintegration.storage;

import java.util.function.BooleanSupplier;

/** 存储会话产物收货绑定契约，供 crafting 收货会话实现，避免 storage 反向依赖 crafting。 */
@FunctionalInterface
public interface StorageOutputReception {
    void bindNetwork(Object network, BooleanSupplier available);
}
