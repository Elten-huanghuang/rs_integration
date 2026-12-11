package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.fml.ModList;

/** 侧边栏功能开关叶节点，避免数据包/客户端状态反向依赖模块启动器 RSSidePanelModule。 */
public final class RSSidePanelFeatureFlag {
    private RSSidePanelFeatureFlag() {}

    public static boolean isEnabled() {
        return ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                && RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC,
                        RSIntegrationConfig.ENABLE_RS_SIDE_PANEL);
    }
}
