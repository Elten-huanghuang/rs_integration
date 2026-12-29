package com.huanghuang.rsintegration.feature.pattern.model;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 原生计算报告的不可变投影；既不是执行凭据，也不是对原生内部整数算术的证明。 */
public record NativePatternPreview(Status status, List<Row> rows, int omittedRows,
                                   Map<FrozenKey, Long> external, boolean externalVerified,
                                   long calculationNanos, String planFingerprint) {
    public enum Status {
        OK, MISSING, NO_PATTERN, TOO_COMPLEX, RECURSIVE, UNSUPPORTED, STALE, UNSAFE_QUANTITY, FAILED
    }

    /** 原生展示元素按原生规则汇总，数量及缺料标记不能充当精确外部材料账。 */
    public record Row(boolean fluid, ResourceLocation resourceId, String variant,
                      int available, boolean missing, int toCraft) {
        public Row {
            Objects.requireNonNull(resourceId, "resourceId");
            Objects.requireNonNull(variant, "variant");
            if (available < 0 || toCraft < 0) throw new IllegalArgumentException("原生展示数量非法");
        }
    }

    public NativePatternPreview(Status status, List<Row> rows, int omittedRows,
                                Map<FrozenKey, Long> external, boolean externalVerified, long calculationNanos) {
        this(status, rows, omittedRows, external, externalVerified, calculationNanos, "");
    }

    public NativePatternPreview {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        if (!externalVerified || status != Status.OK) planFingerprint = "";
        if (!planFingerprint.isEmpty() && !planFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("原生计划指纹非法");
        }
        if (omittedRows < 0 || calculationNanos < 0) throw new IllegalArgumentException("原生预览计数非法");
        rows = List.copyOf(rows);
        external = externalVerified && status == Status.OK ? Map.copyOf(external) : Map.of();
        externalVerified = externalVerified && status == Status.OK;
    }

    public static NativePatternPreview failure(Status status) {
        return failure(status, 0);
    }

    public static NativePatternPreview failure(Status status, long nanos) {
        return new NativePatternPreview(status, List.of(), 0, Map.of(), false, nanos);
    }
}