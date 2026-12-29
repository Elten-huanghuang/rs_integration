package com.huanghuang.rsintegration.crafting.graph;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;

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
        @Nullable PhysicalRun physicalRun,
        @Nullable PatternLeaf patternLeaf
) {
    public CraftNode(NodeId id, ResourceLocation recipeId, String modTypeId,
                     @Nullable ResourceLocation recipeTypeId, int executions,
                     List<ResourceLocation> alternativeIds, List<String> alternativeModTypeIds,
                     boolean inferMode, @Nullable ItemStack syntheticInput, @Nullable ItemStack syntheticOutput,
                     List<InputDemand> inputs, List<OutputDeclaration> outputs, List<MagicResourceCost> magicCosts,
                     @Nullable PhysicalRun physicalRun) {
        this(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds, alternativeModTypeIds,
                inferMode, syntheticInput, syntheticOutput, inputs, outputs, magicCosts, physicalRun, null);
    }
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
        if (patternLeaf != null) {
            if (!PatternLeaf.NODE_KIND.equals(recipeId) || !PatternLeaf.MOD_TYPE.equals(modTypeId)
                    || recipeTypeId != null || executions != 1 || !inputs.isEmpty() || outputs.size() != 1
                    || !magicCosts.isEmpty() || physicalRun != null || inferMode || syntheticInput != null
                    || !alternativeIds.isEmpty() || !alternativeModTypeIds.isEmpty()) {
                throw new IllegalArgumentException("原生委托不能冒充普通机器配方");
            }
            var output = outputs.get(0);
            if (!output.id().equals(new OutputPortId(id, 0)) || output.kind() != OutputKind.PRIMARY
                    || output.quantity() != patternLeaf.amount() || output.guaranteedMinimum() != patternLeaf.amount()
                    || output.maximumQuantity() != patternLeaf.amount() || output.dynamicIdentity()
                    || syntheticOutput == null || !patternLeaf.target().equals(PatternTarget.of(syntheticOutput))
                    || !output.material().equals(MaterialKey.of(syntheticOutput))) {
                throw new IllegalArgumentException("原生委托与唯一产物端口不一致");
            }
        } else if (PatternLeaf.NODE_KIND.equals(recipeId) || PatternLeaf.MOD_TYPE.equals(modTypeId)) {
            throw new IllegalArgumentException("原生委托不能脱离冻结凭据");
        }
    }

    public static CraftNode nativePattern(NodeId id, PatternLeaf leaf) {
        var target = leaf.target().toStack();
        if (target.isEmpty()) throw new IllegalArgumentException("无法恢复原生委托的精确物品栈");
        var output = OutputDeclaration.item(new OutputPortId(id, 0), MaterialKey.of(target),
                leaf.amount(), OutputKind.PRIMARY);
        return new CraftNode(id, PatternLeaf.NODE_KIND, PatternLeaf.MOD_TYPE, null, 1,
                List.of(), List.of(), false, null, target, List.of(), List.of(output), List.of(), null, leaf);
    }

    public boolean isPatternLeaf() { return patternLeaf != null; }

    /** 只替换同一已冻结目标的原生证书，不改变节点、产物端口或分配。 */
    public CraftNode certifyPattern(PatternLeaf leaf) {
        if (patternLeaf == null || patternLeaf.certified() || !leaf.certified()
                || !patternLeaf.stamp().equals(leaf.stamp()) || !patternLeaf.target().equals(leaf.target())
                || patternLeaf.amount() != leaf.amount()) throw new IllegalArgumentException("原生委托证书不匹配");
        return new CraftNode(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds,
                alternativeModTypeIds, inferMode, syntheticInput, syntheticOutput, inputs, outputs,
                magicCosts, physicalRun, leaf);
    }

    private static ItemStack copyUnit(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : stack.copyWithCount(1);
    }

    CraftNode withPhysicalRun(PhysicalRun run) {
        return new CraftNode(id, recipeId, modTypeId, recipeTypeId, executions, alternativeIds, alternativeModTypeIds,
                inferMode, syntheticInput, syntheticOutput, inputs, outputs, magicCosts, run, patternLeaf);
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
