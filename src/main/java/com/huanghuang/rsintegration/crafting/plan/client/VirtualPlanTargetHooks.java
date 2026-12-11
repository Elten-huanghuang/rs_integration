package com.huanghuang.rsintegration.crafting.plan.client;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/** 客户端特殊虚拟目标（如刷怪笼升级）执行与预览刷新扩展点。 */
public final class VirtualPlanTargetHooks {
    public record Handler(BiConsumer<ResourceLocation, BlockPos> execute,
                          BiConsumer<ResourceLocation, BlockPos> refreshPreview) {}

    private static final Map<ResourceLocation, Handler> HANDLERS = new ConcurrentHashMap<>();

    private VirtualPlanTargetHooks() {}

    public static void register(ResourceLocation targetId,
                                BiConsumer<ResourceLocation, BlockPos> execute,
                                BiConsumer<ResourceLocation, BlockPos> refreshPreview) {
        HANDLERS.put(Objects.requireNonNull(targetId, "targetId"),
                new Handler(Objects.requireNonNull(execute, "execute"),
                        Objects.requireNonNull(refreshPreview, "refreshPreview")));
    }

    public static boolean isRegistered(@Nullable ResourceLocation targetId) {
        return targetId != null && HANDLERS.containsKey(targetId);
    }

    @Nullable
    public static Handler get(@Nullable ResourceLocation targetId) {
        return targetId == null ? null : HANDLERS.get(targetId);
    }
}
