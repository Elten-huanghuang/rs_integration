package com.huanghuang.rsintegration.feature.pattern.guard;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;

import java.util.concurrent.atomic.AtomicLong;

/** 配置开关代次，供请求捕获与延迟执行共享；不依赖原生网络或规划服务。 */
public final class PatternConfigRevision {
    private static final AtomicLong CURRENT = new AtomicLong();
    private static boolean lastEnabled;

    private PatternConfigRevision() {}

    public static long current() { return CURRENT.get(); }

    public static boolean enabled() {
        try {
            return RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW != null
                    && RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    public static synchronized boolean configChanged() {
        boolean next = enabled();
        if (next != lastEnabled) {
            lastEnabled = next;
            CURRENT.incrementAndGet();
            return true;
        }
        return false;
    }
}