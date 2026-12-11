package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Server-thread boundary for constructing planning inputs. No world or mod objects escape here. */
public final class PlanningSnapshotFactory {
    private PlanningSnapshotFactory() {}

    public static PlanningSnapshot capture(UUID playerId,
                                            long requestGeneration,
                                            ResourceLocation recipeId,
                                            Map<StackKey, Long> availableItems,
                                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                            ImmutableRecipeGraph recipeGraph,
                                            String networkFingerprint,
                                            String bindingFingerprint,
                                            Set<ResourceLocation> bindingBlockedOutputIds,
                                            boolean mainThreadOnly) {
        return capture(playerId, requestGeneration, recipeId, availableItems, forcedRecipes,
                recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, PlanningPreferences.empty());
    }

    public static PlanningSnapshot capture(UUID playerId,
                                            long requestGeneration,
                                            ResourceLocation recipeId,
                                            Map<StackKey, Long> availableItems,
                                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                            ImmutableRecipeGraph recipeGraph,
                                            String networkFingerprint,
                                            String bindingFingerprint,
                                            Set<ResourceLocation> bindingBlockedOutputIds,
                                            boolean mainThreadOnly,
                                            PlanningPreferences preferences) {
        return new PlanningSnapshot(playerId, requestGeneration,
                CraftPlanningRevision.current(), recipeId, availableItems,
                forcedRecipes, recipeGraph,
                networkFingerprint, bindingFingerprint, bindingBlockedOutputIds, mainThreadOnly,
                preferences);
    }

    public static PlanningSnapshot capture(UUID playerId,
                                            long requestGeneration,
                                            ResourceLocation recipeId,
                                            Map<StackKey, Long> availableItems,
                                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                            ImmutableRecipeGraph recipeGraph,
                                            String networkFingerprint,
                                            String bindingFingerprint,
                                            boolean mainThreadOnly) {
        return capture(playerId, requestGeneration, recipeId, availableItems,
                forcedRecipes, recipeGraph,
                networkFingerprint, bindingFingerprint, Set.of(), mainThreadOnly,
                PlanningPreferences.empty());
    }
}
