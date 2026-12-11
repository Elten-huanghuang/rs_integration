package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 汇总机器、魔力、灵魂、仪式和运行时容量前置条件。 */
public final class CraftPlanPrerequisiteInspector {
    private CraftPlanPrerequisiteInspector() {}

    public record Result(
            boolean feasible,
            boolean blockingPrerequisiteFailure,
            List<Component> warnings,
            List<MachineCandidateView> machineCandidates,
            boolean noReadyMachine) {}

    public static Result inspect(
            ServerPlayer player, Recipe<?> recipe, ResourceLocation recipeId,
            int repeatCount, @Nullable CraftStorageEndpoint planningEndpoint,
            @Nullable CraftPlanGraph planGraph, List<PlanStep> steps,
            Map<StackKey, Long> available,
            @Nullable ModType recipeModType, boolean feasible,
            boolean blockingPrerequisiteFailure) {
        List<Component> warnings = new ArrayList<>();
        Map<MagicResourceKind, Long> plannedCosts =
                new EnumMap<>(MagicResourceKind.class);
        if (planGraph != null) {
            for (MagicResourceCost cost : planGraph.magicCosts()) {
                long total = plannedCosts.getOrDefault(cost.kind(), 0L);
                plannedCosts.put(cost.kind(),
                        SaturatingLongMath.add(
                                total, cost.amountPerOperation()));
            }
        }

        var binding = new CraftPrerequisiteChecks.Binding(player, recipe, null, null, planningEndpoint);
        var context = new CraftPrerequisiteChecks.TotalsContext(binding, recipeId, repeatCount,
                steps, available, plannedCosts);
        for (var totals : CraftPrerequisiteChecks.SERVER.totals(context)) {
            warnings.addAll(totals.warnings());
            feasible &= !totals.insufficient();
        }

        var candidates = CraftPrerequisiteChecks.SERVER.candidates(
                recipeModType == null ? null : recipeModType.id(), binding);
        warnings.addAll(candidates.warnings());
        return new Result(feasible && !candidates.noReadyMachine(),
                blockingPrerequisiteFailure || candidates.blocksPreview(), List.copyOf(warnings),
                candidates.candidates(), candidates.noReadyMachine());
    }
}
