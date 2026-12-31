package com.huanghuang.rsintegration.feature.resonance.api;

import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** Registry for optional RS/BD resonance-storage adapters. */
public final class ResonanceStorageResolvers {

    private static final CopyOnWriteArrayList<Resolver> RESOLVERS = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Set<ServerPlayer>> RESOLVING = ThreadLocal.withInitial(
            () -> Collections.newSetFromMap(new IdentityHashMap<>(1)));
    private static volatile EndpointResolver endpointResolver = (endpoint, player) -> List.of();

    private ResonanceStorageResolvers() {}

    public static void registerEndpointResolver(EndpointResolver resolver) {
        if (resolver != null) endpointResolver = resolver;
    }

    public static List<ResonanceStorageView> resolveForEndpoint(@Nullable Object endpoint, ServerPlayer player) {
        return endpointResolver.resolveForEndpoint(endpoint, player);
    }

    @FunctionalInterface
    public interface EndpointResolver {
        List<ResonanceStorageView> resolveForEndpoint(@Nullable Object endpoint, ServerPlayer player);
    }

    public static void register(Resolver resolver) {
        if (resolver != null && !RESOLVERS.contains(resolver)) RESOLVERS.addIfAbsent(resolver);
    }

    public static List<ResonanceStorageView> resolveAll(ServerPlayer player) {
        return resolveAll(player, RESOLVERS);
    }

    static List<ResonanceStorageView> resolveAll(ServerPlayer player, List<Resolver> resolvers) {
        if (player == null || resolvers.isEmpty()) return List.of();
        // 查找共振盘时，Curios 回调可能通过 hasItem 再次查询当前玩家的共振盘。
        Set<ServerPlayer> resolving = RESOLVING.get();
        if (!resolving.add(player)) return List.of();
        try {
            IdentityHashMap<ResonanceStorageView, Boolean> seen = new IdentityHashMap<>();
            List<ResonanceStorageView> result = new ArrayList<>();
            for (Resolver resolver : resolvers) {
                try {
                    ResonanceStorageView view = resolver.resolve(player);
                    if (view != null && seen.put(view, Boolean.TRUE) == null) result.add(view);
                } catch (RuntimeException | LinkageError ignored) {
                    // 单个可选后端故障时，继续解析其他后端。
                }
            }
            return List.copyOf(result);
        } finally {
            resolving.remove(player);
            if (resolving.isEmpty()) RESOLVING.remove();
        }
    }

    @FunctionalInterface
    public interface Resolver {
        @Nullable ResonanceStorageView resolve(ServerPlayer player);
    }
}
