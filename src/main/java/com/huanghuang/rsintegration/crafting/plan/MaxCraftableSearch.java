package com.huanghuang.rsintegration.crafting.plan;

import java.util.OptionalInt;
import java.util.List;

/** Monotonic search for the greatest repeat count accepted by plan validation. */
public final class MaxCraftableSearch {
    public enum Verdict { FEASIBLE, INFEASIBLE, UNKNOWN }

    private int feasible;
    // 排他的搜索上界可能比最大的合法次数多 1。
    private long infeasible;
    private int pendingProbe = -1;
    private boolean unknown;

    public MaxCraftableSearch(int limit) {
        this.feasible = 0;
        this.infeasible = Math.max(1, limit) + 1L;
    }

    public MaxCraftableSearch(int limit, int currentCount, boolean currentFeasible) {
        int boundedLimit = Math.max(1, limit);
        int current = Math.max(1, Math.min(currentCount, boundedLimit));
        this.feasible = currentFeasible ? current : 0;
        this.infeasible = currentFeasible ? boundedLimit + 1L : current;
    }

    public OptionalInt nextProbe() {
        if (unknown) return OptionalInt.empty();
        if (pendingProbe >= 0) return OptionalInt.of(pendingProbe);
        if (infeasible - feasible <= 1) return OptionalInt.empty();
        pendingProbe = (int) (feasible + (infeasible - feasible) / 2);
        return OptionalInt.of(pendingProbe);
    }

    public void accept(int repeatCount, boolean accepted) {
        accept(repeatCount, accepted ? Verdict.FEASIBLE : Verdict.INFEASIBLE);
    }

    public static boolean patternUnknown(List<IntegrationDiagnostic> diagnostics) {
        return diagnostics.stream().anyMatch(IntegrationDiagnostic::patternReadOnly);
    }

    /** 待交付或无法核验样板不是数量不可合成的证明，不能据此降低二分上界。 */
    public void accept(int repeatCount, boolean accepted, List<IntegrationDiagnostic> diagnostics) {
        accept(repeatCount, patternUnknown(diagnostics) ? Verdict.UNKNOWN
                : accepted ? Verdict.FEASIBLE : Verdict.INFEASIBLE);
    }

    public void accept(int repeatCount, Verdict verdict) {
        if (repeatCount != pendingProbe) return;
        if (verdict == Verdict.UNKNOWN) unknown = true;
        else if (verdict == Verdict.FEASIBLE) feasible = repeatCount;
        else infeasible = repeatCount;
        pendingProbe = -1;
    }

    public boolean isUnknown() {
        return unknown;
    }

    public int result() {
        if (unknown) throw new IllegalStateException("maximum search is unknown");
        if (infeasible - feasible > 1 || pendingProbe >= 0) {
            throw new IllegalStateException("maximum search is not complete");
        }
        return feasible;
    }
}
