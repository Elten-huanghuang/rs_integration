package com.huanghuang.rsintegration.config;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Holds server-authoritative config values in client memory.
 * These override the local config file values. Never persisted to disk.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientSyncedConfig {
    /** 服务端同步配置的只读快照接口，供网络包实现而不产生 config -> network 反向依赖。 */
    public interface Snapshot {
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

    public static void apply(Snapshot packet) {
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

    /** Whether the server has sent a config sync. If not, fall back to local config. */
    public static boolean isSynced() { return synced; }

    public static int repeatCountMax() {
        return isSynced() ? REPEAT_COUNT_MAX : RSIntegrationConfig.serverRepeatCountMax();
    }

    /** Reset on disconnect. */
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
