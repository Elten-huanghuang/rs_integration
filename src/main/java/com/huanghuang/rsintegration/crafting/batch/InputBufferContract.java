package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/**
 * 描述机器固定的输入槽和产物端口。每次派发另算 {@link InputBufferPlan}；
 * 未接入的委托返回 {@link #none()}，沿用原发料路径。
 */
public record InputBufferContract(
        int operationLimit,
        List<InputSlot> inputs,
        List<OutputContract.Port> outputs) {

    public InputBufferContract {
        operationLimit = Math.max(0, operationLimit);
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputs = new OutputContract(outputs).ports();
        validateUniqueInputs(inputs);
    }

    public boolean enabled() {
        return operationLimit > 0 && !inputs.isEmpty();
    }

    public InputBufferPlan plan(int requestedOperations) {
        if (!enabled()) return InputBufferPlan.none();
        return plan(requestedOperations, operationLimit, inputs, outputs);
    }

    public static InputBufferPlan plan(int requestedOperations, int configuredCapacity,
                                       List<InputSlot> inputSpecs,
                                       List<OutputContract.Port> outputSpecs) {
        int requested = Math.max(0, requestedOperations);
        int capacity = Math.max(0, configuredCapacity);
        if (requested == 0 || capacity == 0 || inputSpecs == null || inputSpecs.isEmpty()) {
            return InputBufferPlan.none();
        }
        Map<String, List<InputSlot>> groups = groupInputSlots(inputSpecs);

        int operations = Math.min(requested, capacity);
        List<InputBufferPlan.InputSlot> plannedInputs = new ArrayList<>(inputSpecs.size());
        for (List<InputSlot> group : groups.values()) {
            InputSlot spec = group.get(0);
            boolean reusable = spec.consumption().reusableWithinWorkerBatch();
            if (reusable) {
                if (spec.perOperation() > spec.capacity()) return InputBufferPlan.none();
                continue;
            }
            if (spec.perOperation() > 0) {
                long groupCapacity = group.stream()
                        .mapToLong(slot -> slot.capacity() / spec.perOperation()).sum();
                operations = (int) Math.min(operations, groupCapacity);
            }
        }
        if (operations <= 0) return InputBufferPlan.none();

        Map<Integer, Integer> slotOperations = new HashMap<>();
        for (List<InputSlot> group : groups.values()) {
            int remaining = operations;
            long remainingCapacity = group.stream()
                    .mapToLong(slot -> slot.capacity() / Math.max(1, slot.perOperation())).sum();
            for (int i = 0; i < group.size(); i++) {
                InputSlot spec = group.get(i);
                int slotCapacity = spec.capacity() / Math.max(1, spec.perOperation());
                remainingCapacity -= slotCapacity;
                int share = (int) (((long) remaining + group.size() - i - 1)
                        / (group.size() - i));
                int assigned = group.size() == 1 ? operations
                        : (int) Math.min(slotCapacity,
                                Math.max(share, remaining - remainingCapacity));
                slotOperations.put(spec.slot(), assigned);
                remaining -= assigned;
            }
        }
        for (InputSlot spec : inputSpecs) {
            int assigned = slotOperations.get(spec.slot());
            if (assigned == 0) continue;
            int count = spec.consumption().reusableWithinWorkerBatch()
                    ? spec.perOperation()
                    : Math.multiplyExact(spec.perOperation(), assigned);
            plannedInputs.add(new InputBufferPlan.InputSlot(spec.entryId(), spec.slot(),
                    spec.prototype().copyWithCount(count), spec.perOperation(),
                    spec.consumption()));
        }
        return new InputBufferPlan(operations, plannedInputs, outputSpecs);
    }

    private static Map<String, List<InputSlot>> groupInputSlots(List<InputSlot> specs) {
        Set<Integer> seen = new HashSet<>();
        Map<String, List<InputSlot>> groups = new LinkedHashMap<>();
        for (InputSlot spec : specs) {
            if (!seen.add(spec.slot())) throw new IllegalArgumentException(
                    "duplicate input slot " + spec.slot());
            List<InputSlot> group = groups.computeIfAbsent(
                    spec.entryId(), ignored -> new ArrayList<>());
            if (!group.isEmpty() && !group.get(0).sharesMaterialWith(spec)) {
                throw new IllegalArgumentException(
                        "duplicate input entry id " + spec.entryId());
            }
            group.add(spec);
        }
        return groups;
    }

    public static InputBufferContract none() {
        return new InputBufferContract(0, List.of(), List.of());
    }

    /** entryId 标识逻辑物料；相同消耗条目可由多个独立物理槽共同承载。 */
    public record InputSlot(String entryId, int slot, ItemStack prototype,
                            int perOperation, int capacity,
                            InputConsumption consumption) {
        public InputSlot {
            if (entryId == null || entryId.isBlank()) {
                throw new IllegalArgumentException("input entry id must not be blank");
            }
            if (slot < 0) throw new IllegalArgumentException("input slot must be non-negative");
            if (perOperation < 0) {
                throw new IllegalArgumentException("input per-operation count must be non-negative");
            }
            if (capacity <= 0) throw new IllegalArgumentException("input capacity must be positive");
            if (consumption == null) {
                throw new IllegalArgumentException("input consumption is required");
            }
            prototype = prototype == null ? ItemStack.EMPTY : prototype.copyWithCount(1);
        }

        /** 同一消耗物料可分摊到多个独立加工槽，不重复计算配方需求。 */
        public boolean sharesMaterialWith(InputSlot other) {
            return entryId.equals(other.entryId())
                    && consumption.kind() == InputConsumption.Kind.CONSUMED
                    && consumption.equals(other.consumption())
                    && perOperation > 0 && perOperation == other.perOperation()
                    && !prototype.isEmpty()
                    && ItemStack.isSameItemSameTags(prototype, other.prototype());
        }
    }

    private static void validateUniqueInputs(List<InputSlot> slots) {
        Map<String, InputSlot> entryIds = new HashMap<>();
        Set<Integer> physicalSlots = new HashSet<>();
        for (InputSlot slot : slots) {
            InputSlot previous = entryIds.putIfAbsent(slot.entryId(), slot);
            if (previous != null && !previous.sharesMaterialWith(slot)) {
                throw new IllegalArgumentException("duplicate input entry id " + slot.entryId());
            }
            if (!physicalSlots.add(slot.slot())) {
                throw new IllegalArgumentException("duplicate input slot " + slot.slot());
            }
        }
    }
}
