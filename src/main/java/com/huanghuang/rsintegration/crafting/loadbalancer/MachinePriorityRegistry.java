package com.huanghuang.rsintegration.crafting.loadbalancer;

import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** 机器优先级排序扩展点，避免负载均衡与执行链直接依赖具体模组。 */
public final class MachinePriorityRegistry {
    public interface Policy {
        boolean hasPriority(@Nullable String blockKey);
        int compare(BoundMachine left, BoundMachine right);
    }

    private static final List<Policy> POLICIES = new CopyOnWriteArrayList<>();
    private static final Comparator<BoundMachine> COMPARATOR = MachinePriorityRegistry::compare;

    private MachinePriorityRegistry() {}

    public static void register(Policy policy) {
        Objects.requireNonNull(policy, "policy");
        if (!POLICIES.contains(policy)) {
            POLICIES.add(policy);
        }
    }

    public static boolean hasPriority(@Nullable String blockKey) {
        if (blockKey == null || POLICIES.isEmpty()) return false;
        for (int i = 0, n = POLICIES.size(); i < n; i++) {
            if (POLICIES.get(i).hasPriority(blockKey)) return true;
        }
        return false;
    }

    public static int compare(BoundMachine left, BoundMachine right) {
        for (int i = 0, n = POLICIES.size(); i < n; i++) {
            int cmp = POLICIES.get(i).compare(left, right);
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    public static Comparator<BoundMachine> comparator() {
        return COMPARATOR;
    }
}
