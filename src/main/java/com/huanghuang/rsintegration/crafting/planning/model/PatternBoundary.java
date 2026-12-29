package com.huanghuang.rsintegration.crafting.planning.model;

import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import javax.annotation.Nullable;

/** 本消费边的只读原生委托边界，不代表实际库存、执行资格或已经下单。 */
public record PatternBoundary(@Nullable PatternTarget target, boolean unknown, Reason reason) {
    public enum Reason { NONE, IDENTITY, LOOKUP_UNVERIFIED, ACTIVE_CONSTRAINT }

    public PatternBoundary(@Nullable PatternTarget target, boolean unknown) {
        this(target, unknown, unknown ? Reason.IDENTITY : Reason.NONE);
    }

    public PatternBoundary {
        if (reason == null || unknown != (reason != Reason.NONE) || target == null && !unknown) {
            throw new IllegalArgumentException("样板边界的目标和未决理由不一致");
        }
    }
}
