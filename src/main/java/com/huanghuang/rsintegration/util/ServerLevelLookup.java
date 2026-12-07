package com.huanghuang.rsintegration.util;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/** 解析指定服务端维度，找不到时使用玩家所在维度。 */
public final class ServerLevelLookup {
    private ServerLevelLookup() {}

    @Nullable
    public static ServerLevel resolveLevel(@Nonnull MinecraftServer server, @Nullable ResourceLocation dim,
                                           @Nonnull ServerPlayer player) {
        if (dim != null) {
            ResourceKey<Level> key = ResourceKey.create(
                    Registries.DIMENSION, dim);
            ServerLevel level = server.getLevel(key);
            if (level != null) return level;
        }
        return (ServerLevel) player.level();
    }
}
