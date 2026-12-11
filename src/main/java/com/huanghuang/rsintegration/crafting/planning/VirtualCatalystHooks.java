package com.huanghuang.rsintegration.crafting.planning;

import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToIntFunction;

/** 虚拟配方占位催化剂指纹扩展点。 */
public final class VirtualCatalystHooks {
    private static final List<ToIntFunction<ServerPlayer>> MASK_PROVIDERS = new CopyOnWriteArrayList<>();

    private VirtualCatalystHooks() {}

    public static void registerMaskProvider(ToIntFunction<ServerPlayer> provider) {
        Objects.requireNonNull(provider, "provider");
        if (!MASK_PROVIDERS.contains(provider)) MASK_PROVIDERS.add(provider);
    }

    public static int combinedMask(ServerPlayer player) {
        if (player == null || MASK_PROVIDERS.isEmpty()) return 0;
        int mask = 0;
        for (int i = 0, n = MASK_PROVIDERS.size(); i < n; i++) {
            mask |= MASK_PROVIDERS.get(i).applyAsInt(player);
        }
        return mask;
    }
}
