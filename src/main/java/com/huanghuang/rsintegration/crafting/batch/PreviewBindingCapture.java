package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.batch.CraftPlanningApplicationService.BindingAwareGraph;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.CaptureBudget;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 在服务器线程分批过滤固定配方，后台只接收已完成的值图。 */
final class PreviewBindingCapture {
    private final ImmutableRecipeGraph graph;
    private final Predicate<RecipeNode> runtimeAvailable;
    private final Predicate<RecipeNode> machineAvailable;
    private final Iterator<Map.Entry<MaterialRef, List<RecipeNode>>> outputs;
    private final Map<MaterialRef, List<RecipeNode>> filtered = new LinkedHashMap<>();
    private final Set<ResourceLocation> blocked = new LinkedHashSet<>();
    private final Map<MaterialRef, String> blockedMachines = new LinkedHashMap<>();
    private Map.Entry<MaterialRef, List<RecipeNode>> output;
    private final List<RecipeNode> usable = new ArrayList<>();
    private int nextCandidate;
    private String blockedMachine;
    private boolean changed;

    PreviewBindingCapture(ImmutableRecipeGraph graph, Predicate<RecipeNode> runtimeAvailable,
                          Predicate<RecipeNode> machineAvailable) {
        this.graph = graph;
        this.runtimeAvailable = runtimeAvailable;
        this.machineAvailable = machineAvailable;
        this.outputs = graph.recipesByOutput().entrySet().iterator();
    }

    boolean advance(BooleanSupplier hasBudget) {
        return advance(hasBudget, null);
    }

    boolean advance(BooleanSupplier hasBudget, @Nullable CaptureBudget budget) {
        while (hasBudget.getAsBoolean()) {
            if (output == null) {
                if (!outputs.hasNext()) return true;
                output = outputs.next();
            }
            List<RecipeNode> candidates = output.getValue();
            if (nextCandidate < candidates.size()) {
                RecipeNode candidate = candidates.get(nextCandidate++);
                if (budget == null) checkCandidate(candidate);
                else budget.runNative(() -> {
                    checkCandidate(candidate);
                    return null;
                });
            } else {
                changed |= usable.size() != candidates.size();
                if (!usable.isEmpty()) filtered.put(output.getKey(), List.copyOf(usable));
                else if (blockedMachine != null) {
                    blocked.add(output.getKey().itemId());
                    blockedMachines.put(output.getKey(), blockedMachine);
                }
                output = null;
                usable.clear();
                nextCandidate = 0;
                blockedMachine = null;
            }
        }
        return false;
    }

    private void checkCandidate(RecipeNode candidate) {
        if (runtimeAvailable.test(candidate)) {
            if (machineAvailable.test(candidate)) usable.add(candidate);
            else if (blockedMachine == null) blockedMachine = candidate.modTypeId();
        }
    }

    BindingAwareGraph result() {
        if (output != null || outputs.hasNext()) throw new IllegalStateException("配方绑定采集尚未完成");
        if (!changed) return new BindingAwareGraph(graph, Set.copyOf(blocked));
        return new BindingAwareGraph(graph.withFilteredOutputs(filtered),
                Set.copyOf(blocked), false, Map.copyOf(blockedMachines));
    }
}
