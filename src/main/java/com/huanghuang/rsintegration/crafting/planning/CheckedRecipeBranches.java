package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** 需求树中已满足的配方片段。只有在兼容账本复验成功后才能使用。 */
public final class CheckedRecipeBranches {
    public static final CheckedRecipeBranches EMPTY = new CheckedRecipeBranches(Map.of());
    private static final int MAX_STEPS_PER_BRANCH = 32;
    private static final int MAX_RETAINED_STEPS = 2_048;

    public record Step(ResourceLocation recipeId, long batches, MaterialRef output) {
        public PlannedStep planned() {
            return new PlannedStep(recipeId, batches);
        }
    }

    private record Key(ResourceLocation recipe, long batches) {}

    private final Map<Key, List<Step>> branches;

    private CheckedRecipeBranches(Map<Key, List<Step>> branches) {
        this.branches = Map.copyOf(branches);
    }

    public List<Step> stepsFor(ResourceLocation recipe, long batches) {
        if (branches.isEmpty()) return List.of();
        return branches.getOrDefault(new Key(recipe, batches), List.of());
    }

    /** 离线回放使用替身物品，片段的产物身份也必须转换到同一本账。 */
    public CheckedRecipeBranches mapOutputs(UnaryOperator<MaterialRef> map) {
        if (branches.isEmpty()) return this;
        var mapped = new LinkedHashMap<Key, List<Step>>();
        branches.forEach((key, steps) -> mapped.put(key, steps.stream()
                .map(step -> new Step(step.recipeId(), step.batches(), map.apply(step.output()))).toList()));
        return new CheckedRecipeBranches(mapped);
    }

    static final class Builder {
        private final Map<Key, List<Step>> branches = new LinkedHashMap<>();
        private int retainedSteps;

        void remember(List<Step> settled, int start) {
            int length = settled.size() - start;
            if (length <= 0 || length > MAX_STEPS_PER_BRANCH || retainedSteps + length > MAX_RETAINED_STEPS) return;
            Step last = settled.get(settled.size() - 1);
            var key = new Key(last.recipeId(), last.batches());
            if (branches.putIfAbsent(key, List.copyOf(settled.subList(start, settled.size()))) == null) {
                retainedSteps += length;
            }
        }

        CheckedRecipeBranches build() {
            return branches.isEmpty() ? EMPTY : new CheckedRecipeBranches(branches);
        }
    }
}
