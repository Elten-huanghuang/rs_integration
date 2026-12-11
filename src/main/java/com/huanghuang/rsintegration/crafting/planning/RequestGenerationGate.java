package com.huanghuang.rsintegration.crafting.planning;

import java.util.UUID;

/** 规划请求代际有效性校验接口，避免 PlanningStateValidator 反向依赖 PlanRequestService。 */
@FunctionalInterface
public interface RequestGenerationGate {
    boolean isCurrent(UUID playerId, long generation);
}
