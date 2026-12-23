package com.huanghuang.rsintegration.network.packet;

/**
 * Stable, explicit network-packet discriminator IDs for the single unified channel.
 *
 * <p>Every packet has a FIXED id here instead of drawing from a shared
 * auto-incrementing counter. This guarantees that adding or removing a packet —
 * or a mod-/config-gated packet being registered on one side but not the other —
 * never renumbers the remaining packets. Previously the shared counter made the
 * ids depend on registration order, so removing a mid-sequence packet (or a mod
 * being absent on one end) silently desynced the client/server id tables and
 * every following packet decoded as the wrong type.</p>
 *
 * <p>Ids are grouped by subsystem with gaps for future growth. Keep every value
 * unique and below 256 (Forge writes the discriminator as a single byte).</p>
 */
public final class NetworkPacketIds {

    private NetworkPacketIds() {}

    // ── Batch crafting (0-9) ───────────────────────────────────────
    public static final int GENERIC_CRAFT = 0;
    public static final int PLAN_RESPONSE = 1;
    public static final int CRAFT_STARTED = 2;
    public static final int CRAFT_PROGRESS = 3;
    public static final int CRAFT_CANCEL = 4;
    public static final int CRAFT_STATUS_REQUEST = 5;
    public static final int CRAFT_STATUS_SYNC = 6;
    public static final int CRAFT_PROGRESS_DELTA = 7;
    public static final int PREPARE_INTERMEDIATE_MATERIALS = 8;
    public static final int PLANNING_PROGRESS = 9;

    // ── Container transfer (10-19) ─────────────────────────────────
    public static final int STORE_ALL = 10;

    // ── Mod craft dispatch (20-29) ─────────────────────────────────
    // 20：Malum 旧合成包已下线，编号不再复用。
    public static final int FA_CRAFT = 21;
    // 22：Eidolon 旧合成包已下线，编号不再复用。
    // 23：WR 旧合成包已下线，编号不再复用。
    // 24: formerly ARS_NOUVEAU_CRAFT (now uses GenericCraftPacket via IBatchDelegate)

    // ── Goety ritual GUI (30-39) ───────────────────────────────────
    // 30-31: retired Goety-only ingredient check packets; do not reuse.
    // 32 formerly GOETY_SELECT_RITUAL (companion-mod ritual GUI, removed) — do not reuse.

    // ── Side panel (40-69) ─────────────────────────────────────────
    public static final int SIDE_PANEL_REQUEST = 40;
    public static final int SIDE_PANEL_SYNC = 41;
    public static final int SIDE_PANEL_CLICK = 42;
    public static final int SIDE_PANEL_DELTA = 43;
    public static final int INVENTORY_TRANSFER = 44;
    public static final int OPEN_BOUND_MACHINE_GUI = 45;
    public static final int MACHINE_STATUS_DELTA = 46;
    public static final int MACHINE_COLLECT = 47;
    public static final int MACHINE_INSERT = 48;
    public static final int RS_BINDING_SYNC = 49;
    public static final int CONFIG_SYNC = 50;
    public static final int RETURN_TO_RS = 51;
    // 52-53 formerly RSItemLockPacket / RSItemLockSyncPacket (removed in 1.1.1) — do not reuse.
    public static final int SIDE_PANEL_OPERATION_RESULT = 54;
    public static final int UNBIND_MACHINE = 55;
    public static final int MACHINE_FAVORITE_TOGGLE = 56;
    public static final int MACHINE_FAVORITES_SYNC = 57;
    public static final int PLACEBO_REMOTE_MENU_SNAPSHOT = 58;
    public static final int RS_BINDING_SYNC_REQUEST = 59;
    public static final int MACHINE_AUTOMATION_BLOCK_TOGGLE = 60;

    // ── Resonance backpack (70-79) ──────────────────────────────────
    public static final int OPEN_RESONANCE_BACKPACK = 70;
    public static final int RESONANCE_SYNC = 71;

    // ── Auto-eat (80-89) ─────────────────────────────────────────────
    public static final int AUTO_EAT_REQUEST = 80;
    // 81：已退役的 AUTO_EAT_STOP，不复用。
    public static final int AUTO_EAT_SYNC = 82;
    public static final int AUTO_EAT_BLACKLIST_UPDATE = 83;
    public static final int AUTO_EAT_BLACKLIST_REQUEST = 84;
    public static final int AUTO_EAT_BLACKLIST_SYNC = 85;
    public static final int AUTO_EAT_PREFERENCES_UPDATE = 86;

    // ── FTB Quests submission (90-99) ────────────────────────────────
    public static final int FTB_QUEST_SUBMISSION_REQUEST = 90;
    public static final int FTB_QUEST_MISSING_BOOKMARK = 91;
    public static final int FTB_QUEST_CONFIRM_CHECKMARKS = 92;
    public static final int FTB_QUEST_STORAGE_SCAN = 93;

    // ── Apotheosis library (100-109) ─────────────────────────────────
    public static final int APOTHEOSIS_LIBRARY_LEVEL = 100;
    public static final int APOTHEOSIS_LIBRARY_SCAN_REQUEST = 101;
    public static final int APOTHEOSIS_LIBRARY_SCAN_RESPONSE = 102;
    public static final int APOTHEOSIS_LIBRARY_IMPORT_REQUEST = 103;
    public static final int APOTHEOSIS_LIBRARY_IMPORT_RESULT = 104;
    public static final int APOTHEOSIS_SPAWNER_STATE = 105;
    public static final int APOTHEOSIS_SPAWNER_EXECUTE = 106;
    public static final int APOTHEOSIS_SPAWNER_REFRESH = 107;

    // ── Distant Worlds Lithum Altar (110-119) ──────────────────────
    public static final int LITHUM_ALTAR_STATUS_REQUEST = 110;
    public static final int LITHUM_ALTAR_STATUS_SYNC = 111;

    // Villager trade restock (120-129)
    public static final int VILLAGER_RESTOCK_REQUEST = 120;
    public static final int VILLAGER_RESTOCK_RESULT = 121;
    public static final int REFORGING_RESTOCK_REQUEST = 122;
    public static final int REFORGING_RESTOCK_RESULT = 123;
    public static final int ANVIL_MEMORY_REQUEST = 124;
    public static final int ANVIL_MEMORY_SYNC = 125;

    // Nearby machine binding (126-129)
    public static final int NEARBY_BINDING_REQUEST = 126;
    public static final int VILLAGER_TRADE_LOCK_SNAPSHOT = 127;
    public static final int ENCHANTING_RESTOCK_REQUEST = 128;
    public static final int ENCHANTING_RESTOCK_RESULT = 129;
    public static final int EXPLICIT_MACHINE_BINDING = 130;
    // 131-135 retired legacy BD-mirrored machine packets (merged into unified machine packets); do not reuse.
    public static final int JEI_CHEAT_DROP = 136;
    public static final int RECIPE_AVAILABILITY_REQUEST = 137;
    public static final int RECIPE_AVAILABILITY_RESULT = 138;
    public static final int VOID_UPGRADE_CONFIG = 139;
    /** Server-originated storage-terminal search text, scoped by container id. */
    public static final int STORAGE_SEARCH_TEXT = 140;
    public static final int JEI_NETWORK_INVENTORY = 141;
    public static final int JEI_NETWORK_INVENTORY_RESYNC = 142;
    public static final int JEI_STORAGE_PULL = 143;
    // 144-145 retired legacy smithing-only station packets; do not reuse.
    public static final int CRAFTING_STATION_MODE = 146;
    public static final int STONECUTTER_RECIPE_SELECT = 147;
    public static final int CRAFTING_STATION_JEI_TRANSFER = 148;
    public static final int ANVIL_NAME = 149;
    public static final int UNIFIED_GRID_UPDATE = 150;
    public static final int UNIFIED_GRID_ACTION = 151;
    public static final int UNIFIED_DISK_TOOLTIP_REQUEST = 152;
    public static final int UNIFIED_DISK_TOOLTIP_RESPONSE = 153;
    // 154 retired unused RESONANT_MAGIC_SYNC; do not reuse.
    /** 完整 PlanResponse 的业务载荷分页传输。 */
    public static final int PLAN_RESPONSE_PAGE = 155;
    // 156 retired legacy BD_BINDING_SYNC_REQUEST (merged into RS_BINDING_SYNC_REQUEST); do not reuse.
    public static final int MACHINE_AUTOMATION_BLOCK_BATCH = 157;
    public static final int FOOD_ORDER_REQUEST_LIST = 158;
    public static final int FOOD_ORDER_SUBMIT = 159;
    public static final int FOOD_ORDER_LIST = 160;
    public static final int FOOD_ORDER_RESULT = 161;
    public static final int EXPERIENCE_WAND_CONTROL = 162;
    public static final int EXPERIENCE_WAND_STATE = 163;
    public static final int PLAN_INVENTORY_WATCH = 164;
    public static final int PLAN_INVENTORY_UPDATE = 165;
    public static final int PLANNING_CANCEL = 166;
    public static final int RS_MONITOR_SCOPE = 167;
    public static final int RS_MONITOR_CANCEL = 168;
    public static final int RS_MONITOR_MATERIALS = 169;
    public static final int RS_OPEN_CRAFTING_MONITOR = 170;
    public static final int RS_RETURN_TO_CRAFTING_TERMINAL = 171;
    public static final int OPEN_EXECUTION_MONITOR = 172;
    public static final int MONITOR_NAVIGATION_RESULT = 173;
    public static final int RS_NETWORK_MONITOR_SELECT = 174;
    public static final int MACHINE_RENAME = 175;
    public static final int MONITOR_MATERIALS_REQUEST = 176;
    public static final int MONITOR_MATERIALS_RESPONSE = 177;
    public static final int RS_BULK_TRANSFER = 178;
    public static final int FLUID_CONTAINER_CATALOG_SYNC = 179;
    public static final int DOLL_FLIGHT_STATE = 180;
    public static final int DOLL_VISION_UNLOCK = 181;
    public static final int DOLL_TITLE_STATE = 182;
    public static final int DOLL_TITLE_SELECT = 183;
    public static final int WORLD_PICK = 184;
    public static final int WORLD_PICK_RESULT = 185;
    public static final int RS_GRID_SWIPE = 186;
    public static final int LOVIN_STATE = 187;
    public static final int LOVIN_SELECT = 188;
    public static final int LOVIN_WING = 189;
    public static final int LOVIN_OPEN_BOOK = 190;
    public static final int LOVIN_AIR_JUMP = 191;
    public static final int LOVIN_JUMP_GRANTED = 192;
    public static final int NEARBY_BINDING_RESULT = 193;
    public static final int GOOSE_STATE = 194;
    public static final int GOOSE_SELECT = 195;
    public static final int GOOSE_JUMP = 196;
    public static final int GOOSE_REACTION = 197;
    public static final int GOOSE_BOOK_REQUEST = 198;
    public static final int GOOSE_BOOK = 199;
    public static final int GOOSE_THEME_SAVED = 200;
}
