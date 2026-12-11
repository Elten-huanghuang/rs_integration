package com.huanghuang.rsintegration.crafting.graph;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;

public record CraftNode(
        NodeId id,
        ResourceLocation recipeId,
        String modTypeId,
        @Nullable ResourceLocation recipeTypeId,
        int executions,
        List<ResourceLocation> alternativeIds,
        List<String> alternativeModTypeIds,
        boolean inferMode,
        @Nullable ItemStack syntheticInput,
        @Nullable ItemStack syntheticOutput,
        List<InputDemand> inputs,
        List<OutputDeclaration> outputs,
        List<MagicResourceCost> magicCosts,
        @Nullable PhysicalRun physicalRun
) {
    public CraftNode(NodeId id, ResourceLocation recipeId, String modTypeId,
                     @Nullable ResourceLocation recipeTypeId, int executions,
                     List<ResourceLocation> alternativeIds, List<String> alternativeModTypeIds,
                     boolean inferMode, @Nullable ItemStack syntheticInput, @Nullable ItemStack syntheticOutput,
                     List<InputDemand> inputs, List<OutputDeclaration> outputs, List<MagicResourceCost> magicCosts) {
        this(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds,
                alternativeModTypeIds, inferMode, syntheticInput, syntheticOutput, inputs, outputs, magicCosts, null);
    }

    public CraftNode(NodeId id, ResourceLocation recipeId, String modTypeId,
                     @Nullable ResourceLocation recipeTypeId, int executions,
                     List<ResourceLocation> alternativeIds,
                     List<String> alternativeModTypeIds, boolean inferMode,
                     @Nullable ItemStack syntheticInput, @Nullable ItemStack syntheticOutput,
                     List<InputDemand> inputs, List<OutputDeclaration> outputs) {
        this(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds,
                alternativeModTypeIds, inferMode, syntheticInput, syntheticOutput,
                inputs, outputs, List.of());
    }

    public CraftNode {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(modTypeId, "modTypeId");
        if (executions <= 0) throw new IllegalArgumentException("executions must be positive");
        alternativeIds = List.copyOf(alternativeIds);
        alternativeModTypeIds = List.copyOf(alternativeModTypeIds);
        syntheticInput = copyUnit(syntheticInput);
        syntheticOutput = copyUnit(syntheticOutput);
        inputs = List.copyOf(inputs);
        outputs = List.copyOf(outputs);
        magicCosts = MagicResourceCost.merge(magicCosts);
    }

    private static ItemStack copyUnit(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : stack.copyWithCount(1);
    }

    CraftNode withPhysicalRun(PhysicalRun run) {
        return new CraftNode(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds, alternativeModTypeIds,
                inferMode, syntheticInput, syntheticOutput, inputs, outputs, magicCosts, run);
    }

    /** 顺序边只约束派发，不伪造材料或产物来表达机器内部状态。 */
    public record PhysicalRun(MachineTarget target, @Nullable NodeId previous) {
        public PhysicalRun {
            Objects.requireNonNull(target, "机器目标");
        }
    }

    public record MachineTarget(ResourceLocation dimension, BlockPos position, MachineState state) {
        public MachineTarget {
            Objects.requireNonNull(dimension, "机器维度");
            position = Objects.requireNonNull(position, "机器位置").immutable();
            Objects.requireNonNull(state, "机器状态");
        }
    }

    /** 模组只传递不可变状态值，不能把机器实例或回调放入图。 */
    public interface MachineState {}
}
