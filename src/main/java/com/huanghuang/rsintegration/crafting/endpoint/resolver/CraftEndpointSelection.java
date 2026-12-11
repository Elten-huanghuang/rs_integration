package com.huanghuang.rsintegration.crafting.endpoint.resolver;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;

import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 为合成选择绑定端点及当前或默认库存端点。 */
public final class CraftEndpointSelection {
    private CraftEndpointSelection() {}

    /** 优先解析机器绑定的存储端点，其次取玩家当前/默认端点。 */
    public static Optional<CraftStorageEndpoint> resolveEndpointForCraft(
            ServerPlayer player, @Nullable ResourceKey<Level> altarDim,
            @Nullable BlockPos altarPos) {
        List<CraftStorageEndpoint> candidates = resolveEndpointCandidatesForCraft(
                player, altarDim, altarPos);
        return candidates.isEmpty() ? Optional.empty() : Optional.of(candidates.get(0));
    }

    /** 机器绑定优先，当前终端/默认存储作为后备。 */
    public static List<CraftStorageEndpoint> resolveEndpointCandidatesForCraft(
            ServerPlayer player, @Nullable ResourceKey<Level> altarDim,
            @Nullable BlockPos altarPos) {
        List<CraftStorageEndpoint> endpoints = new ArrayList<>(2);
        CraftStorageEndpoints.resolveBinding(player, altarDim, altarPos)
                .ifPresent(endpoints::add);
        StorageRestockSupport.resolve(player).ifPresent(candidate -> {
            String candidateId = candidate.session().reference().networkId();
            String candidateBackend = candidate.session().reference().backendId().value();
            boolean duplicate = endpoints.stream().anyMatch(existing ->
                    candidateBackend.equals(existing.session().reference().backendId().value())
                            && candidateId.equals(existing.session().reference().networkId()));
            if (!duplicate) endpoints.add(candidate);
        });
        return List.copyOf(endpoints);
    }
}
