package com.huanghuang.rsintegration.feature.pattern.model;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.resources.ResourceLocation;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 单个原生委托叶的冻结契约。空指纹只允许服务器内待核验候选，绝不可启动。 */
public record PatternLeaf(PatternStamp stamp, PatternTarget target, int amount,
                          Map<FrozenKey, Long> external, String planFingerprint) {
    /** 旧节点字段需要一个稳定类型标记；不注册、不读取或执行任何同名配方。 */
    public static final ResourceLocation NODE_KIND = ResourceLocation.parse("rs_integration:native_pattern_delegate");
    public static final String MOD_TYPE = "native_pattern";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    public PatternLeaf {
        Objects.requireNonNull(stamp, "stamp");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        if (stamp.mode() != PatternStamp.Mode.AUTHORIZED || stamp.reference() == null
                || stamp.player() == null || stamp.version() <= 0L || amount <= 0) {
            throw new IllegalArgumentException("原生委托缺少授权或有效数量");
        }
        external = Map.copyOf(external);
        planFingerprint = planFingerprint.toLowerCase(Locale.ROOT);
        if (planFingerprint.isEmpty()) {
            if (!external.isEmpty()) throw new IllegalArgumentException("待核验委托不能持有伪造的外料凭据");
        } else if (!DIGEST.matcher(planFingerprint).matches()) {
            throw new IllegalArgumentException("原生委托指纹无效");
        }
        for (long count : external.values()) if (count <= 0L) {
            throw new IllegalArgumentException("原生外部初始取料必须为正数");
        }
    }

    public static PatternLeaf pending(PatternStamp stamp, PatternTarget target, long amount) {
        return new PatternLeaf(stamp, target, Math.toIntExact(amount), Map.of(), "");
    }

    public boolean certified() { return !planFingerprint.isEmpty(); }

    public PatternLeaf certify(Map<FrozenKey, Long> exactExternal, String fingerprint) {
        if (certified() || fingerprint == null || fingerprint.isEmpty()) {
            throw new IllegalArgumentException("原生委托不能重复或缺证核验");
        }
        return new PatternLeaf(stamp, target, amount, exactExternal, fingerprint);
    }
}
