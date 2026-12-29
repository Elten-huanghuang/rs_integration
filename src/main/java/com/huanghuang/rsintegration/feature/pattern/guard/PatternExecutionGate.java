package com.huanghuang.rsintegration.feature.pattern.guard;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerPlayer;

/** 阶段三仅在真实隔离 GameTest server 授予新派单资格；不提供生产绕过开关。 */
public final class PatternExecutionGate {
    private PatternExecutionGate() {}

    public static boolean enabled(ServerPlayer player) {
        if (!(player.getServer() instanceof GameTestServer)) return false;
        try {
            return PatternConfigRevision.enabled() && RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        } catch (IllegalStateException unavailable) {
            return false;
        }
    }
}
