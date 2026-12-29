package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import javax.annotation.Nullable;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import java.util.List;
import java.util.Objects;

/** 完整或明确未完成的原生只读批次，绝不含网络、任务或执行资格。 */
public record PatternPreviewBatch(List<Entry> entries, PatternBatchStock.Check stock, boolean incomplete,
                                  @Nullable PatternInitialUse initialUse) {
    public PatternPreviewBatch(List<Entry> entries, PatternBatchStock.Check stock, boolean incomplete) {
        this(entries, stock, incomplete, null);
    }
    public PatternPreviewBatch {
        entries = List.copyOf(entries);
        Objects.requireNonNull(stock);
    }

    public record Entry(PatternTarget target, long amount, NativePatternPreview preview) {}
}
