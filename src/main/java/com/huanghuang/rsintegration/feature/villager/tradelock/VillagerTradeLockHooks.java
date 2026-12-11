package com.huanghuang.rsintegration.feature.villager.tradelock;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.server.level.ServerPlayer;

/** 供可选交易刷新模组 Mixin 共用的服务端钩子。 */
public final class VillagerTradeLockHooks {
    private VillagerTradeLockHooks() {}

    public static boolean blockRefresh(ServerPlayer player) {
        if (!RSIntegrationConfig.ENABLE_VILLAGER_TRADE_LOCK.get()) return false;
        if (!VillagerTradeLockService.shouldBlock(player)) return false;
        long now = System.currentTimeMillis();
        if (VillagerTradeLockService.shouldNotify(player, now)) {
            player.displayClientMessage(RsiChatNotifier.formatBody(RsiChatNotifier.Level.WARN,
                    "rsi.villager.trade_lock.blocked"), true);
        }
        return true;
    }
}
