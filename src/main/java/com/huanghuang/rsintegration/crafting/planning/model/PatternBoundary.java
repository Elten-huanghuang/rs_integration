package com.huanghuang.rsintegration.crafting.planning.model;

import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import javax.annotation.Nullable;

/** 本消费边的只读原生委托边界，不代表实际库存、执行资格或已经下单。 */
public record PatternBoundary(@Nullable PatternTarget target, boolean unknown) {
    public PatternBoundary {
        if (target == null && !unknown) throw new IllegalArgumentException("确定的委托必须有精确目标");
    }
}
