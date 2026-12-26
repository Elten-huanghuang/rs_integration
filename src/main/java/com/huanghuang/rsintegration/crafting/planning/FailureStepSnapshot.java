package com.huanghuang.rsintegration.crafting.planning;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

/**
 * 单次搜索的只读诊断视图：已完成的前缀 + 当时队列中待完成的步骤。
 * 不持有旧任务队列；只有前缀即将被改写或诊断最终对外发布时，才冻结成一个不可变列表。
 */
final class FailureStepSnapshot<T> extends AbstractList<T> implements RandomAccess {
    private final List<T> liveSteps;
    private List<T> frozen;
    private int prefixSize;
    private List<T> completions = List.of();

    FailureStepSnapshot(List<T> liveSteps) {
        this.liveSteps = liveSteps;
    }

    /** 接管本次诊断的独立待完成列表；搜索只会在末尾追加或回退已完成步骤。 */
    void capture(List<T> completions) {
        this.completions = completions;
        frozen = null;
        prefixSize = liveSteps.size();
    }

    /** 后面的追加不会影响前缀；只有第一次越过边界的回退才需要冻结。 */
    void beforeRollback(int retainedSteps) {
        if (frozen == null && retainedSteps < prefixSize) freeze();
    }

    /** 完整冻结至多一次，Result 的 List.copyOf 可直接复用此不可变列表。 */
    List<T> freeze() {
        if (frozen == null) {
            if (prefixSize == 0) frozen = List.copyOf(completions);
            else if (completions.isEmpty()) frozen = List.copyOf(liveSteps.subList(0, prefixSize));
            else frozen = List.copyOf(this);
            completions = List.of();
        }
        return frozen;
    }

    @Override
    public T get(int index) {
        if (frozen != null) return frozen.get(index);
        return index < prefixSize ? liveSteps.get(index) : completions.get(index - prefixSize);
    }

    @Override
    public int size() {
        return frozen != null ? frozen.size() : prefixSize + completions.size();
    }
}
