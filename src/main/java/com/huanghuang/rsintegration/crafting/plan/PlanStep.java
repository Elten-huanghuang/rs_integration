package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.support.RuntimeStackIdentity;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;

/**
 * One intermediate crafting step in a plan.
 *
 * @param recipeWidth         grid columns for shaped recipes, 0 = linear layout
 * @param recipeHeight        grid rows for shaped recipes, 0 = linear layout
 * @param alternativeModTypes mod type id for each entry in {@code alternatives} (parallel list)
 */
public record PlanStep(
        ResourceLocation recipeId,
        ItemStack output,
        long batches,
        List<ItemStack> inputs,
        List<ResourceLocation> alternatives,
        @Nullable ModType modType,
        int depth,
        boolean hasOrSiblings,
        int recipeWidth,
        int recipeHeight,
        List<String> alternativeModTypes,
        List<DemandRole> inputRoles,
        boolean inferMode,
        @Nullable ParallelPlan parallelPlan,
        @Nullable List<TraceInput> traceInputs
) {
    /** 无图预览也要区分实物、报价、明确缺料和未完成的诊断。 */
    public enum TraceSource { UNKNOWN, PRODUCER, STOCK, EXTENSION, MISSING, PENDING }

    public record TraceInput(ItemStack material, long quantity, DemandRole role, int producer,
                             TraceSource source, @Nullable ResourceLocation extensionId) {
        public TraceInput(ItemStack material, long quantity, DemandRole role, int producer) {
            this(material, quantity, role, producer,
                    producer < 0 ? TraceSource.UNKNOWN : TraceSource.PRODUCER, null);
        }

        public TraceInput {
            material = material.copyWithCount(1);
            if (quantity <= 0 || producer < -1 || source == null
                    || (producer >= 0) != (source == TraceSource.PRODUCER)
                    || (extensionId != null) != (source == TraceSource.EXTENSION))
                throw new IllegalArgumentException("无效的预览需求");
        }
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives, @Nullable ModType modType,
                    int depth, boolean hasOrSiblings, int recipeWidth, int recipeHeight,
                    List<String> alternativeModTypes, List<DemandRole> inputRoles, boolean inferMode,
                    @Nullable ParallelPlan parallelPlan) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings, recipeWidth,
                recipeHeight, alternativeModTypes, inputRoles, inferMode, parallelPlan, null);
    }

    public PlanStep withTraceInputs(List<TraceInput> trace) {
        return new PlanStep(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                recipeWidth, recipeHeight, alternativeModTypes, inputRoles, inferMode, parallelPlan, trace);
    }

    public boolean hasExtensionInputs() {
        return traceInputs != null && traceInputs.stream().anyMatch(input -> input.extensionId() != null);
    }

    public PlanStep {
        traceInputs = traceInputs == null ? null : List.copyOf(traceInputs);
        inputs = List.copyOf(inputs);
        alternatives = List.copyOf(alternatives);
        alternativeModTypes = List.copyOf(alternativeModTypes);
        inputRoles = inputRoles.isEmpty() && !inputs.isEmpty()
                ? Collections.nCopies(inputs.size(), DemandRole.CONSUMED)
                : List.copyOf(inputRoles);
        if (inputRoles.size() != inputs.size()) {
            throw new IllegalArgumentException("inputRoles must align with inputs");
        }
    }

    /** 兼容旧调用：没有并行分派快照，也不是推断配方。 */
    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType, int depth, boolean hasOrSiblings,
                    int recipeWidth, int recipeHeight, List<String> alternativeModTypes,
                    List<DemandRole> inputRoles) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                recipeWidth, recipeHeight, alternativeModTypes, inputRoles, false, null);
    }

    /** 兼容旧调用：有并行快照但没有推断标记。 */
    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType, int depth, boolean hasOrSiblings,
                    int recipeWidth, int recipeHeight, List<String> alternativeModTypes,
                    List<DemandRole> inputRoles, @Nullable ParallelPlan parallelPlan) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                recipeWidth, recipeHeight, alternativeModTypes, inputRoles, false, parallelPlan);
    }

    public PlanStep withParallelPlan(@Nullable ParallelPlan plan) {
        return new PlanStep(recipeId, output, batches, inputs, alternatives, modType, depth,
                hasOrSiblings, recipeWidth, recipeHeight, alternativeModTypes, inputRoles,
                inferMode, plan, traceInputs);
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType, int depth, boolean hasOrSiblings,
                    int recipeWidth, int recipeHeight, List<String> alternativeModTypes) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                recipeWidth, recipeHeight, alternativeModTypes, Collections.emptyList());
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType, int depth, boolean hasOrSiblings,
                    int recipeWidth, int recipeHeight) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                recipeWidth, recipeHeight, Collections.emptyList(), Collections.emptyList());
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType, int depth, boolean hasOrSiblings) {
        this(recipeId, output, batches, inputs, alternatives, modType, depth, hasOrSiblings,
                0, 0, Collections.emptyList(), Collections.emptyList());
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives,
                    @Nullable ModType modType) {
        this(recipeId, output, batches, inputs, alternatives, modType, 0, false,
                0, 0, Collections.emptyList(), Collections.emptyList());
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs, List<ResourceLocation> alternatives) {
        this(recipeId, output, batches, inputs, alternatives, null, 0, false,
                0, 0, Collections.emptyList(), Collections.emptyList());
    }

    public PlanStep(ResourceLocation recipeId, ItemStack output, long batches,
                    List<ItemStack> inputs) {
        this(recipeId, output, batches, inputs, Collections.emptyList(), null, 0, false,
                0, 0, Collections.emptyList(), Collections.emptyList());
    }

    public long totalInputCount() {
        long n = 0L;
        for (int i = 0; i < inputs.size(); i++) {
            n = SaturatingLongMath.add(n, totalInputCount(i, batches));
        }
        return n;
    }

    public DemandRole inputRole(int index) {
        return index >= 0 && index < inputRoles.size()
                ? inputRoles.get(index) : DemandRole.CONSUMED;
    }

    public long totalInputCount(int index, long executions) {
        if (index < 0 || index >= inputs.size()) return 0L;
        int count = Math.max(0, inputs.get(index).getCount());
        DemandRole role = inputRole(index);
        if (parallelPlan != null && executions == batches) {
            if (role == DemandRole.FUEL) return parallelPlan.fuelItems();
            if (role == DemandRole.CATALYST || role == DemandRole.DURABILITY) {
                return SaturatingLongMath.multiply(count, Math.max(1, parallelPlan.workerCount()));
            }
        }
        if (role == DemandRole.CATALYST
                || role == DemandRole.FUEL
                || role == DemandRole.DURABILITY) return count;
        if (isSelfAmplifying() && RuntimeStackIdentity.equivalentFragments(inputs.get(index), output)) {
            return count;
        }
        return SaturatingLongMath.multiply(count, Math.max(1L, executions));
    }

    private boolean isSelfAmplifying() {
        long selfConsumed = 0L;
        for (int i = 0; i < inputs.size(); i++) {
            DemandRole role = inputRole(i);
            if (role == DemandRole.CATALYST
                    || role == DemandRole.FUEL
                    || role == DemandRole.DURABILITY) continue;
            ItemStack input = inputs.get(i);
            if (RuntimeStackIdentity.equivalentFragments(input, output)) selfConsumed += input.getCount();
        }
        return selfConsumed > 0L && output.getCount() > selfConsumed;
    }

    public long totalOutputCount() {
        return SaturatingLongMath.multiply(output.getCount(), batches);
    }
}
