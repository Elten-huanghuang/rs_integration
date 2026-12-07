package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.config.CraftingPreviewPolicy;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;

import java.util.UUID;

/** 预览限流；被拒绝的请求不会延长等待窗口，退出时清除玩家记录。 */
public final class PreviewRateLimiter {
    private static final PlayerRateLimiter LIMITER = new PlayerRateLimiter();
    private PreviewRateLimiter() {}

    public static boolean isRateLimited(UUID playerId) {
        return isRateLimited(playerId, System.currentTimeMillis(), configuredIntervalMs());
    }

    static boolean isRateLimited(UUID playerId, long now, long intervalMs) {
        return LIMITER.isRateLimited(playerId, now, intervalMs);
    }

    private static long configuredIntervalMs() {
        try {
            return CraftingPreviewPolicy.load().rateLimitMs();
        } catch (Exception ignored) {
            return CraftingPreviewPolicy.DEFAULT_RATE_LIMIT_MS;
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        LIMITER.remove(playerId);
    }
}
