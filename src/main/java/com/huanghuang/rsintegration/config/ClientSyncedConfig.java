package com.huanghuang.rsintegration.config;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * 保存服务端同步到客户端的权威配置值。
 * 这些值仅在内存中覆盖本地配置，不写入磁盘。
 */
@OnlyIn(Dist.CLIENT)
public final class ClientSyncedConfig {
    private static boolean synced;
    public static boolean ENABLE_MACHINE_GUI_TABS = true;
    public static int MACHINE_TAB_THRESHOLD = 5;
    public static boolean REQUIRE_BOUND_MACHINE_FOR_VIRTUAL_STATION = false;
    public static boolean ENABLE_AUTO_EAT = true;
    public static boolean ENABLE_JEI = true;
    public static boolean ENABLE_JEI_NETWORK_OVERLAY = true;
    public static boolean ENABLE_JEI_CRAFTING_SHORTAGE_OVERLAY = true;
    public static boolean ENABLE_JEI_MARQUEE = true;
    public static boolean ENABLE_JEI_BOOKMARK_MARQUEE = true;
    public static boolean ENABLE_GRID_SWIPE_EXTRACT = true;
    public static boolean ENABLE_APOTHEOSIS = true;
    public static boolean ENABLE_DISTANT_WORLDS = true;
    public static boolean ENABLE_EMBERS_ALCHEMY_SEED_MODE = true;
    public static boolean ENABLE_FTB_QUEST_CHECKMARK_BUTTON = true;
    public static boolean ENABLE_FTB_QUEST_STORAGE_SCAN_BUTTON = true;
    public static int REPEAT_COUNT_MAX = RSIntegrationConfig.REPEAT_COUNT_DEFAULT;

    private ClientSyncedConfig() {}

    public static void apply(ServerConfigSnapshot packet) {
        synced = true;
        ENABLE_MACHINE_GUI_TABS = packet.enableMachineGuiTabs();
        MACHINE_TAB_THRESHOLD = packet.machineTabThreshold();
        REQUIRE_BOUND_MACHINE_FOR_VIRTUAL_STATION = packet.requireBoundMachineForVirtualStation();
        ENABLE_AUTO_EAT = packet.enableAutoEat();
        ENABLE_JEI = packet.enableJei();
        ENABLE_JEI_NETWORK_OVERLAY = packet.enableJeiNetworkOverlay();
        ENABLE_JEI_CRAFTING_SHORTAGE_OVERLAY = packet.enableJeiCraftingShortageOverlay();
        ENABLE_JEI_MARQUEE = packet.enableJeiMarquee();
        ENABLE_JEI_BOOKMARK_MARQUEE = packet.enableJeiBookmarkMarquee();
        ENABLE_GRID_SWIPE_EXTRACT = packet.enableGridSwipeExtract();
        ENABLE_APOTHEOSIS = packet.enableApotheosis();
        ENABLE_DISTANT_WORLDS = packet.enableDistantWorlds();
        ENABLE_EMBERS_ALCHEMY_SEED_MODE = packet.enableEmbersAlchemySeedMode();
        ENABLE_FTB_QUEST_CHECKMARK_BUTTON = packet.enableFtbQuestCheckmarkButton();
        ENABLE_FTB_QUEST_STORAGE_SCAN_BUTTON = packet.enableFtbQuestStorageScanButton();
        REPEAT_COUNT_MAX = packet.repeatCountMax();
    }

    /** 服务端是否已下发配置同步；未同步时回退到本地配置。 */
    public static boolean isSynced() { return synced; }

    public static int repeatCountMax() {
        return isSynced() ? REPEAT_COUNT_MAX : RSIntegrationConfig.serverRepeatCountMax();
    }

    /** 断开连接时重置为默认值。 */
    public static void reset() {
        synced = false;
        ENABLE_MACHINE_GUI_TABS = true;
        MACHINE_TAB_THRESHOLD = 5;
        REQUIRE_BOUND_MACHINE_FOR_VIRTUAL_STATION = false;
        ENABLE_AUTO_EAT = true;
        ENABLE_JEI = true;
        ENABLE_JEI_NETWORK_OVERLAY = true;
        ENABLE_JEI_CRAFTING_SHORTAGE_OVERLAY = true;
        ENABLE_JEI_MARQUEE = true;
        ENABLE_JEI_BOOKMARK_MARQUEE = true;
        ENABLE_GRID_SWIPE_EXTRACT = true;
        ENABLE_APOTHEOSIS = true;
        ENABLE_DISTANT_WORLDS = true;
        ENABLE_EMBERS_ALCHEMY_SEED_MODE = true;
        ENABLE_FTB_QUEST_CHECKMARK_BUTTON = true;
        ENABLE_FTB_QUEST_STORAGE_SCAN_BUTTON = true;
        REPEAT_COUNT_MAX = RSIntegrationConfig.REPEAT_COUNT_DEFAULT;
    }
}
