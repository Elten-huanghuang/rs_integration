package com.huanghuang.rsintegration.feature.pattern.model;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

/** 原生计算报告的不可变投影；既不是执行凭据，也不是对原生内部整数算术的证明。 */
public record NativePatternPreview(Status status, List<Row> rows, int omittedRows,
                                   Map<FrozenKey, Long> external, boolean externalVerified,
                                   long calculationNanos, String planFingerprint, @Nullable RouteScope routeScope) {
    public static final int MAX_GAP_TAG_BYTES = 2048;
    public static final long GAP_WEIGHT = 256L + MAX_GAP_TAG_BYTES;

    public enum Status {
        OK, MISSING, NO_PATTERN, TOO_COMPLEX, RECURSIVE, UNSUPPORTED, STALE, UNSAFE_QUANTITY, FAILED
    }

    /** 原生展示元素按原生规则汇总，数量及缺料标记不能充当精确外部材料账。 */
    public record Row(boolean fluid, ResourceLocation resourceId, String variant,
                      int available, boolean missing, int toCraft, @Nullable IngredientKey gapKey) {
        public Row(boolean fluid, ResourceLocation resourceId, String variant,
                   int available, boolean missing, int toCraft) {
            this(fluid, resourceId, variant, available, missing, toCraft, null);
        }

        public Row {
            Objects.requireNonNull(resourceId, "resourceId");
            Objects.requireNonNull(variant, "variant");
            if (available < 0 || toCraft < 0) throw new IllegalArgumentException("原生展示数量非法");
        }
    }

    /** 实际原生标准节点的产出偏好键及配方来源，非预览展示行；processing 节点没有可证普通配方 ID。 */
    public record ProducedRoute(ResourceLocation itemId, ResourceLocation preferenceKey,
                                @Nullable ResourceLocation recipeId) {
        public ProducedRoute {
            Objects.requireNonNull(itemId);
            Objects.requireNonNull(preferenceKey);
        }
    }

    /** 仅历史路线偏好非空时收集。null 表示没有完整范围证据，不得猜测不相关。 */
    public record RouteScope(Set<ProducedRoute> outputs) {
        public static final int MAX_OUTPUTS = 4096;

        public RouteScope {
            outputs = Set.copyOf(outputs);
            if (outputs.isEmpty() || outputs.size() > MAX_OUTPUTS) throw new IllegalArgumentException("invalid native route scope");
        }

        public long estimatedBytes() {
            long weight = 128L;
            for (var route : outputs) {
                weight += 256L + idWeight(route.itemId()) + idWeight(route.preferenceKey()) + idWeight(route.recipeId());
            }
            return weight;
        }

        private static long idWeight(@Nullable ResourceLocation id) {
            return id == null ? 0L : 2L * (id.getNamespace().length() + id.getPath().length());
        }
    }

    public NativePatternPreview(Status status, List<Row> rows, int omittedRows,
                                Map<FrozenKey, Long> external, boolean externalVerified, long calculationNanos) {
        this(status, rows, omittedRows, external, externalVerified, calculationNanos, "");
    }

    public NativePatternPreview(Status status, List<Row> rows, int omittedRows,
                                Map<FrozenKey, Long> external, boolean externalVerified,
                                long calculationNanos, String planFingerprint) {
        this(status, rows, omittedRows, external, externalVerified, calculationNanos, planFingerprint, null);
    }

    public NativePatternPreview {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        if (!externalVerified || status != Status.OK) {
            planFingerprint = "";
            routeScope = null;
        }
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
