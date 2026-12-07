package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

/** 每个物理批次拥有独立的投入、产物与账本结算边界。 */
public final class BatchedTerminalGraphComposer {
    private BatchedTerminalGraphComposer() {}

    public static CraftPlanGraph compose(CraftPlanGraph base, ResolutionStep terminal,
                                         List<TerminalGraphComposer.TerminalOutput> outputs,
                                         int batchLimit, int maxNodes, IntFunction<long[]> batchInputs) {
        if (batchLimit < 1 || terminal.productionTarget() != null || base.rootDemands().isEmpty()
                || !base.unresolvedDemands().isEmpty()
                || base.rootDemands().stream().anyMatch(root -> root.unresolvedQuantity() != 0
                        || root.role() != DemandRole.CONSUMED)
                || outputs.stream().anyMatch(output -> output.sourceInputIndex() != null)) {
            throw new IllegalArgumentException("终端无法按独立物理批次回放");
        }
        if ((long) base.nodes().size() + 1 + (terminal.executions() - 1) / batchLimit > maxNodes) {
            throw new IllegalArgumentException("终端物理批次超出计划节点上限");
        }
        CraftPlanValidator.validate(base);
        var supplies = base.rootDemands().stream().map(root -> new ArrayDeque<>(root.allocations())).toList();
        var nodes = new ArrayList<>(base.nodes());
        var order = new ArrayList<>(base.topologicalOrder());
        var allocations = new ArrayList<>(base.allocations());
        var results = new ArrayList<RootDemand>();
        int nextNode = nodes.stream().mapToInt(node -> node.id().value()).max().orElse(-1) + 1;
        long nextAllocation = allocations.stream().mapToLong(allocation -> allocation.id().value()).max().orElse(-1L) + 1;
        for (int remaining = terminal.executions(); remaining > 0;) {
            int size = Math.min(remaining, batchLimit);
            long[] requested = batchInputs.apply(size);
            if (requested.length != supplies.size()) throw new IllegalArgumentException("终端材料槽数不一致");
            var roots = new ArrayList<RootDemand>();
            for (int slot = 0; slot < requested.length; slot++) {
                var supply = supplies.get(slot);
                for (long needed = requested[slot]; needed > 0;) {
                    RootAllocation stock = supply.pollFirst();
                    if (stock == null) throw new IllegalArgumentException("物理批次材料不足");
                    long taken = Math.min(needed, stock.quantity());
                    var item = stock.material().toStack(1);
                    roots.add(new RootDemand(StrictNBTIngredient.of(item), taken, 0L, item,
                            List.of(new RootAllocation(stock.source(), stock.material(), taken)),
                            DemandRole.CONSUMED, MachineSlotBinding.WHOLE_BATCH));
                    if (taken < stock.quantity()) supply.addFirst(new RootAllocation(
                            stock.source(), stock.material(), stock.quantity() - taken));
                    needed -= taken;
                }
            }
            var stage = new ResolutionStep(terminal.recipeId(), terminal.modType(), terminal.recipeTypeId(),
                    terminal.alternativeIds(), terminal.alternativeModTypes(), terminal.inferMode(), size,
                    terminal.syntheticInput(), terminal.syntheticOutput(), null, terminal.magicCosts());
            var appended = TerminalGraphComposer.append(new NodeId(nextNode++), nextAllocation, roots,
                    stage, outputs, allocations);
            if (appended.primary() == null) throw new IllegalArgumentException("物理批次缺少主产物");
            nodes.add(appended.node());
            order.add(appended.node().id());
            results.add(TerminalGraphComposer.outputRoot(appended.primary()));
            nextAllocation = appended.nextAllocationId();
            remaining -= size;
        }
        if (supplies.stream().anyMatch(supply -> !supply.isEmpty())) {
            throw new IllegalArgumentException("物理批次未分配所有计划材料");
        }
        var graph = new CraftPlanGraph(base.version(), nodes, allocations, results,
                List.of(), order, base.planningRevision());
        CraftPlanValidator.validate(graph);
        return graph;
    }
}
