package com.huanghuang.rsintegration.util;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 独立作用域的玩家请求限流器；每个实例应使用同一种限流方式。 */
public final class PlayerRateLimiter {
    private final Map<UUID, Long> lastTimestamps = new ConcurrentHashMap<>();

    /** 从上次放行开始计时，被拒绝的请求不会延长窗口。 */
    public boolean isRateLimited(
            @Nullable UUID playerId, long now, long intervalMillis) {
        if (playerId == null) return true;
        long interval = Math.max(0L, intervalMillis);
        Long previous = lastTimestamps.get(playerId);
        if (previous != null && now - previous < interval) return true;
        lastTimestamps.put(playerId, now);
        return false;
    }

    /** 按每次请求时间滑动限流窗口。 */
    public boolean isRateLimitedByAttempts(
            @Nullable UUID playerId, long now, long interval) {
        if (playerId == null) return true;
        Long previous = lastTimestamps.put(playerId, now);
        return previous != null && now - previous < Math.max(0L, interval);
    }

    /** 记录请求时间，并判断时间戳是否与上次相同。 */
    public boolean isDuplicateTimestamp(@Nullable UUID playerId, long timestamp) {
        if (playerId == null) return true;
        Long previous = lastTimestamps.put(playerId, timestamp);
        return previous != null && previous == timestamp;
    }

    public boolean isRateLimited(@Nullable UUID playerId, long intervalMillis) {
        return isRateLimited(
                playerId, System.currentTimeMillis(), intervalMillis);
    }

    public void remove(UUID playerId) {
        if (playerId != null) lastTimestamps.remove(playerId);
    }

    public void clear() {
        lastTimestamps.clear();
    }
}
