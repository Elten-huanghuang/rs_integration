package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.api.ApiServiceRegistry;
import com.huanghuang.rsintegration.api.RSIPlanExtensions;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Provider;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/** 保留现有 API 的扩展注册入口。界面只读取注册表的快照。 */
public final class PlanExtensionState {
    private PlanExtensionState() {}

    public static boolean register(ResourceLocation id, Provider provider) {
        return RSIPlanExtensions.register(id, provider);
    }

    public static Map<ResourceLocation, Provider> providers() {
        return ApiServiceRegistry.orderedSnapshot(RSIPlanExtensions.class, Provider.class);
    }
}
