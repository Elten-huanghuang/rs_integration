package com.huanghuang.rsintegration.feature.pattern.confirmationmodel;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;

import java.util.Map;
import java.util.Objects;

/** 服务端一次性确认凭据：只有经核验的只读计划才产生，不能从客户端重建。实际预留仍未发生。 */
public record PatternExecutionProof(PatternStamp stamp, PatternTarget requestedTarget, int requestedCount,
                                    PatternTarget output, int outputCount, PatternInitialUse initial,
                                    Map<FrozenKey, Long> required, Map<FrozenKey, Long> sameNetworkRsi) {
    public PatternExecutionProof {
        Objects.requireNonNull(stamp);
        Objects.requireNonNull(requestedTarget);
        Objects.requireNonNull(output);
        Objects.requireNonNull(initial);
        required = Map.copyOf(required);
        sameNetworkRsi = Map.copyOf(sameNetworkRsi);
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED || stamp.player() == null || stamp.reference() == null
                || !stamp.equals(initial.stamp()) || !initial.fullyNetworkFunded(sameNetworkRsi)
                || requestedCount <= 0 || outputCount <= 0
                || required.values().stream().anyMatch(n -> n <= 0)) {
            throw new IllegalArgumentException("invalid native execution proof");
        }
        for (var entry : sameNetworkRsi.entrySet()) {
            if (required.getOrDefault(entry.getKey(), 0L) < entry.getValue()) {
                throw new IllegalArgumentException("incomplete native execution material proof");
            }
        }
    }

    /** 冻结身份和账本权重；不重建 NBT。 */
    public long estimatedBytes() {
        try {
            long bytes = Math.addExact(1024L, Math.addExact(requestedTarget.estimatedBytes(), output.estimatedBytes()));
            for (var entry : initial.lines().entrySet()) {
                bytes = Math.addExact(bytes, keyWeight(entry.getKey()));
                if (entry.getValue().emptyTagAlias() != null) {
                    bytes = Math.addExact(bytes, keyWeight(entry.getValue().emptyTagAlias()));
                }
            }
            for (var key : required.keySet()) bytes = Math.addExact(bytes, keyWeight(key));
            for (var key : sameNetworkRsi.keySet()) bytes = Math.addExact(bytes, keyWeight(key));
            return bytes;
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static long keyWeight(FrozenKey key) { return 128L + 3L * key.payloadBytes(); }
}
