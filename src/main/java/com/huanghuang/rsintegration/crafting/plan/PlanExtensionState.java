package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.api.RSIPlanExtensions.Provider;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 保留现有 API 的扩展注册入口。界面只读取注册表的快照。 */
public final class PlanExtensionState {
    private PlanExtensionState() {}

    private static final Map<ResourceLocation, Provider> PROVIDERS = new LinkedHashMap<>();

    public static synchronized boolean register(ResourceLocation id, Provider provider) {
        return PROVIDERS.putIfAbsent(Objects.requireNonNull(id), Objects.requireNonNull(provider)) == null;
    }

    public static synchronized Map<ResourceLocation, Provider> providers() {
        return new LinkedHashMap<>(PROVIDERS);
    }
}
