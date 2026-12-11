package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.Set;

/** 按机器绑定与运行时可用性过滤后的不可变配方图及阻断原因快照。 */
public record BindingAwareGraph(
        ImmutableRecipeGraph graph,
        Set<ResourceLocation> blockedOutputIds,
        boolean hasUnfrozenInputs,
        Map<ImmutableRecipeGraph.MaterialRef, String> blockedMachines
) {
    public BindingAwareGraph(ImmutableRecipeGraph graph, Set<ResourceLocation> blockedOutputIds,
                      boolean hasUnfrozenInputs) {
        this(graph, blockedOutputIds, hasUnfrozenInputs, Map.of());
    }

    public BindingAwareGraph(ImmutableRecipeGraph graph,
                      Set<ResourceLocation> blockedOutputIds) {
        this(graph, blockedOutputIds, false);
    }

    public BindingAwareGraph withGraph(ImmutableRecipeGraph updated, boolean unfrozenInputs) {
        return new BindingAwareGraph(updated, blockedOutputIds, unfrozenInputs, blockedMachines);
    }
}
