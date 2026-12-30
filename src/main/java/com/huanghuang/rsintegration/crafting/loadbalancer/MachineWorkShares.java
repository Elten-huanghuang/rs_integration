package com.huanghuang.rsintegration.crafting.loadbalancer;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/** 对已通过准备的机器分配操作。沿用选机顺序（含任务指定），不同方块之间不转移份额。 */
final class MachineWorkShares {
    private MachineWorkShares() {}

    static void prioritize(int[] shares, Map<MachineFavoriteKey, Integer> priorities,
                           IntFunction<BoundMachine> machines, IntFunction<IBatchDelegate> delegates) {
        if (shares.length < 2 || priorities.isEmpty()) return;
        Map<String, List<Integer>> groups = new HashMap<>();
        int[] ranks = new int[shares.length];
        for (int i = 0; i < shares.length; i++) {
            BoundMachine machine = machines.apply(i);
            String key = machine.blockKey();
            if (key == null || key.isBlank()) continue;
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
            ranks[i] = priorities.getOrDefault(new MachineFavoriteKey(machine.dim(), machine.pos(), key), 0);
        }
        for (var group : groups.values()) {
            if (group.size() < 2 || group.stream().allMatch(i -> ranks[i] == ranks[group.get(0)])) continue;
            int total = group.stream().mapToInt(i -> shares[i]).sum();
            int window = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW);
            int limit = window > 0 ? Math.min(window, total) : total;
            int[] capacities = new int[group.size()];
            long round = 0;
            for (int i = 0; i < group.size(); i++) {
                capacities[i] = capacity(delegates.apply(group.get(i)), limit);
                round += capacities[i];
            }
            // 先按整轮容量分配，大订单也无需逐件循环。最后一轮从排在最前的同分组开始。
            int rounds = (int) (total / round);
            int remaining = (int) (total % round);
            for (int i = 0; i < group.size(); i++) shares[group.get(i)] = rounds * capacities[i];
            for (int start = 0; start < group.size() && remaining > 0;) {
                int end = start + 1;
                while (end < group.size() && ranks[group.get(end)] == ranks[group.get(start)]) end++;
                remaining = fillTier(group, start, end, capacities, shares, remaining);
                start = end;
            }
        }
    }

    private static int capacity(IBatchDelegate delegate, int limit) {
        int count = Math.max(1, Math.min(limit, delegate.preferredParallelBatchSize(limit, 1)));
        if (count > 1 && delegate.supportsInputBuffer()) {
            var plan = delegate.inputBufferPlan(count);
            if (plan == null || !plan.enabled()) return 1;
            count = Math.min(count, plan.operations());
        }
        return count;
    }

    /** 同分尽量均分，小容量机器先封顶，余数按原顺序各多拿一份。 */
    private static int fillTier(List<Integer> group, int start, int end, int[] capacities,
                                int[] shares, int remaining) {
        if (end == start + 1) {
            int assigned = Math.min(remaining, capacities[start]);
            shares[group.get(start)] += assigned;
            return remaining - assigned;
        }
        // 二分求每台都能分到的最大基准份额，容量更小的机器只取自身上限。
        int low = 0, high = remaining;
        while (low < high) {
            int mid = low + (high - low) / 2 + 1;
            long required = 0;
            for (int i = start; i < end; i++) required += Math.min(mid, capacities[i]);
            if (required <= remaining) low = mid;
            else high = mid - 1;
        }
        for (int i = start; i < end; i++) {
            int assigned = Math.min(low, capacities[i]);
            shares[group.get(i)] += assigned;
            remaining -= assigned;
        }
        for (int i = start; i < end && remaining > 0; i++) {
            if (capacities[i] > low) {
                shares[group.get(i)]++;
                remaining--;
            }
        }
        return remaining;
    }
}
