package com.huanghuang.rsintegration.config;

/**
 * 服务端同步给客户端的只读配置快照。
 *
 * <p>该接口刻意放在公共 {@code config} 包，不依赖任何客户端专属类型，
 * 以便 {@code ConfigSyncPacket} 在专用服务端也能安全加载。</p>
 */
public interface ServerConfigSnapshot {
    boolean enableMachineGuiTabs();

    int machineTabThreshold();

    boolean requireBoundMachineForVirtualStation();

    boolean enableAutoEat();

    boolean enableJei();

    boolean enableJeiNetworkOverlay();

    boolean enableJeiCraftingShortageOverlay();

    boolean enableJeiMarquee();

    boolean enableJeiBookmarkMarquee();

    boolean enableGridSwipeExtract();

    boolean enableApotheosis();

    boolean enableDistantWorlds();

    boolean enableEmbersAlchemySeedMode();

    boolean enableFtbQuestCheckmarkButton();

    boolean enableFtbQuestStorageScanButton();

    int repeatCountMax();
}
