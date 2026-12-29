package com.huanghuang.rsintegration.feature.pattern.guard;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.server.level.ServerPlayer;

/** 通用执行准入：默认关闭，必须由服务器配置显式开启；实际计划仍逐项核验权限、同网材料及原生证书。 */
public final class PatternExecutionGate {
    private PatternExecutionGate() {}

    public static boolean enabled(ServerPlayer player) {
        if (player == null || player.getServer() == null || !player.getServer().isSameThread()
                || player.hasDisconnected() || player.isRemoved()) return false;
        try {
            return PatternConfigRevision.enabled() && RSIntegrationConfig.ENABLE_AUTO_CRAFTING != null
                    && Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get());
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
