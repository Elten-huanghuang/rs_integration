package com.huanghuang.rsintegration.crafting.graph;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 推断/种子计算模式扩展点，供图执行与计划界面查询而无需直接依赖具体模组。 */
public final class InferenceModeHooks {
    public record Policy(Predicate<CraftNode> shouldUseInference,
                         BooleanSupplier seedModeEnabled) {}

    private static final Map<String, Policy> POLICIES = new ConcurrentHashMap<>();

    private InferenceModeHooks() {}

    public static void register(String modTypeId,
                                Predicate<CraftNode> shouldUseInference,
                                BooleanSupplier seedModeEnabled) {
        POLICIES.put(Objects.requireNonNull(modTypeId, "modTypeId"),
                new Policy(Objects.requireNonNull(shouldUseInference, "shouldUseInference"),
                        Objects.requireNonNull(seedModeEnabled, "seedModeEnabled")));
    }

    public static boolean shouldUseInference(CraftNode node) {
        if (node == null) return false;
        Policy policy = POLICIES.get(node.modTypeId());
        return policy != null ? policy.shouldUseInference().test(node) : node.inferMode();
    }

    public static boolean seedModeEnabled(String modTypeId) {
        Policy policy = modTypeId == null ? null : POLICIES.get(modTypeId);
        return policy != null && policy.seedModeEnabled().getAsBoolean();
    }

    public static boolean usesSeedCalculation(String modTypeId, boolean inferenceRequested) {
        return !inferenceRequested && seedModeEnabled(modTypeId);
    }
}
