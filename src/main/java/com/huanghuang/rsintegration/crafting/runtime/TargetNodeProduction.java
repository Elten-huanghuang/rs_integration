package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.SupplementalPlanningPort.MissingPort;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 保留本节点获配的原始份额；每次只交给机器一轮，其余份额不能冒充重试的新库存。 */
public final class TargetNodeProduction {
    public record Round(List<MaterialBroker.Request> assigned, List<MissingPort> missing) {}
    private final List<Slot> slots = new ArrayList<>();
    private final NodeOutputAccumulator outputs;
    private final List<OutputDeclaration> guarantees;
    private final int executions;
    public final OutputPortId targetPort;
    public final ProbabilisticProduction progress;
    private Round pending;

    public TargetNodeProduction(CraftNode node, OutputDeclaration target, int limit, List<MaterialAllocation> allocations) {
        outputs = new NodeOutputAccumulator(node.outputs());
        guarantees = node.outputs().stream().filter(o -> o.guaranteedMinimum() > 0
                && o.kind() != OutputKind.DYNAMIC).toList();
        executions = node.executions();
        targetPort = target.id();
        progress = new ProbabilisticProduction(ProductionTarget.of(target.resource(), target.quantity()), limit);
        for (InputDemand input : node.inputs()) {
            var lots = allocations.stream().filter(a -> a.consumer().equals(input.id())).toList();
            slots.add(new Slot(input, lots, node.executions()));
        }
    }

    public void attach(CraftNodeRuntime runtime) {
        runtime.attachOutputs(outputs);
        Map<OutputPortId, Long> required = new LinkedHashMap<>();
        for (OutputDeclaration output : guarantees) {
            long total = output.guaranteedMinimum();
            long published = outputs.publishedQuantity(output.id());
            // 每轮只验收到期的必出份额，整批义务已满足的端口无需再次发布。
            long increment = Math.min(Math.max(0L, total - published), 1L + (total - 1L) / executions);
            required.put(output.id(), published + increment);
        }
        runtime.targetCompletion(targetPort, progress, required);
    }

    public Round pending() { return pending; }
    public void admittedRound() { pending = null; }

    public Round next() {
        List<MaterialBroker.Request> assigned = new ArrayList<>();
        List<MissingPort> missing = new ArrayList<>();
        for (Slot slot : slots) slot.take(assigned, missing);
        return pending = new Round(List.copyOf(assigned), List.copyOf(missing));
    }

    private static final class Slot {
        public final InputDemand input;
        public final List<MaterialAllocation> lots;
        public final long perAttempt;
        public int index;
        public long used;

        public Slot(InputDemand input, List<MaterialAllocation> lots, int executions) {
            this.input = input;
            this.lots = lots;
            this.perAttempt = input.role() == DemandRole.CATALYST ? input.quantity()
                    : 1L + (input.quantity() - 1L) / executions;
        }

        public void take(List<MaterialBroker.Request> assigned, List<MissingPort> missing) {
            long needed = perAttempt;
            while (needed > 0 && index < lots.size()) {
                MaterialAllocation lot = lots.get(index);
                long take = Math.min(needed, lot.quantity() - used);
                assigned.add(new MaterialBroker.Request(lot.source(), lot.material(), take));
                needed -= take;
                used += take;
                if (used == lot.quantity()) { index++; used = 0; }
            }
            if (needed > 0) {
                var predicate = input.slotBinding() == null ? input.ingredient()
                        : StrictNBTIngredient.of(input.displayHint());
                missing.add(new MissingPort(new IngredientSpec(predicate, Math.toIntExact(needed),
                        input.consumption()), input.slotBinding()));
            }
        }
    }
}
