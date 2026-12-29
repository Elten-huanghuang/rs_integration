package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PatternDemand;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 求解结束后按单个冻结请求合并精确目标，端口分配仍独立；不聚合候选回溯或诊断文本。 */
public final class PatternDemandGroups {
    private PatternDemandGroups() {}

    public record Group(PatternTarget target, long amount, List<PatternDemand> allocations) {
        public Group {
            Objects.requireNonNull(target, "target");
            allocations = List.copyOf(allocations);
        }
    }

    public record Grouping(PatternStamp stamp, List<Group> groups, List<PatternDemand> unverified,
                           @Nullable PatternTarget overflowTarget) {
        public Grouping {
            Objects.requireNonNull(stamp, "stamp");
            groups = List.copyOf(groups);
            unverified = List.copyOf(unverified);
        }

        public boolean overflowed() {
            return overflowTarget != null;
        }
    }

    private static final class Accumulator {
        private long amount;
        private final List<PatternDemand> allocations = new ArrayList<>();
    }

    /**
     * 仅同一已授权请求中、冻结原网与规则下的已选精确目标可合并。
     * 未知目标保留逐端口记录；数量溢出时整份汇总不可用，不返回部分成功组。
     */
    public static Grouping collect(PatternStamp stamp, PureRecipePlanner.Result result) {
        Objects.requireNonNull(stamp, "stamp");
        List<PatternDemand> demands = result.pendingPatterns();
        boolean authorized = stamp.mode() == PatternStamp.Mode.AUTHORIZED && stamp.reference() != null
                && stamp.player() != null && stamp.version() > 0L;
        Map<PatternTarget, Accumulator> merged = new LinkedHashMap<>();
        List<PatternDemand> unverified = new ArrayList<>();
        for (PatternDemand demand : demands) {
            var boundary = demand.boundary();
            PatternTarget target = boundary.target();
            if (!authorized || boundary.unknown() || target == null) {
                unverified.add(demand);
                continue;
            }
            Accumulator group = merged.computeIfAbsent(target, ignored -> new Accumulator());
            try {
                group.amount = Math.addExact(group.amount, demand.amount());
            } catch (ArithmeticException overflow) {
                return new Grouping(stamp, List.of(), demands, target);
            }
            group.allocations.add(demand);
        }
        List<Group> groups = new ArrayList<>(merged.size());
        merged.forEach((target, group) -> groups.add(new Group(target, group.amount, group.allocations)));
        return new Grouping(stamp, groups, unverified, null);
    }
}
