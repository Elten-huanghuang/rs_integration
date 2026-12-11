package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;

import com.huanghuang.rsintegration.crafting.model.OutputKind;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;

/** 将已解析的材料前缀接到可执行终端。 */
public final class TerminalGraphComposer {

    private TerminalGraphComposer() {}

    public record TerminalOutput(
            MaterialKey material,
            int perOperation,
            int minimumPerOperation,
            int maximumPerOperation,
            OutputKind kind,
            OutputProbability probability,
            boolean dynamicIdentity,
            @Nullable Integer sourceInputIndex,
            IntegrationResourceKey resource
    ) {
        public TerminalOutput {
            if (material == null || maximumPerOperation <= 0) {
                throw new IllegalArgumentException("terminal output must be non-empty");
            }
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(probability, "probability");
            Objects.requireNonNull(resource, "resource");
            if (perOperation < 0
                    || minimumPerOperation < 0
                    || maximumPerOperation < minimumPerOperation
                    || perOperation < minimumPerOperation
                    || perOperation > maximumPerOperation) {
                throw new IllegalArgumentException(
                        "invalid terminal output range");
            }
            if (sourceInputIndex != null && sourceInputIndex < 0) {
                throw new IllegalArgumentException(
                        "invalid source input index");
            }
        }

        public static TerminalOutput item(
                MaterialKey material,
                int perOperation,
                OutputKind kind,
                OutputProbability probability,
                boolean dynamicIdentity
        ) {
            return new TerminalOutput(
                    material,
                    perOperation,
                    probability.isGuaranteed() ? perOperation : 0,
                    perOperation,
                    kind,
                    probability,
                    dynamicIdentity,
                    null,
                    itemResource(material)
            );
        }

        public static TerminalOutput item(
                MaterialKey material,
                int perOperation,
                OutputKind kind
        ) {
            return item(material, perOperation, kind,
                    OutputProbability.guaranteed(), false);
        }

        public static TerminalOutput item(
                MaterialKey material,
                int perOperation,
                int minimumPerOperation,
                int maximumPerOperation,
                OutputKind kind,
                OutputProbability probability,
                boolean dynamicIdentity,
                @Nullable Integer sourceInputIndex
        ) {
            return new TerminalOutput(
                    material,
                    perOperation,
                    minimumPerOperation,
                    maximumPerOperation,
                    kind,
                    probability,
                    dynamicIdentity,
                    sourceInputIndex,
                    itemResource(material)
            );
        }

        private static IntegrationResourceKey itemResource(
                MaterialKey material
        ) {
            return IntegrationResourceKey.item(
                    material.toStack(1));
        }
    }

    public static CraftPlanGraph compose(CraftPlanGraph base,
                                         ResolutionStep terminalStep,
                                         List<TerminalOutput> terminalOutputs) {
        return compose(base, terminalStep, terminalOutputs, false);
    }

    /**
     * 只向机器投料的终端不声明世界产物；所需输入也可能已全部在机器中。
     * 执行时仍由委托重新校验机器库存，不能凭空视作完成合成。
     */
    public static CraftPlanGraph composePreparation(
            CraftPlanGraph base, ResolutionStep terminalStep) {
        return compose(base, terminalStep, List.of(), true);
    }

    private static CraftPlanGraph compose(CraftPlanGraph base,
                                          ResolutionStep terminalStep,
                                          List<TerminalOutput> terminalOutputs,
                                          boolean preparationOnly) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(terminalStep, "terminalStep");
        Objects.requireNonNull(terminalOutputs, "terminalOutputs");
        CraftPlanValidator.validate(base);
        if (!preparationOnly && (terminalOutputs.isEmpty()
                || terminalOutputs.stream().noneMatch(output -> output.kind() == OutputKind.PRIMARY))) {
            throw new IllegalArgumentException("terminal output must include a primary output");
        }
        if (!base.unresolvedDemands().isEmpty()
                || base.rootDemands().stream().anyMatch(root -> root.unresolvedQuantity() > 0)) {
            throw new IllegalArgumentException("terminal input graph is unresolved");
        }
        boolean hasSyntheticInput = terminalStep.syntheticInput() != null
                && !terminalStep.syntheticInput().isEmpty();
        if (base.rootDemands().isEmpty() && !hasSyntheticInput && !terminalStep.inferMode()
                && !preparationOnly) {
            throw new IllegalArgumentException("terminal input graph has no static inputs");
        }

        int nextNodeValue = base.nodes().stream()
                .mapToInt(node -> node.id().value()).max().orElse(-1) + 1;
        long nextAllocationValue = base.allocations().stream()
                .mapToLong(allocation -> allocation.id().value()).max().orElse(-1L) + 1L;
        List<MaterialAllocation> allocations = new ArrayList<>(base.allocations());
        AppendedTerminal appended = append(new NodeId(nextNodeValue), nextAllocationValue,
                base.rootDemands(), terminalStep, terminalOutputs, allocations);
        List<CraftNode> nodes = new ArrayList<>(base.nodes());
        nodes.add(appended.node());
        List<NodeId> order = new ArrayList<>(base.topologicalOrder());
        order.add(appended.node().id());
        List<RootDemand> finalDemands = appended.primary() == null
                ? List.of() : List.of(outputRoot(appended.primary()));
        CraftPlanGraph result = new CraftPlanGraph(base.version(), nodes, allocations,
                finalDemands, List.of(), order, base.planningRevision());
        CraftPlanValidator.validate(result);
        return result;
    }

    static AppendedTerminal append(NodeId terminalId, long nextAllocationValue,
                                   List<RootDemand> roots, ResolutionStep terminalStep,
                                   List<TerminalOutput> terminalOutputs, List<MaterialAllocation> allocations) {
        List<InputDemand> inputs = new ArrayList<>(roots.size());
        for (int index = 0; index < roots.size(); index++) {
            RootDemand root = roots.get(index);
            InputPortId inputId = new InputPortId(terminalId, index);
            inputs.add(new InputDemand(inputId, root.ingredient(), root.quantity(),
                    InputConsumption.fromDemandRole(root.role()), root.displayHint(), root.slotBinding()));
            for (RootAllocation rootAllocation : root.allocations()) {
                allocations.add(new MaterialAllocation(new AllocationId(nextAllocationValue++),
                        inputId, rootAllocation.source(), rootAllocation.material(),
                        rootAllocation.quantity()));
            }
        }

        List<OutputDeclaration> outputs = new ArrayList<>(terminalOutputs.size());
        OutputDeclaration primary = null;
        for (int index = 0; index < terminalOutputs.size(); index++) {
            TerminalOutput output = terminalOutputs.get(index);
            long expectedTotal = Math.multiplyExact(
                    (long) output.perOperation(), terminalStep.executions());
            long minimumTotal = Math.multiplyExact(
                    (long) output.minimumPerOperation(),
                    terminalStep.executions()
            );
            long maximumTotal = Math.multiplyExact(
                    (long) output.maximumPerOperation(),
                    terminalStep.executions()
            );
            boolean targeted = output.kind() == OutputKind.PRIMARY
                    && terminalStep.productionTarget() != null;
            if (targeted) {
                // productionTarget 已是整单数量，不能再乘执行次数。
                expectedTotal = terminalStep.productionTarget().quantity();
                minimumTotal = Math.min(minimumTotal, expectedTotal);
                maximumTotal = Math.max(maximumTotal, expectedTotal);
            }
            InputPortId sourceInput = null;
            if (output.sourceInputIndex() != null) {
                if (output.sourceInputIndex() >= inputs.size()) {
                    throw new IllegalArgumentException(
                            "terminal output source input is out of range");
                }
                sourceInput = inputs.get(output.sourceInputIndex()).id();
            }
            OutputDeclaration declaration = new OutputDeclaration(
                    new OutputPortId(terminalId, index),
                    output.material(),
                    expectedTotal,
                    output.kind(),
                    minimumTotal,
                    maximumTotal,
                    output.probability(),
                    output.dynamicIdentity(),
                    sourceInput,
                    output.resource(),
                    targeted
            );
            outputs.add(declaration);
            if (primary == null && output.kind() == OutputKind.PRIMARY) primary = declaration;
        }
        CraftNode terminal = new CraftNode(terminalId, terminalStep.recipeId(),
                terminalStep.modType().id(), terminalStep.recipeTypeId(), terminalStep.executions(),
                terminalStep.alternativeIds(), terminalStep.alternativeModTypes(),
                terminalStep.inferMode(), terminalStep.syntheticInput(), terminalStep.syntheticOutput(),
                inputs, outputs, terminalStep.magicCosts());

        return new AppendedTerminal(terminal, primary, nextAllocationValue);
    }

    static RootDemand outputRoot(OutputDeclaration output) {
        ItemStack display = output.material().toStack(SaturatingLongMath.clampToInt(output.quantity()));
        return new RootDemand(Ingredient.of(display), output.quantity(), 0L, display,
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(output.id()),
                        output.material(), output.quantity())), DemandRole.CONSUMED);
    }

    record AppendedTerminal(CraftNode node, @Nullable OutputDeclaration primary, long nextAllocationId) {}
}
