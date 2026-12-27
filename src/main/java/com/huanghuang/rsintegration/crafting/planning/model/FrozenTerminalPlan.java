package com.huanghuang.rsintegration.crafting.planning.model;

import com.huanghuang.rsintegration.crafting.graph.BatchedTerminalGraphComposer;
import com.huanghuang.rsintegration.crafting.graph.CraftNode.MachineTarget;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer.TerminalOutput;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 请求内按炉次冻结的输入与机器指纹。后台仅使用输入谓词，不读取机器。 */
public record FrozenTerminalPlan(List<IngredientRef> roots, List<Run> runs) {
    public FrozenTerminalPlan {
        roots = List.copyOf(roots);
        runs = List.copyOf(runs);
        if (runs.isEmpty() || runs.stream().mapToLong(Run::slots).sum() != roots.size()) {
            throw new IllegalArgumentException("冻结机器炉次与材料端口数量不一致");
        }
    }

    /** 外部燃料是先冻结的现货份额，不能被上游配方再从同一个物理池花掉。 */
    public Map<StackKey, Long> availableAfterFuel(Map<StackKey, Long> original) {
        var available = new HashMap<>(original);
        for (var run : runs) {
            for (var fuel : run.fuel()) {
                long remaining = available.getOrDefault(fuel.key(), 0L) - fuel.quantity();
                if (remaining < 0L) throw new CaptureFailure(CaptureFailure.Reason.INSUFFICIENT_FUEL);
                if (remaining == 0L) available.remove(fuel.key());
                else available.put(fuel.key(), remaining);
            }
        }
        return Map.copyOf(available);
    }

    public CraftPlanGraph compose(CraftPlanGraph prefix, ResolutionStep terminal,
                                  List<TerminalOutput> outputs, int maxNodes) {
        if (prefix.rootDemands().size() != roots.size()) {
            throw new IllegalArgumentException("已求解图与冻结机器材料端口不一致");
        }
        var batches = new ArrayList<BatchedTerminalGraphComposer.Batch>();
        var demands = new ArrayList<>(prefix.rootDemands());
        int totalPorts = roots.size();
        for (var run : runs) totalPorts = Math.addExact(totalPorts, run.fuel().size());
        int main = 0;
        for (var run : runs) {
            // 不重排供料或校验顺序。每炉仅引用自己的主料端口及随后追加的外部燃料。
            var counts = new long[run.slots() + run.fuel().size()];
            var slots = new int[counts.length];
            for (int slot = 0; slot < run.slots(); slot++, main++) {
                slots[slot] = main;
                counts[slot] = roots.get(main).count();
            }
            int local = run.slots();
            for (var fuel : run.fuel()) {
                var material = new MaterialKey(fuel.key().item(), fuel.key().tag());
                var stack = material.toStack(1);
                slots[local] = demands.size();
                counts[local++] = fuel.quantity();
                demands.add(new RootDemand(StrictNBTIngredient.of(stack), fuel.quantity(), 0L, stack,
                        List.of(new RootAllocation(new MaterialSource.InitialPool(material), material, fuel.quantity()))));
            }
            batches.add(new BatchedTerminalGraphComposer.Batch(run.operations(), totalPorts, slots, counts, run.target()));
        }
        var funded = new CraftPlanGraph(prefix.version(), prefix.nodes(), prefix.allocations(), demands,
                prefix.unresolvedDemands(), prefix.topologicalOrder(), prefix.planningRevision());
        return BatchedTerminalGraphComposer.compose(funded, terminal, outputs, batches, maxNodes);
    }

    public record Run(int operations, int slots, List<Fuel> fuel, MachineTarget target) {
        public Run {
            if (operations <= 0 || slots <= 0) {
                throw new IllegalArgumentException("无效的冻结机器炉次");
            }
            fuel = List.copyOf(fuel);
            Objects.requireNonNull(target, "冻结机器");
        }
    }

    public record Fuel(StackKey key, int quantity) {
        public Fuel {
            if (quantity <= 0) throw new IllegalArgumentException("燃料实物数量必须为正数");
            Objects.requireNonNull(key, "精确燃料身份");
        }
    }

    public static final class CaptureFailure extends IllegalArgumentException {
        public enum Reason { NO_MACHINE, INSUFFICIENT_FUEL, LIMIT, UNSUPPORTED }
        private final Reason reason;
        public CaptureFailure(Reason reason) { this.reason = reason; }
        public Reason reason() { return reason; }
    }
}
