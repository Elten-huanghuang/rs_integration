package com.huanghuang.rsintegration.feature.autoeat;

import com.huanghuang.rsintegration.util.PlayerRateLimiter;

import java.util.UUID;

/** AutoEatPacket 的服务端限流器，复用统一的玩家请求限流实现。 */
public final class AutoEatRateLimiter {
    private static final PlayerRateLimiter LIMITER = new PlayerRateLimiter();
    private static final long MIN_INTERVAL_MS = 250;

    private AutoEatRateLimiter() {}

    public static boolean isRateLimited(UUID playerId) {
        return LIMITER.isRateLimited(playerId, MIN_INTERVAL_MS);
    }

    public static void onPlayerLogout(UUID playerId) {
        LIMITER.remove(playerId);
    }
}
