package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.util.PlayerRateLimiter;

import java.util.UUID;

/**
 * 侧栏重量级请求与背包转移包的服务端限流器。每个被放行的包都会遍历整个 RS
 * 存储列表，请求包还会扫描全部样板并做 Curios 反射；恶意客户端每 tick 发送
 * 即可占满服务端主线程。
 *
 * <p>与 {@code GuiOpenRateLimiter} / {@code PreviewRateLimiter} 一致：只有请求
 * 被放行时才刷新时间戳，被丢弃的突发不会滑动窗口。{@value #MIN_INTERVAL_MS}ms
 * 约等于每玩家 20 次/秒，远高于客户端界面自身的操作频率。</p>
 */
public final class SidePanelRequestRateLimiter {
    private static final long MIN_INTERVAL_MS = 50;
    /** 拖拽分发会逐项执行存储操作，单独使用更长的窗口，避免与普通请求互相影响。 */
    private static final long DRAG_MIN_INTERVAL_MS = 100;
    private static final PlayerRateLimiter LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter TRANSFER_LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter DRAG_LIMITER = new PlayerRateLimiter();

    private SidePanelRequestRateLimiter() {}

    /** 是否应丢弃该请求（距离上次放行太近）。 */
    public static boolean isRateLimited(UUID playerId) {
        return LIMITER.isRateLimited(playerId, MIN_INTERVAL_MS);
    }

    /** 后台定时刷新不能占用玩家点击配方加号的时间窗口。 */
    static boolean isTransferRateLimited(UUID playerId) {
        return TRANSFER_LIMITER.isRateLimited(playerId, MIN_INTERVAL_MS);
    }

    /** 是否应丢弃该拖拽分发包。 */
    public static boolean isDragRateLimited(UUID playerId) {
        return DRAG_LIMITER.isRateLimited(playerId, DRAG_MIN_INTERVAL_MS);
    }

    public static void onPlayerLogout(UUID playerId) {
        LIMITER.remove(playerId);
        TRANSFER_LIMITER.remove(playerId);
        DRAG_LIMITER.remove(playerId);
    }
}
