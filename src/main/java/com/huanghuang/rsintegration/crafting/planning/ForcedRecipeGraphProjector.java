package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 将玩家在计划树中选择的配方投影成纯规划图（O(k) 增量覆盖，不复制全量输出表）。
 */
public final class ForcedRecipeGraphProjector {
    private ForcedRecipeGraphProjector() {}

    /** 候选必须是本次规划图中能生产该物品变体的配方，不能只看展示目录。 */
    @Nullable
    public static RecipeNode selectableNode(ImmutableRecipeGraph graph, ResourceLocation recipeId,
                                            @Nullable ResourceLocation preferenceKey) {
        RecipeNode node = graph.recipesById().get(recipeId);
        return node != null && PlanningPreferences.preferenceKey(node.output()).equals(preferenceKey) ? node : null;
    }

    @Nullable
    public static ImmutableRecipeGraph apply(
            ImmutableRecipeGraph graph,
            Map<ResourceLocation, ResourceLocation> forcedRecipes) {
        if (forcedRecipes.isEmpty()) return graph;

        Map<ResourceLocation, List<MaterialRef>> outputsByPreference = null;
        Set<ResourceLocation> inputPreferences = null;
        Map<MaterialRef, List<RecipeNode>> overrides = null;

        for (Map.Entry<ResourceLocation, ResourceLocation> forced : forcedRecipes.entrySet()) {
            ResourceLocation preferenceKey = forced.getKey();
            RecipeNode forcedNode = selectableNode(graph, forced.getValue(), preferenceKey);

            List<MaterialRef> matchingOutputs = null;
            if (forcedNode != null) {
                List<MaterialRef> itemVariants = PlanningLookupCache.outputVariants(graph, forcedNode.output().itemId());
                for (int i = 0, n = itemVariants.size(); i < n; i++) {
                    MaterialRef out = itemVariants.get(i);
                    if (PlanningPreferences.preferenceKey(out).equals(preferenceKey)) {
                        if (matchingOutputs == null) matchingOutputs = new ArrayList<>(1);
                        matchingOutputs.add(out);
                    }
                }
            }
            if (matchingOutputs == null || matchingOutputs.isEmpty()) {
                if (outputsByPreference == null) {
                    outputsByPreference = indexOutputsByPreference(graph);
                }
                matchingOutputs = outputsByPreference.get(preferenceKey);
            }

            if (matchingOutputs == null || matchingOutputs.isEmpty()) {
                if (inputPreferences == null) {
                    inputPreferences = collectInputPreferences(graph);
                }
                if (inputPreferences.contains(preferenceKey)) return null;
                continue;
            }

            if (forcedNode == null) return null;

            boolean applied = false;
            for (MaterialRef output : matchingOutputs) {
                List<RecipeNode> existing = overrides != null && overrides.containsKey(output)
                        ? overrides.get(output)
                        : graph.recipesByOutput().getOrDefault(output, List.of());
                if (!existing.isEmpty() && existing.get(0).recipeId().equals(forcedNode.recipeId())) {
                    applied = true;
                    continue;
                }
                List<RecipeNode> reordered = new ArrayList<>(existing.size() + 1);
                reordered.add(forcedNode);
                for (int i = 0, n = existing.size(); i < n; i++) {
                    RecipeNode candidate = existing.get(i);
                    if (!candidate.recipeId().equals(forcedNode.recipeId())) {
                        reordered.add(candidate);
                    }
                }
                if (overrides == null) overrides = new HashMap<>(4);
                overrides.put(output, List.copyOf(reordered));
                applied = true;
            }
            if (!applied) return null;
        }
        return overrides == null ? graph : graph.withReorderedOutputs(overrides);
    }

    private static Map<ResourceLocation, List<MaterialRef>> indexOutputsByPreference(ImmutableRecipeGraph graph) {
        Map<ResourceLocation, List<MaterialRef>> map = new LinkedHashMap<>();
        for (MaterialRef output : graph.recipesByOutput().keySet()) {
            map.computeIfAbsent(PlanningPreferences.preferenceKey(output), ignored -> new ArrayList<>()).add(output);
        }
        return map;
    }

    private static Set<ResourceLocation> collectInputPreferences(ImmutableRecipeGraph graph) {
        Set<ResourceLocation> set = new HashSet<>();
        for (RecipeNode recipe : graph.recipesById().values()) {
            for (var input : recipe.inputs()) {
                for (MaterialRef alternative : input.alternatives()) {
                    set.add(PlanningPreferences.preferenceKey(alternative));
                }
            }
        }
        return set;
    }

    /** 返回该输出上玩家显式选择的配方；未选择时返回 null。 */
    @Nullable
    public static ResourceLocation forcedRecipeFor(
            MaterialRef output, Map<ResourceLocation, ResourceLocation> forcedRecipes) {
        return forcedRecipes.isEmpty() ? null : forcedRecipes.get(PlanningPreferences.preferenceKey(output));
    }
}
