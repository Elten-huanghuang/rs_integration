package com.huanghuang.rsintegration.feature.patchouli.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;
import vazkii.patchouli.api.IComponentProcessor;
import vazkii.patchouli.api.IVariable;
import vazkii.patchouli.api.IVariableProvider;

import javax.annotation.Nullable;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 动态检测当前整合包中已加载的 60+ 兼容模组与实时生效配置。
 * <p>
 * 名称单一数据源规则：
 * <ul>
 *   <li>凡拥有一对一专属手札条目的模组，使用 {@link #linked} 自动从对应条目 JSON 的 {@code name} 读取中英文名称，
 *       修改条目标题后此处自动同步，不再在 Java 中重复维护。</li>
 *   <li>仅共用条目或无独立条目的模组使用 {@link #named} 在此处保留唯一名称。</li>
 * </ul>
 */
public final class LiveStatusProcessor implements IComponentProcessor {
    private record TrackedMod(String modId, @Nullable String zhName, @Nullable String enName,
                              @Nullable String entryLink, @Nullable String requiredModForEntry) {
    }

    /** 一对一独立条目模组：显示名直接读取对应手札条目 JSON 的 name 字段。 */
    private static TrackedMod linked(String modId, String entryLink) {
        return new TrackedMod(modId, null, null, entryLink, null);
    }

    /** 带前置依赖的一对一独立条目模组：显示名直接读取对应手札条目 JSON 的 name 字段。 */
    private static TrackedMod linked(String modId, String entryLink, String requiredModForEntry) {
        return new TrackedMod(modId, null, null, entryLink, requiredModForEntry);
    }

    /** 无独立一对一条目（共用或纯被动联动）的模组：在此保留唯一显示名。 */
    private static TrackedMod named(String modId, String zhName, String enName, @Nullable String entryLink) {
        return new TrackedMod(modId, zhName, enName, entryLink, null);
    }

    private static TrackedMod named(String modId, String zhName, String enName,
                                    @Nullable String entryLink, @Nullable String requiredModForEntry) {
        return new TrackedMod(modId, zhName, enName, entryLink, requiredModForEntry);
    }

    private static final List<TrackedMod> CORE_MODS = List.of(
            named(ModIds.REFINED_STORAGE, "精致存储 (RS)", "Refined Storage", "daily_utilities/rs_four_in_one_grid"),
            named(ModIds.BEYOND_DIMENSIONS, "超越维度 (BD)", "Beyond Dimensions", null),
            named(ModIds.JEI, "JEI 物品管理器", "JEI", "daily_utilities/jei_and_emi_tools"),
            named(ModIds.EMI, "EMI 配方浏览器", "EMI", "daily_utilities/jei_and_emi_tools"),
            named(ModIds.SOPHISTICATED_BACKPACKS, "精妙背包", "Sophisticated Backpacks",
                    "daily_utilities/backpack_rs_upgrades", ModIds.REFINED_STORAGE),
            linked("sophisticatedstorage", "world_compendium/sophisticated_storage"),
            named(ModIds.CURIOS, "饰品栏 (Curios)", "Curios", null),
            named(ModIds.FTB_QUESTS, "FTB 任务", "FTB Quests", "daily_utilities/ftb_quests_integration"),
            named(ModIds.FTB_CHUNKS, "FTB 区块领地", "FTB Chunks", "recursive_crafting/claims_and_water"),
            named(ModIds.CADMUS, "Cadmus 领地", "Cadmus", "recursive_crafting/claims_and_water"),
            linked(ModIds.HISTORY_STAGES, "world_compendium/history_stages"),
            linked("constructionwand", "world_compendium/construction_wand"),
            linked("nameless_trinkets", "world_compendium/nameless_trinkets"),
            named(ModIds.ENCHANTING_INFUSER, "附魔灌注器", "Enchanting Infuser", null),
            linked(ModIds.ALEXS_MOBS, "world_compendium/alexs_mobs"),
            linked(ModIds.RELICS, "world_compendium/relics"),
            linked(ModIds.MAJRUSZS_ACCESSORIES, "world_compendium/majrusz_accessories"),
            named("majruszsdifficulty", "Majrusz 渐进难度", "Majrusz's Difficulty", "world_compendium/majrusz_accessories"),
            named(ModIds.LIGHTMANS_CURRENCY, "莱特曼货币", "Lightman's Currency", "daily_utilities/wallet_courier"),
            named("easy_villagers", "简易村民", "Easy Villagers", "daily_utilities/villager_auto_trade"),
            named("retraining", "Retraining（交易锁定）", "Retraining (Trade Lock)", "daily_utilities/villager_auto_trade"),
            named("tradecycling", "Trade Cycling（交易锁定）", "Trade Cycling (Trade Lock)", "daily_utilities/villager_auto_trade"),
            named("traderefresh", "Trade Refresh（交易锁定）", "Trade Refresh (Trade Lock)", "daily_utilities/villager_auto_trade"),
            linked("solcarrot", "world_compendium/sol_carrot"),
            linked("itemcollectors", "world_compendium/item_collectors"),
            linked("craftflow", "world_compendium/craftflow"),
            named("ftbbackups2", "FTB备份", "FTB Backups 2", "world_compendium/backup_mods"),
            named("simplebackups", "简易备份", "Simple Backups", "world_compendium/backup_mods"),
            named("waystones", "传送石碑", "Waystones (Tax-Free XP)", "resonance_artifacts/resonant_experience_wand"),
            named("twilightforest", "暮色森林", "Twilight Forest (Tax-Free XP)", "resonance_artifacts/resonant_experience_wand"),
            named("jade", "玉", "Jade (Cauldron HUD)", null, ModIds.GOETY)
    );

    private static final List<TrackedMod> MAGIC_MODS = List.of(
            linked(ModIds.GOETY, "world_compendium/goety"),
            named("goetyawaken", "诡厄觉醒", "Goety Awaken", "world_compendium/goety"),
            linked("goeticlegacy", "world_compendium/goety_legacy"),
            linked("enigmaticlegacy", "world_compendium/enigmatic_legacy"),
            named("enigmaticaddons", "神秘遗物扩展", "Enigmatic Addons", "world_compendium/enigmatic_legacy", "enigmaticlegacy"),
            linked("reliquary", "world_compendium/reliquary"),
            named("moonstone", "月石饰品", "Moonstone", "world_compendium/moonstone"),
            named("yuusha", "勇者之章", "Chapter of Yuusha", "world_compendium/moonstone"),
            linked("tarotcards", "world_compendium/tarot_cards"),
            linked(ModIds.PROFOUND_CURSE, "world_compendium/profound_curse"),
            linked(ModIds.DEEP_AETHER, "world_compendium/deep_aether"),
            linked(ModIds.BOTANIA, "world_compendium/botania"),
            named("improved_botania_pools", "改进魔力池", "Improved Botania Pools", "world_compendium/botania"),
            named("mythicbotany", "神话植物学", "MythicBotany", "world_compendium/botania"),
            linked(ModIds.ARS_NOUVEAU, "world_compendium/ars_nouveau"),
            linked(ModIds.IRONS_SPELLBOOKS, "world_compendium/irons_spellbooks"),
            linked(ModIds.APPRENTICE_CODEX, "world_compendium/apprentice_codex"),
            linked(ModIds.ISS_CSW, "world_compendium/iss_csw"),
            linked(ModIds.APOTHEOSIS, "world_compendium/apotheosis"),
            linked(ModIds.MALUM, "world_compendium/malum"),
            linked(ModIds.EIDOLON, "world_compendium/eidolon"),
            linked(ModIds.FORBIDDEN_ARCANUS, "world_compendium/forbidden_arcanus"),
            linked(ModIds.WIZARDS_REBORN, "world_compendium/wizards_reborn"),
            linked(ModIds.AETHER, "world_compendium/aether"),
            linked(ModIds.TOUHOU_LITTLE_MAID, "world_compendium/touhou_little_maid"),
            named("touhou_little_maid_personality", "车万女仆：性格", "TLM Personality", "world_compendium/touhou_little_maid"),
            linked(ModIds.WISHING_FOUNTAIN, "world_compendium/wishing_fountain"),
            linked(ModIds.SRFIX, "world_compendium/summoning_rituals", "summoningrituals"),
            linked(ModIds.CTHULHU_CREATURES, "world_compendium/cthulhu_creatures")
    );

    private static final List<TrackedMod> CRAFT_MODS = List.of(
            linked(ModIds.EMBERS, "world_compendium/embers"),
            linked(ModIds.AETHERWORKS, "world_compendium/aetherworks"),
            linked(ModIds.FARMERSDELIGHT, "world_compendium/farmers_delight"),
            named(ModIds.FARMERS_SPELL, "法师乐事", "Farmer's Spell", "world_compendium/farmers_delight"),
            named(ModIds.GOETYDELIGHT, "诡厄乐事", "Goety Delight", "world_compendium/farmers_delight"),
            linked(ModIds.FARMERSRESPITE, "world_compendium/farmers_respite"),
            linked(ModIds.YOUKAISHOMECOMING, "world_compendium/youkais_homecoming"),
            named(ModIds.YOUKAISFEASTS, "幻想乡乐事", "Gensokyo Delight", "world_compendium/youkais_homecoming"),
            linked(ModIds.DUNGEONS_DELIGHT, "world_compendium/dungeons_delight"),
            linked(ModIds.TWILIGHTDELIGHT, "world_compendium/twilight_delight"),
            linked(ModIds.BOSSES_DELIGHT, "world_compendium/bosses_delight"),
            linked(ModIds.CASUALNESS_DELIGHT, "world_compendium/casualness_delight"),
            named(ModIds.FARM_AND_CHARM, "田园乐事", "Farm & Charm", "world_compendium/lets_do_cooking"),
            named(ModIds.CANDLELIGHT, "烛火晚宴", "Candlelight", "world_compendium/lets_do_cooking"),
            named(ModIds.BAKERY, "烘焙工坊", "Bakery", "world_compendium/lets_do_cooking"),
            linked(ModIds.MINERS_DELIGHT, "world_compendium/miners_delight"),
            linked(ModIds.CROCKPOT, "world_compendium/crock_pot"),
            linked(ModIds.IMMORTERS_DELIGHT, "world_compendium/immortalers_delight"),
            linked(ModIds.IRON_FURNACES, "world_compendium/iron_furnaces"),
            linked(ModIds.BETTER_FURNACES, "world_compendium/better_furnaces"),
            linked("brickfurnace", "world_compendium/brick_furnace"),
            linked("cosmopolitan", "world_compendium/cosmopolitan"),
            linked("rustic_engineer", "world_compendium/rustic_engineer"),
            linked(ModIds.QUARK, "world_compendium/quark"),
            linked(ModIds.TETRA, "world_compendium/tetra"),
            linked(ModIds.SLASHBLADE, "world_compendium/slashblade"),
            linked(ModIds.TACZ, "world_compendium/tacz"),
            linked(ModIds.AVARITIA, "world_compendium/avaritia"),
            linked(ModIds.UNTIL_ETERNITY, "world_compendium/until_eternity"),
            linked(ModIds.DISTANT_WORLDS, "world_compendium/distant_worlds"),
            linked(ModIds.BIOMANCY, "world_compendium/biomancy"),
            linked(ModIds.LYCHEE, "world_compendium/lychee"),
            linked(ModIds.FARMINGFORBLOCKHEADS, "world_compendium/farming_for_blockheads"),
            linked(ModIds.PMMO, "world_compendium/pmmo"),
            linked(ModIds.CRABBERS_DELIGHT, "world_compendium/crabbers_delight"),
            named(ModIds.TERRA_CURIO, "泰拉饰品", "Terra Curio", "world_compendium/terra_confluence"),
            named(ModIds.CONFLUENCE, "汇流来世", "Confluence", "world_compendium/terra_confluence"),
            named("terra_equipment", "泰拉装备", "Terra Equipment", "world_compendium/terra_confluence"),
            named("wizard_terra_cuiros", "巫师泰拉饰品", "Wizard Terra Curios", "world_compendium/terra_confluence"),
            linked("the_long_travail", "world_compendium/the_long_travail")
    );

    private static final Map<String, String> ENTRY_NAME_CACHE = new HashMap<>();
    private static String cachedLangDir = "";
    @Nullable
    private static ResourceManager cachedResourceManager;

    private String title = "";
    private String body = "";

    @Override
    public void setup(Level level, IVariableProvider variables) {
        String mode = variables.has("mode") ? variables.get("mode").asString("mods_core") : "mods_core";
        String titleKey = variables.has("title")
                ? variables.get("title").asString("patchouli.rs_integration.template.live_status.title")
                : "patchouli.rs_integration.template.live_status.title";
        this.title = I18n.exists(titleKey) ? I18n.get(titleKey) : titleKey;
        this.body = switch (mode) {
            case "config" -> buildConfigBody();
            case "mods_magic" -> buildModGroupBody(MAGIC_MODS);
            case "mods_craft" -> buildModGroupBody(CRAFT_MODS);
            default -> buildModGroupBody(CORE_MODS);
        };
    }

    @Override
    public IVariable process(Level level, String key) {
        return switch (key) {
            case "title" -> IVariable.wrap(title);
            case "body" -> IVariable.wrap(body);
            default -> IVariable.empty();
        };
    }

    private static String buildModGroupBody(List<TrackedMod> group) {
        ModList mods = ModList.get();
        boolean zh = "zh".equals(I18n.get("patchouli.rs_integration.template.live_status.lang"));
        List<String> formatted = new ArrayList<>();
        if (mods != null) {
            for (TrackedMod tracked : group) {
                if (!mods.isLoaded(tracked.modId())) continue;
                // 仅在依赖模组已加载时展示（如 玉 仅针对诡厄女巫坩埚生效）或激活跳转链接，避免指向隐藏条目。
                if ("jade".equals(tracked.modId()) && !mods.isLoaded(ModIds.GOETY)) continue;
                String label = resolveLabel(tracked, zh);
                String link = resolveAvailableLink(mods, tracked);
                if (link != null) {
                    formatted.add("$(l:" + link + ")" + label + "$()");
                } else {
                    formatted.add(label);
                }
            }
        }
        if (formatted.isEmpty()) {
            return I18n.get("patchouli.rs_integration.template.live_status.group_empty");
        }

        StringBuilder sb = new StringBuilder();
        sb.append(I18n.get("patchouli.rs_integration.template.live_status.group_count", formatted.size()))
                .append("$(br2)");
        // 少于等于 8 项时逐行清晰展示；超多模组整合包下自动每行并排两项，避免撑出页面底边。
        if (formatted.size() <= 8) {
            for (String item : formatted) {
                sb.append("$(li)").append(item);
            }
        } else {
            for (int i = 0; i < formatted.size(); i += 2) {
                sb.append("$(li)").append(formatted.get(i));
                if (i + 1 < formatted.size()) {
                    sb.append(" · ").append(formatted.get(i + 1));
                }
            }
        }
        return sb.toString();
    }

    private static String resolveLabel(TrackedMod tracked, boolean zh) {
        String explicit = zh ? tracked.zhName() : tracked.enName();
        if (explicit != null && !explicit.isBlank()) {
            return explicit;
        }
        if (tracked.entryLink() != null) {
            String fromEntry = loadEntryTitle(tracked.entryLink(), zh);
            if (fromEntry != null && !fromEntry.isBlank()) {
                return fromEntry;
            }
        }
        return tracked.modId();
    }

    @Nullable
    private static String loadEntryTitle(String entryLink, boolean zh) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        ResourceManager rm = mc.getResourceManager();
        String langDir = zh ? "zh_cn" : "en_us";
        if (rm != cachedResourceManager || !langDir.equals(cachedLangDir)) {
            ENTRY_NAME_CACHE.clear();
            cachedResourceManager = rm;
            cachedLangDir = langDir;
        }
        return ENTRY_NAME_CACHE.computeIfAbsent(entryLink, link -> readEntryNameFromResource(rm, langDir, link));
    }

    @Nullable
    private static String readEntryNameFromResource(ResourceManager rm, String langDir, String entryLink) {
        String name = readNameAt(rm, langDir, entryLink);
        if (name == null && !"en_us".equals(langDir)) {
            name = readNameAt(rm, "en_us", entryLink);
        }
        return name;
    }

    @Nullable
    private static String readNameAt(ResourceManager rm, String langDir, String entryLink) {
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                RSIntegrationMod.MOD_ID,
                "patchouli_books/resonance_journal/" + langDir + "/entries/" + entryLink + ".json");
        Optional<Resource> resource = rm.getResource(location);
        if (resource.isEmpty()) return null;
        try (Reader reader = resource.get().openAsReader()) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) return null;
            JsonObject obj = parsed.getAsJsonObject();
            return obj.has("name") ? obj.get("name").getAsString() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String buildConfigBody() {
        List<String> lines = new ArrayList<>();
        List<? extends String> freeWater = RSIntegrationConfig.SERVER_SPEC.isLoaded()
                ? RSIntegrationConfig.FREE_WATER_MACHINES.get()
                : RSIntegrationConfig.DEFAULT_FREE_WATER_MACHINES;
        lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.free_water", freeWater.size()));

        boolean binding = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_BINDING.get());
        boolean autoEat = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_AUTO_EAT.get());
        boolean transfer = !RSIntegrationConfig.COMMON_SPEC.isLoaded()
                || Boolean.TRUE.equals(RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER.get());
        lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.features",
                onOff(binding), onOff(transfer), onOff(autoEat)));

        ModList mods = ModList.get();
        if (mods != null && mods.isLoaded(ModIds.GOETY)) {
            int candles = RSIntegrationConfig.COMMON_SPEC.isLoaded()
                    ? RSIntegrationConfig.GOETY_BRAZIER_VIRTUAL_CANDLE_COUNT.get()
                    : RSIntegrationConfig.GOETY_BRAZIER_VIRTUAL_CANDLE_COUNT.getDefault();
            String cauldronState = onOff(RSIntegrationConfig.isGoetyCauldronEnabled());
            lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.goety", cauldronState, candles));
        }
        if (mods != null && mods.isLoaded(ModIds.REFINED_STORAGE)) {
            String manipState = onOff(RSStorageConfig.enabled(RSStorageConfig.FAST_DISK_MANIPULATOR));
            int itemTypes = RSStorageConfig.diskLimit(RSStorageConfig.DISK_ITEM_ENTRIES);
            int fluidTypes = RSStorageConfig.diskLimit(RSStorageConfig.DISK_FLUID_ENTRIES);
            lines.add("$(li)" + I18n.get("patchouli.rs_integration.template.live_status.rs_storage",
                    manipState, itemTypes, fluidTypes));
        }
        return String.join("", lines) + "$(br2)" + I18n.get("patchouli.rs_integration.template.live_status.hint");
    }

    @Nullable
    private static String resolveAvailableLink(ModList mods, TrackedMod tracked) {
        String link = tracked.entryLink();
        if (link == null) return null;
        if ("daily_utilities/backpack_rs_upgrades".equals(link)) {
            return (mods.isLoaded(ModIds.SOPHISTICATED_BACKPACKS) && mods.isLoaded(ModIds.REFINED_STORAGE)) ? link : null;
        }
        if (tracked.requiredModForEntry() != null && !mods.isLoaded(tracked.requiredModForEntry())) {
            return null;
        }
        return link;
    }

    private static String onOff(boolean enabled) {
        return I18n.get(enabled
                ? "patchouli.rs_integration.template.live_status.on"
                : "patchouli.rs_integration.template.live_status.off");
    }
}
