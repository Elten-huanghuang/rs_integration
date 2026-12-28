package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.function.IntFunction;

/** 每个物理批次拥有独立的投入、产物与账本结算边界。 */
public final class BatchedTerminalGraphComposer {
    private BatchedTerminalGraphComposer() {}

    public static CraftPlanGraph compose(CraftPlanGraph base, ResolutionStep terminal,
                                         List<TerminalGraphComposer.TerminalOutput> outputs,
                                         int batchLimit, int maxNodes, IntFunction<long[]> batchInputs) {
        if (batchLimit < 1 || (long) base.nodes().size() + 1 + (terminal.executions() - 1) / batchLimit > maxNodes) {
            throw new IllegalArgumentException("终端物理批次超出计划节点上限");
        }
        var batches = new ArrayList<Batch>();
        for (int remaining = terminal.executions(); remaining > 0;) {
            int size = Math.min(remaining, batchLimit);
            batches.add(new Batch(size, batchInputs.apply(size), null));
            remaining -= size;
        }
        return compose(base, terminal, outputs, batches, maxNodes);
    }

    public static CraftPlanGraph compose(CraftPlanGraph base, ResolutionStep terminal,
                                         List<TerminalGraphComposer.TerminalOutput> outputs,
                                         List<Batch> batches, int maxNodes) {
        if (terminal.productionTarget() != null || base.rootDemands().isEmpty()
                || !base.unresolvedDemands().isEmpty()
                || base.rootDemands().stream().anyMatch(root -> root.unresolvedQuantity() != 0
                        || root.role() != DemandRole.CONSUMED)
                || outputs.stream().anyMatch(output -> output.sourceInputIndex() != null)) {
            throw new IllegalArgumentException("终端无法按独立物理批次回放");
        }
        if ((long) base.nodes().size() + batches.size() > maxNodes) {
            throw new IllegalArgumentException("终端物理批次超出计划节点上限");
        }
        if (batches.stream().mapToLong(Batch::operations).sum() != terminal.executions()) {
            throw new IllegalArgumentException("物理批次执行总量与终端需求不符");
        }
        CraftPlanValidator.validate(base);
        var supplies = base.rootDemands().stream().map(root -> new ArrayDeque<>(root.allocations())).toList();
        var nodes = new ArrayList<>(base.nodes());
        var order = new ArrayList<>(base.topologicalOrder());
        var allocations = new ArrayList<>(base.allocations());
        var results = new ArrayList<RootDemand>();
        int nextNode = nodes.stream().mapToInt(node -> node.id().value()).max().orElse(-1) + 1;
        long nextAllocation = allocations.stream().mapToLong(allocation -> allocation.id().value()).max().orElse(-1L) + 1;
        var previousByMachine = new HashMap<MachineLocation, NodeId>();
        for (var batch : batches) {
            long[] requested = batch.inputs;
            if (batch.totalSlots() != supplies.size()) throw new IllegalArgumentException("终端材料槽数不一致");
            var roots = new ArrayList<RootDemand>();
            for (int slot = 0; slot < requested.length; slot++) {
                if (requested[slot] == 0L) continue;
                var supply = supplies.get(batch.sourceSlot(slot));
                var frozenSlot = batch.target() == null ? null : new ArrayList<RootAllocation>();
                for (long needed = requested[slot]; needed > 0;) {
                    RootAllocation stock = supply.pollFirst();
                    if (stock == null) throw new IllegalArgumentException("物理批次材料不足");
                    long taken = Math.min(needed, stock.quantity());
                    var item = stock.material().toStack(1);
                    var portion = new RootAllocation(stock.source(), stock.material(), taken);
                    if (frozenSlot != null) frozenSlot.add(portion);
                    else roots.add(new RootDemand(StrictNBTIngredient.of(item), taken, 0L, item,
                            List.of(portion), DemandRole.CONSUMED, MachineSlotBinding.WHOLE_BATCH));
                    if (taken < stock.quantity()) supply.addFirst(new RootAllocation(
                            stock.source(), stock.material(), stock.quantity() - taken));
                    needed -= taken;
                }
                if (frozenSlot != null) {
                    var material = frozenSlot.get(0).material();
                    if (frozenSlot.stream().anyMatch(part -> !part.material().equals(material))) {
                        throw new IllegalArgumentException("冻结机器槽位含不同材料变体");
                    }
                    var item = material.toStack(1);
                    roots.add(new RootDemand(StrictNBTIngredient.of(item), requested[slot], 0L, item,
                            frozenSlot, DemandRole.CONSUMED, MachineSlotBinding.WHOLE_BATCH));
                }
            }
            var stage = new ResolutionStep(terminal.recipeId(), terminal.modType(), terminal.recipeTypeId(),
                    terminal.alternativeIds(), terminal.alternativeModTypes(), terminal.inferMode(), batch.operations(),
                    terminal.syntheticInput(), terminal.syntheticOutput(), null, terminal.magicCosts());
            var appended = TerminalGraphComposer.append(new NodeId(nextNode++), nextAllocation, roots,
                    stage, outputs, allocations);
            if (appended.primary() == null) throw new IllegalArgumentException("物理批次缺少主产物");
            var node = appended.node();
            var target = batch.target();
            if (target != null) {
                var location = new MachineLocation(target.dimension(), target.position());
                node = node.withPhysicalRun(new CraftNode.PhysicalRun(target, previousByMachine.put(location, node.id())));
            }
            nodes.add(node);
            order.add(node.id());
            results.add(TerminalGraphComposer.outputRoot(appended.primary()));
            nextAllocation = appended.nextAllocationId();
        }
        if (supplies.stream().anyMatch(supply -> !supply.isEmpty())) {
            throw new IllegalArgumentException("物理批次未分配所有计划材料");
        }
        var graph = new CraftPlanGraph(base.version(), nodes, allocations, results,
                List.of(), order, base.planningRevision());
        CraftPlanValidator.validate(graph);
        return graph;
    }

    /** 可仅保存本炉使用的源端口；未列出的端口投入为零，供料图本身无需重排。 */
    public record Batch(int operations, int totalSlots, @Nullable int[] sourceSlots,
                        long[] inputs, @Nullable CraftNode.MachineTarget target) {
        public Batch(int operations, long[] inputs, @Nullable CraftNode.MachineTarget target) {
            this(operations, inputs.length, null, inputs, target);
        }

        public Batch {
            inputs = inputs.clone();
            if (operations <= 0 || totalSlots < 0 || Arrays.stream(inputs).anyMatch(count -> count < 0)) {
                throw new IllegalArgumentException("无效的物理批次");
            }
            if (sourceSlots == null) {
                if (inputs.length != totalSlots) throw new IllegalArgumentException("终端材料槽数不一致");
            } else {
                sourceSlots = sourceSlots.clone();
                if (sourceSlots.length != inputs.length) throw new IllegalArgumentException("终端材料槽数不一致");
                int previous = -1;
                for (int slot : sourceSlots) {
                    if (slot <= previous || slot >= totalSlots) throw new IllegalArgumentException("无效的物理批次端口");
                    previous = slot;
                }
            }
        }

        private int sourceSlot(int index) { return sourceSlots == null ? index : sourceSlots[index]; }

        @Override @Nullable
        public int[] sourceSlots() { return sourceSlots == null ? null : sourceSlots.clone(); }

        @Override
        public long[] inputs() { return inputs.clone(); }
    }

    private record MachineLocation(ResourceLocation dimension, BlockPos position) {}
}
