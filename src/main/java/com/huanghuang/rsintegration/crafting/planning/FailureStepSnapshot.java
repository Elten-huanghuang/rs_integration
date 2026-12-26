package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

/**
 * 单次搜索的只读诊断视图：已完成的前缀 + 当时队列中待完成的步骤。
 * 不持有旧任务队列；搜索结束后由 Result 复制，视图不对外发布。
 */
final class FailureStepSnapshot extends AbstractList<PlannedStep> implements RandomAccess {
    private final List<PlannedStep> liveSteps;
    private List<PlannedStep> prefix;
    private int prefixSize;
    private List<PlannedStep> completions = List.of();

    FailureStepSnapshot(List<PlannedStep> liveSteps) {
        this.liveSteps = liveSteps;
        prefix = liveSteps;
    }

    /** 接管本次诊断的独立待完成列表；搜索只会在末尾追加或回退已完成步骤。 */
    void capture(List<PlannedStep> completions) {
        this.completions = completions;
        prefix = liveSteps;
        prefixSize = liveSteps.size();
    }

    /** 后面的追加不会影响前缀；只有第一次越过边界的回退才需要冻结。 */
    void beforeRollback(int retainedSteps) {
        if (prefix == liveSteps && retainedSteps < prefixSize) {
            prefix = List.copyOf(liveSteps.subList(0, prefixSize));
        }
    }

    @Override
    public PlannedStep get(int index) {
        return index < prefixSize ? prefix.get(index) : completions.get(index - prefixSize);
    }

    @Override
    public int size() {
        return prefixSize + completions.size();
    }
}
