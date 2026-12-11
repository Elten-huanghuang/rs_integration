package com.huanghuang.rsintegration;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.registry.ModType;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalogSyncPacket;
import com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapRecipeResolver;
import com.huanghuang.rsintegration.recipe.RecipeOutputIdentity;
import com.huanghuang.rsintegration.crafting.recovery.delivery.FluidRecoveryDelivery;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.SophisticatedBackpacksItems;
import com.huanghuang.rsintegration.reflection.ContractValidation;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskEnabledCondition;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridUpdatePacket;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.aether.AetherRSModule;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisRSModule;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksRSModule;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsNouveauRSModule;
import com.huanghuang.rsintegration.mods.avaritia.AvaritiaRSModule;
import com.huanghuang.rsintegration.mods.untileternity.UntilEternityRSModule;
import com.huanghuang.rsintegration.mods.confluence.ConfluenceRSModule;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRSModule;
import com.huanghuang.rsintegration.mods.farmandcharm.FarmAndCharmRSModule;
import com.huanghuang.rsintegration.mods.bossesdelight.BossesDelightRSModule;
import com.huanghuang.rsintegration.mods.casualnessdelight.CasualnessDelightRSModule;
import com.huanghuang.rsintegration.mods.cthulhucreatures.CthulhuCreaturesRSModule;
import com.huanghuang.rsintegration.mods.distantworlds.DistantWorldsRSModule;
import com.huanghuang.rsintegration.mods.eidolon.EidolonRSModule;
import com.huanghuang.rsintegration.mods.farmersdelight.FarmersDelightRSModule;
import com.huanghuang.rsintegration.mods.dungeonsdelight.DungeonsDelightRSModule;
import com.huanghuang.rsintegration.mods.farmersrespite.FarmersRespiteRSModule;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRSModule;
import com.huanghuang.rsintegration.mods.embers.EmbersMachinesRSModule;
import com.huanghuang.rsintegration.mods.farmingforblockheads.FarmingForBlockheadsRSModule;
import com.huanghuang.rsintegration.mods.forbidden.FARSModule;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulBackends;
import com.huanghuang.rsintegration.magic.MagicResourceTaskLedger;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackendHealth;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackends;
import com.huanghuang.rsintegration.magic.route.AuthorityPolicy;
import com.huanghuang.rsintegration.magic.route.MagicResourceRouter;
import com.huanghuang.rsintegration.mods.goety.GoetyRSModule;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.mods.immortalersdelight.ImmortalersDelightRSModule;
import com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesRSModule;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRSModule;
import com.huanghuang.rsintegration.mods.apprenticecodex.ApprenticeCodexRSModule;
import com.huanghuang.rsintegration.mods.isscsw.IssCswRSModule;
import com.huanghuang.rsintegration.mods.malum.MalumRSModule;
import com.huanghuang.rsintegration.mods.lychee.LycheeRSModule;
import com.huanghuang.rsintegration.mods.pmmo.PmmoRSModule;
import com.huanghuang.rsintegration.mods.botania.BotaniaRSModule;
import com.huanghuang.rsintegration.mods.biomancy.BiomancyRSModule;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladeRSModule;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualsRSModule;
import com.huanghuang.rsintegration.mods.tacz.TaczRSModule;
import com.huanghuang.rsintegration.mods.touhoulittlemaid.TlmRSModule;
import com.huanghuang.rsintegration.mods.wizardsreborn.WizardsRebornRSModule;
import com.huanghuang.rsintegration.mods.youkaishomecoming.YoukaisHomecomingRSModule;
import com.huanghuang.rsintegration.mods.wishingfountain.WishingFountainRSModule;
import com.huanghuang.rsintegration.mods.quark.QuarkRSModule;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBinding;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.bd.BeyondDimensionsBindingHook;
import com.huanghuang.rsintegration.network.binding.BindingSyncRequestRateLimiter;
import com.huanghuang.rsintegration.network.binding.ExplicitMachineBindingPacket;
import com.huanghuang.rsintegration.network.binding.MachineBindingSnapshotService;
import com.huanghuang.rsintegration.network.binding.MachineBindingSyncBridge;
import com.huanghuang.rsintegration.network.binding.MachineRenamePacket;
import com.huanghuang.rsintegration.network.binding.NearbyBindingRequestPacket;
import com.huanghuang.rsintegration.network.gui.RemoteGuiAuth;
import com.huanghuang.rsintegration.feature.autoeat.network.AutoEatNetworkHandler;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatEngine;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatRateLimiter;
import com.huanghuang.rsintegration.feature.foodorder.FoodOrderEvents;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderNetworkHandler;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.feature.experience.ExperienceFluids;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandService;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryClient;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryEvents;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryNetworkHandler;
import com.huanghuang.rsintegration.feature.update.UpdateCheckClient;
import com.huanghuang.rsintegration.client.storage.StorageClientBootstrap;
import com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmService;
import com.huanghuang.rsintegration.feature.ftbquests.ClaimAllChainService;
import com.huanghuang.rsintegration.feature.ftbquests.ExternalItemProgressBridge;
import com.huanghuang.rsintegration.feature.ftbquests.FtbQuestCuriosScanEvents;
import com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanService;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.crafting.external.ExternalOperationRecoveryService;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationModePacket;
import com.huanghuang.rsintegration.network.craftingstation.StonecutterRecipeSelectPacket;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationJeiTransferPacket;
import com.huanghuang.rsintegration.network.craftingstation.AnvilNamePacket;
import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.enchanting.client.EnchantingRestockClient;
import com.huanghuang.rsintegration.feature.goety.GoetyCauldronFeature;
import com.huanghuang.rsintegration.network.machine.MachineNetworkHandler;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyLock;
import com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesBatchDelegate;
import com.huanghuang.rsintegration.mods.jei.support.JeiCheatDropPacket;
import com.huanghuang.rsintegration.mods.jei.support.JeiStoragePullPacket;
import com.huanghuang.rsintegration.mods.rs.recentsearch.RecentSearchClient;
import com.huanghuang.rsintegration.network.packet.ConfigSyncPacket;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryPacket;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryResyncRequestPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelNetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.feature.resonance.network.ResonanceNetworkHandler;
import com.huanghuang.rsintegration.network.sync.StorageSearchTextPacket;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransferPacket;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.mods.enigmaticlegacy.EnigmaticLegacyPlanning;
import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.reforging.client.ReforgingRestockClient;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageResolvers;
import com.huanghuang.rsintegration.feature.resonance.bd.BDResonanceDiskAccess;
import com.huanghuang.rsintegration.feature.resonance.bd.BDResonanceDiskItem;
import com.huanghuang.rsintegration.feature.resonance.passive.PassiveEffectEngine;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventorySyncManager;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.machine.client.MachineFavoritesClient;
import com.huanghuang.rsintegration.feature.sidepanel.client.WorldPickClient;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendLoadResult;
import com.huanghuang.rsintegration.storage.StorageBackendRuntime;
import com.huanghuang.rsintegration.client.transfer.ContainerTransferClient;
import com.huanghuang.rsintegration.network.transfer.ContainerTransferNetworkHandler;
import com.huanghuang.rsintegration.network.transfer.StoreAllPacket;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.villager.client.VillagerRestockClient;
import com.huanghuang.rsintegration.feature.villager.tradelock.VillagerTradeLockService;
import com.huanghuang.rsintegration.feature.villager.tradelock.VillagerTradeLockSnapshotPacket;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.RSIIntegrationServices;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorMenus;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.config.Configurator;

@Mod(RSIntegrationMod.MOD_ID)
public final class RSIntegrationMod {
    private static final Set<String> REVIEWED_PURE_PROJECTION_TYPES = Set.of(
            "aether", "aether_altar", "aether_freezer", "aether_incubator",
            "aetherworks_anvil", "aetherworks_tool_station",
            "apotheosis_fletching", "apotheosis_gem_cutting", "apotheosis_library",
            "ars_nouveau_apparatus", "ars_nouveau_imbuement", "ars_nouveau_scribes_table",
            "avaritia_crafting", "avaritia_gui", "avaritia_smithing",
            "botania_apothecary", "botania_brewery", "botania_elven_trade",
            "botania_mana_pool", "botania_pure_daisy", "botania_runic_altar",
            "botania_terra_plate", "mythicbotany_mana_infuser",
            "confluence", ModIds.CRABBERS_DELIGHT, "crockpot",
            "distant_worlds_lithum_altar", "eidolon", "eidolon_worktable",
            "farmersdelight", "farmersdelight_cooking_pot", "miners_delight_copper_pot",
            "twilightdelight_fiery_cooking_pot",
            "farmersdelight_skillet", "farmersrespite", "farmersrespite_kettle",
            "farm_and_charm_cooking_pot", "farm_and_charm_roaster", "candlelight_cooking_pot",
            "bakery_cooking_pot",
            "bosses_delight_soul_cooking_pot", "casualness_delight_deep_frying_pan",
            "forbidden_arcanus", "forbidden_arcanus_clibano", "goety", "goety_brazier",
            "goety_cursed_infuser", "immortalers_delight",
            "immortalers_delight_hot_spring", "ironfurnaces_blast_furnace",
            "ironfurnaces_furnace", "ironfurnaces_smoker", "lychee_item_inside_virtual",
            "lychee_block_interacting",
            "malum", "malum_runic_workbench", "malum_spirit_crucible",
            "malum_void_favor_virtual", "slashblade", "smithing", "tacz",
            "touhou_little_maid", "vanilla_anvil", "vanilla_blast_furnace",
            "until_eternity_end_crafting",
            "vanilla_brewing_stand", "vanilla_campfire", "vanilla_furnace",
            "vanilla_smoker", "vanilla_stonecutter", "wizards_reborn",
            "irons_spellbooks_scroll_forge", "irons_spellbooks_arcane_anvil",
            "apprenticecodex_spellcaster_workbench",
            "iss_csw_spell_forge",
            "youkaishomecoming", "youkaishomecoming_cooking_large",
            "youkaishomecoming_cooking_short", "youkaishomecoming_cooking_small",
            "youkaishomecoming_cuisine", "youkaishomecoming_ferment",
            "youkaishomecoming_kettle", "youkaishomecoming_moka",
            "youkaishomecoming_steamer", "wishing_fountain");

    public static final String MOD_ID = RsiCore.MOD_ID;
    public static final String MOD_NAME = RsiCore.MOD_NAME;
    public static final Logger LOGGER = RsiCore.LOGGER;
    public static final int[] RS_FLOW_COLORS = RsiCore.RS_FLOW_COLORS;
    public static final StorageBackendRuntime STORAGE_BACKENDS = StorageBackendRuntime.global();
    /** 魔法资源到存储后端的路由；内置后端在 onCommonSetup 里注册。 */
    public static final MagicResourceRouter MAGIC_ROUTER = MagicResourceRouter.global();

    public static void refreshConfigCache() {
        RsiCore.setVerboseLogging(RSIntegrationConfig.DIAGNOSTIC_VERBOSE_LOGGING.get());
    }

    /** 仅当诊断详细日志已启用时输出。 */
    public static void debug(String format, Object... args) {
        RsiCore.debug(format, args);
    }

    /** 在热路径构造诊断参数前检查开关，避免无效字符串和展示物品计算。 */
    public static boolean isDebugLoggingEnabled() {
        return RsiCore.isDebugLoggingEnabled();
    }

    /** 按需获取当前模组事件总线，避免仅访问 RSIntegrationMod.LOGGER 时触发 Forge 加载上下文初始化。 */
    public static IEventBus modBus() {
        return RsiCore.modBus();
    }

    private record ModuleEntry(String modId, ForgeConfigSpec.BooleanValue configFlag,
                               Supplier<IModIntegration> supplier) {}

    private static final List<ModuleEntry> MODULES = List.of(
            new ModuleEntry(ModIds.GOETY, RSIntegrationConfig.ENABLE_GOETY,
                    () -> GoetyRSModule.INSTANCE),
            new ModuleEntry(ModIds.MALUM, RSIntegrationConfig.ENABLE_MALUM,
                    () -> MalumRSModule.INSTANCE),
            new ModuleEntry(ModIds.BOTANIA, RSIntegrationConfig.ENABLE_BOTANIA,
                    () -> BotaniaRSModule.INSTANCE),
            new ModuleEntry(ModIds.EIDOLON, RSIntegrationConfig.ENABLE_EIDOLON,
                    () -> EidolonRSModule.INSTANCE),
            new ModuleEntry(ModIds.FORBIDDEN_ARCANUS, RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS,
                    () -> FARSModule.INSTANCE),
            new ModuleEntry(ModIds.WIZARDS_REBORN, RSIntegrationConfig.ENABLE_WIZARDS_REBORN,
                    () -> WizardsRebornRSModule.INSTANCE),
            new ModuleEntry(ModIds.TOUHOU_LITTLE_MAID, RSIntegrationConfig.ENABLE_TOUHOU_LITTLE_MAID,
                    () -> TlmRSModule.INSTANCE),
            new ModuleEntry(ModIds.SRFIX, RSIntegrationConfig.ENABLE_SRFIX,
                    () -> SummoningRitualsRSModule.INSTANCE),
            new ModuleEntry(ModIds.EMBERS, RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY,
                    () -> EreAlchemyRSModule.INSTANCE),
            new ModuleEntry(ModIds.EMBERS, RSIntegrationConfig.ENABLE_EMBERS_MACHINES,
                    () -> EmbersMachinesRSModule.INSTANCE),
            new ModuleEntry(ModIds.AETHERWORKS, RSIntegrationConfig.ENABLE_AETHERWORKS,
                    () -> AetherworksRSModule.INSTANCE),
            new ModuleEntry(ModIds.AETHER, RSIntegrationConfig.ENABLE_AETHER,
                    () -> AetherRSModule.INSTANCE),
            new ModuleEntry(ModIds.ARS_NOUVEAU, RSIntegrationConfig.ENABLE_ARS_NOUVEAU,
                    () -> ArsNouveauRSModule.INSTANCE),
            new ModuleEntry(ModIds.APOTHEOSIS, RSIntegrationConfig.ENABLE_APOTHEOSIS,
                    () -> ApotheosisRSModule.INSTANCE),
            new ModuleEntry(ModIds.IRONS_SPELLBOOKS, RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS,
                    () -> IronSpellBooksRSModule.INSTANCE),
            new ModuleEntry(ModIds.APPRENTICE_CODEX, RSIntegrationConfig.ENABLE_APPRENTICE_CODEX,
                    () -> ApprenticeCodexRSModule.INSTANCE),
            new ModuleEntry(ModIds.ISS_CSW, RSIntegrationConfig.ENABLE_ISS_CSW,
                    () -> IssCswRSModule.INSTANCE),
            new ModuleEntry(ModIds.CROCKPOT, RSIntegrationConfig.ENABLE_CROCKPOT,
                    () -> CrockPotRSModule.INSTANCE),
            new ModuleEntry(ModIds.FARM_AND_CHARM, RSIntegrationConfig.ENABLE_FARM_AND_CHARM,
                    () -> FarmAndCharmRSModule.INSTANCE),
            new ModuleEntry(ModIds.BOSSES_DELIGHT, RSIntegrationConfig.ENABLE_BOSSES_DELIGHT,
                    () -> BossesDelightRSModule.INSTANCE),
            new ModuleEntry(ModIds.CASUALNESS_DELIGHT, RSIntegrationConfig.ENABLE_CASUALNESS_DELIGHT,
                    () -> CasualnessDelightRSModule.INSTANCE),
            new ModuleEntry(ModIds.TACZ, RSIntegrationConfig.ENABLE_TACZ,
                    () -> TaczRSModule.INSTANCE),
            new ModuleEntry(ModIds.SLASHBLADE, RSIntegrationConfig.ENABLE_SLASHBLADE,
                    () -> SlashBladeRSModule.INSTANCE),
            new ModuleEntry(ModIds.AVARITIA, RSIntegrationConfig.ENABLE_AVARITIA,
                    () -> AvaritiaRSModule.INSTANCE),
            new ModuleEntry(ModIds.UNTIL_ETERNITY, RSIntegrationConfig.ENABLE_UNTIL_ETERNITY,
                    () -> UntilEternityRSModule.INSTANCE),
            new ModuleEntry(ModIds.CONFLUENCE, RSIntegrationConfig.ENABLE_CONFLUENCE,
                    () -> ConfluenceRSModule.INSTANCE),
            new ModuleEntry(ModIds.IMMORTERS_DELIGHT, RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT,
                    () -> ImmortalersDelightRSModule.INSTANCE),
            new ModuleEntry(ModIds.FARMERSDELIGHT, RSIntegrationConfig.ENABLE_FARMERSDELIGHT,
                    () -> FarmersDelightRSModule.INSTANCE),
            new ModuleEntry(ModIds.DUNGEONS_DELIGHT, RSIntegrationConfig.ENABLE_DUNGEONS_DELIGHT,
                    () -> DungeonsDelightRSModule.INSTANCE),
            new ModuleEntry(ModIds.YOUKAISHOMECOMING, RSIntegrationConfig.ENABLE_YOUKAISHOMECOMING,
                    () -> YoukaisHomecomingRSModule.INSTANCE),
            new ModuleEntry(ModIds.FARMERSRESPITE, RSIntegrationConfig.ENABLE_FARMERSRESPITE,
                    () -> FarmersRespiteRSModule.INSTANCE),
            new ModuleEntry(ModIds.IRON_FURNACES, RSIntegrationConfig.ENABLE_IRON_FURNACES,
                    () -> IronFurnacesRSModule.INSTANCE),
            new ModuleEntry(ModIds.DISTANT_WORLDS, RSIntegrationConfig.ENABLE_DISTANT_WORLDS,
                    () -> DistantWorldsRSModule.INSTANCE),
            new ModuleEntry(ModIds.LYCHEE, RSIntegrationConfig.ENABLE_LYCHEE,
                    () -> LycheeRSModule.INSTANCE),
            new ModuleEntry(ModIds.BIOMANCY, RSIntegrationConfig.ENABLE_BIOMANCY,
                    () -> BiomancyRSModule.INSTANCE),
            new ModuleEntry(ModIds.CTHULHU_CREATURES, RSIntegrationConfig.ENABLE_CTHULHU_CREATURES,
                    () -> CthulhuCreaturesRSModule.INSTANCE),
            new ModuleEntry(ModIds.PMMO, RSIntegrationConfig.ENABLE_PMMO,
                    () -> PmmoRSModule.INSTANCE),
            new ModuleEntry(ModIds.WISHING_FOUNTAIN, RSIntegrationConfig.ENABLE_WISHING_FOUNTAIN,
                    () -> WishingFountainRSModule.INSTANCE),
            new ModuleEntry(ModIds.QUARK, RSIntegrationConfig.ENABLE_QUARK,
                    () -> QuarkRSModule.INSTANCE)
    );

    public RSIntegrationMod() {
        IEventBus bus = modBus();
        if (ModList.get().isLoaded(ModIds.FARMERSRESPITE)) {
            // 原模组热可可配方引用 Forge 的可选牛奶流体，须在注册事件前启用。
            ForgeMod.enableMilkFluid();
        }
        RsiApiBootstrap.initialize();
        if (ModList.get().isLoaded(ModIds.GOETY)) {
            GoetyCauldronFeature.initialize(bus);
        }
        RSIntegrationConfig.register();
        RSStorageConfig.register();
        ModType.setCustomGuiModsSupplier(() -> RSIntegrationConfig.CUSTOM_GUI_MACHINE_MODS.get());
        bus.addListener((ModConfigEvent.Loading e) -> {
            RSIntegrationConfig.migratePlanningHudLayout(e.getConfig());
            if (e.getConfig().getSpec() == RSIntegrationConfig.COMMON_SPEC) {
                migrateCommonConfig(e.getConfig());
                refreshConfigCache();
            }
            if (e.getConfig().getType() == ModConfig.Type.SERVER) {
                migrateServerConfig(e.getConfig());
                CraftRequestCoordinator.reloadPlanningConfig();
            }
        });
        bus.addListener((ModConfigEvent.Reloading e) -> {
            if (e.getConfig().getSpec() == RSIntegrationConfig.COMMON_SPEC) {
                refreshConfigCache();
                if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
                    RSSidePanelNetworkHandler
                            .onSidePanelConfigReload();
                }
            }
            if (e.getConfig().getType() == ModConfig.Type.SERVER) {
                CraftRequestCoordinator.reloadPlanningConfig();
            }
            ExternalItemProgressBridge.refreshEnabled();
            broadcastConfigSync();
        });
        ForgeChunkManager.setForcedChunkLoadingCallback(
                MOD_ID, (level, ticketHelper) -> {});
        // 配置在模组构建后才加载，不能决定注册内容。
        if (ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) {
            SophisticatedBackpacksItems.init(bus);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            ModItems.setInfiniteDiskFactories(
                    RSOptionalBootstrap::createInfiniteWaterDisk,
                    RSOptionalBootstrap::createInfiniteLavaDisk);
        }
        ModItems.init(bus);
        DollRegistry.register(bus);
        ExperienceFluids.register(bus);
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSOptionalBootstrap.registerBlocks(bus);
            RSOptionalBootstrap.registerItems(bus);
            RSOptionalBootstrap.registerBindings();
            RsMonitorMenus.register(bus);
        }
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            ModItems.registerOptionalBeyondDimensions(bus,
                    BDResonanceDiskItem::new);
        }

        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> MinecraftForge.EVENT_BUS.addListener(UpdateCheckClient::onClientTick));
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> DollClientSetup.register(bus));
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> ContainerTransferClient::registerKeyMappings);
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> ClientEventBootstrap::register);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> RSOptionalBootstrap::registerClientKeyMappings);
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> RecentSearchClient::init);
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> RSOptionalBootstrap::registerClientEventSubscribers);
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> MachineFavoritesClient::init);
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> WorldPickClient::init);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> StorageClientBootstrap::register);
        }
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> ClientEventBootstrap::registerClientSetup);
        bus.addListener(this::onLoadComplete);

        bus.addListener(this::onCommonSetup);
        MinecraftForge.EVENT_BUS.addListener(
                (ServerStoppingEvent event) -> {
                    ExternalOperationRecoveryService.serverStopping(
                            event.getServer());
                    RsiApiBootstrap.stop();
                });
        MinecraftForge.EVENT_BUS.register(
                ExternalItemProgressBridge.class);
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            MinecraftForge.EVENT_BUS.register(
                    CheckmarkConfirmService.class);
            MinecraftForge.EVENT_BUS.register(
                    ClaimAllChainService.class);
            MinecraftForge.EVENT_BUS.register(
                    StorageQuestScanService.class);
            if (ModList.get().isLoaded(ModIds.CURIOS)) {
                MinecraftForge.EVENT_BUS.register(FtbQuestCuriosScanEvents.class);
            }
        }
    }

    private static void migrateCommonConfig(ModConfig config) {
        var currentPassiveItems = RSIntegrationConfig.PASSIVE_TICK_ITEMS.get();
        var migratedPassiveItems = RSIntegrationConfig.migratePassiveTickItems(currentPassiveItems);
        if (migratedPassiveItems.equals(currentPassiveItems)) return;

        RSIntegrationConfig.PASSIVE_TICK_ITEMS.set(migratedPassiveItems);
        LOGGER.info("[RSI-Config] Enabled Composite Material Totem of Blessing resonance support");
        config.save();
    }

    private static void migrateServerConfig(ModConfig config) {
        int schema = RSIntegrationConfig.SERVER_CONFIG_SCHEMA_VERSION.get();
        if (schema >= RSIntegrationConfig.SERVER_CONFIG_SCHEMA) return;

        var currentFreeWater = RSIntegrationConfig.FREE_WATER_MACHINES.get();
        var migratedFreeWater = RSIntegrationConfig.migrateFreeWaterMachines(schema, currentFreeWater);
        if (!migratedFreeWater.equals(currentFreeWater)) {
            RSIntegrationConfig.FREE_WATER_MACHINES.set(migratedFreeWater);
            LOGGER.info("[RSI-Config] 已更新机器免费补水默认列表");
        }

        int currentMax = RSIntegrationConfig.REPEAT_COUNT_MAX.get();
        int migratedMax = RSIntegrationConfig.migrateRepeatCountMax(schema, currentMax);
        if (migratedMax != currentMax) {
            RSIntegrationConfig.REPEAT_COUNT_MAX.set(migratedMax);
            LOGGER.info("[RSI-Config] 已迁移制作次数上限 repeatCountMax：{} -> {}",
                    currentMax, migratedMax);
        }
        var currentAdapters = RSIntegrationConfig.ANVIL_MEMORY_ADAPTERS.get();
        var migratedAdapters = RSIntegrationConfig.migrateAnvilMemoryAdapters(schema, currentAdapters);
        if (!migratedAdapters.equals(currentAdapters)) {
            RSIntegrationConfig.ANVIL_MEMORY_ADAPTERS.set(migratedAdapters);
            LOGGER.info("[RSI-Config] Enabled new anvil memory adapters: {}", migratedAdapters);
        }
        int currentTypedTimeout = RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.get();
        int migratedTypedTimeout = RSIntegrationConfig.migrateTypedPreviewTimeoutMs(
                schema, currentTypedTimeout);
        if (migratedTypedTimeout != currentTypedTimeout) {
            RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.set(migratedTypedTimeout);
            LOGGER.info("[RSI-Config] Migrated craftingTypedPreviewTimeoutMs from 50 to {}",
                    migratedTypedTimeout);
        }
        int currentPureTimeout = RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS.get();
        int migratedPureTimeout = RSIntegrationConfig.migratePurePlanningTimeoutMs(
                schema, currentPureTimeout);
        if (migratedPureTimeout != currentPureTimeout) {
            RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS.set(migratedPureTimeout);
            LOGGER.info("[RSI-Config] Migrated craftingPurePlanningTimeoutMs from 500 to {}",
                    migratedPureTimeout);
        }
        int currentPlanCacheTtl = RSIntegrationConfig.CRAFTING_PLAN_CACHE_TTL_MS.get();
        int migratedPlanCacheTtl = RSIntegrationConfig.migratePlanCacheTtlMs(
                schema, currentPlanCacheTtl);
        if (migratedPlanCacheTtl != currentPlanCacheTtl) {
            RSIntegrationConfig.CRAFTING_PLAN_CACHE_TTL_MS.set(migratedPlanCacheTtl);
            LOGGER.info("[RSI-Config] Migrated craftingPlanCacheTtlMs from 500 to {}",
                    migratedPlanCacheTtl);
        }
        RSIntegrationConfig.SERVER_CONFIG_SCHEMA_VERSION
                .set(RSIntegrationConfig.SERVER_CONFIG_SCHEMA);
        config.save();
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        VirtualRecipeCatalogs.registerCatalogProjector(RecipeIndex::projectCatalogRecipe);
        event.enqueueWork(() -> CraftingHelper.register(new UnifiedDiskEnabledCondition.Serializer()));
        com.huanghuang.rsintegration.mods.ironsspellbooks.InkBottleFluidHandler.register();
        com.huanghuang.rsintegration.mods.ironsspellbooks.AlchemistBottleSupport.register();
        com.huanghuang.rsintegration.mods.lychee.LycheeVirtualCatalysts.register();
        com.huanghuang.rsintegration.mods.embers.EreAlchemyDelegateMode.register();
        com.huanghuang.rsintegration.crafting.recovery.delivery.FluidVoucherRecovery.install();
        VanillaBrewingCatalog.registerCatalog(VirtualRecipeCatalogs.server());
        FluidContainerCatalog.registerCatalog(VirtualRecipeCatalogs.server());
        StorageBackendLoadResult rsBackend = STORAGE_BACKENDS.load(
                StorageBackendDescriptors.REFINED_STORAGE);
        if (rsBackend.loaded()) {
            LOGGER.info("[RSI-Storage] Registered backend {}", rsBackend.backendId());
        } else {
            LOGGER.warn("[RSI-Storage] Backend {} was not registered: {}",
                    rsBackend.backendId(), rsBackend.status());
        }
        StorageBackendLoadResult bdBackend = STORAGE_BACKENDS.load(
                StorageBackendDescriptors.BEYOND_DIMENSIONS);
        if (bdBackend.loaded()) {
            LOGGER.info("[RSI-Storage] Registered backend {}", bdBackend.backendId());
            AltarBindingRegistry.registerHook(
                    AltarBinding.BD_NETWORK,
                    BeyondDimensionsBindingHook.INSTANCE);
        } else {
            LOGGER.info("[RSI-Storage] Optional backend {} was not registered: {}",
                    bdBackend.backendId(), bdBackend.status());
        }
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            try {
                Class<?> type = Class.forName(
                        "com.huanghuang.rsintegration.api.magic.BdMagicApi");
                type.getMethod("installHandlers").invoke(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                LOGGER.warn("[RSI-BD] BD Key 别名 handler 安装失败: {}",
                        unavailable.toString());
            }
        }
        if (ModList.get().isLoaded(ModIds.PROFOUND_CURSE)) {
            try {
                Class<?> type = Class.forName(
                        "com.huanghuang.rsintegration.mods.profoundcurse.ProfoundCurseApiIntegration");
                type.getMethod("register").invoke(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                LOGGER.error("[RSI-ProfoundCurse] 公共 API 兼容注册失败: {}",
                        unavailable.toString());
            }
        }
        if (!ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            LOGGER.info("[RSI-Storage] Refined Storage is absent; storage operations stay disabled, but cross-mod recipe and JEI metadata remain registered.");
        }
        // RS 与 BD 灵魂后端独立注册，各自只在 Goety 和对应存储模组同时存在时启用。
        GoetySoulBackends.register();
        // 魔法资源路由表：只装声明式描述符，不触碰任何库存，所以放在通用初始化里是安全的。
        MagicStorageBackends.registerBuiltIns(MAGIC_ROUTER);
        MAGIC_ROUTER.logRouteTable();
        MagicStorageBackendHealth.warnOnMissingBackend(MAGIC_ROUTER);
        // 配置里指名的权威后端只在「没有后端声明管辖」时兜底。
        MAGIC_ROUTER.setPolicy(AuthorityPolicy.pinned(
                RSIntegrationConfig.magicResourcePinnedBackend()));
        ExternalItemProgressBridge.initialize();
        EnigmaticLegacyPlanning.register();
        HistoryStagesCompat.registerRecipeGate();
        for (ModuleEntry entry : MODULES) {
            if (!entry.configFlag().get()) continue;
            IModIntegration module = entry.supplier().get();
            if (module.modIds().stream().noneMatch(id -> ModList.get().isLoaded(id))) continue;
            module.registerModType();
            module.registerBindingTargets();
            module.registerRecipeHandler();
            module.registerNetworkPackets();
            module.initCommon();
            Supplier<DistExecutor.SafeRunnable> clientInit = module.clientInitSupplier();
            if (clientInit != null) {
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> clientInit.get()::run);
            }
        }

        if (enabled(RSIntegrationConfig.ENABLE_FARMINGFORBLOCKHEADS, ModIds.FARMINGFORBLOCKHEADS))
            FarmingForBlockheadsRSModule.initCommon();

        // 模组功能关闭时仍允许绑定匠作台。
        if (ModList.get().isLoaded(ModIds.CONFLUENCE)
                || ModList.get().isLoaded(ModIds.TERRA_CURIO)) {
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            ModIds.CONFLUENCE, ModType.byId("confluence"),
                            RSIntegrationConfig.ENABLE_CONFLUENCE,
                            List.of(
                                    "org.confluence.mod.block.WorkshopBlock",
                                    "org.confluence.terra_curio.block.WorkshopBlock"
                            ),
                            "confluence", true
                    ));
        }

        if (ModList.get().isLoaded(ModIds.CRABBERS_DELIGHT)) {
            CrabTrapRecipeResolver.registerLookup(VirtualRecipeCatalogs.server());
            BatchDelegateRegistry.register(ModIds.CRABBERS_DELIGHT,
                    new String[]{
                            "com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapLootWrapper"
                    },
                    new String[]{"crab_trap", ModIds.CRABBERS_DELIGHT},
                    new String[]{ModIds.CRABBERS_DELIGHT},
                    BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapBatchDelegate"));
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            ModIds.CRABBERS_DELIGHT, ModType.byId(ModIds.CRABBERS_DELIGHT),
                            RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                            List.of("alabaster.crabbersdelight.common.block.CrabTrapBlock"),
                            ModIds.CRABBERS_DELIGHT, true
                    ));
        }

        if (RSIntegrationConfig.ENABLE_VANILLA_MACHINES.get()) {
            String delegateClass = "com.huanghuang.rsintegration.mods.vanilla.VanillaMachineBatchDelegate";
            String cookingDelegateClass = "com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate";

            // 閳光偓閳光偓 Furnace 閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓
            BatchDelegateRegistry.register("vanilla_furnace",
                    new String[]{
                            "net.minecraft.world.item.crafting.SmeltingRecipe",
                            "cech12.brickfurnace.crafting.BrickSmeltingRecipe"
                    },
                    new String[]{"furnace"},
                    new String[]{"vanilla_furnace"},
                    BatchDelegateRegistry.delegateSupplier(cookingDelegateClass));
            ModType.configureJei("vanilla_furnace",
                    new String[][]{
                            {"minecraft:smelting", "vanilla_furnace"},
                            {"brickfurnace:smelting", "vanilla_furnace"}
                    },
                    new String[][]{
                            {"net.minecraft.world.item.crafting.SmeltingRecipe", "vanilla_furnace"},
                            {"cech12.brickfurnace.crafting.BrickSmeltingRecipe", "vanilla_furnace"}
                    });
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_furnace"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.FurnaceBlock"),
                            "vanilla_furnace"));

            // 閳光偓閳光偓 Blast Furnace 閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓
            BatchDelegateRegistry.register("vanilla_blast_furnace",
                    new String[]{
                            "net.minecraft.world.item.crafting.BlastingRecipe",
                            "cech12.brickfurnace.crafting.BrickBlastingRecipe"
                    },
                    new String[]{"blast_furnace"},
                    new String[]{"vanilla_blast_furnace"},
                    BatchDelegateRegistry.delegateSupplier(cookingDelegateClass));
            ModType.configureJei("vanilla_blast_furnace",
                    new String[][]{
                            {"minecraft:blasting", "vanilla_blast_furnace"},
                            {"brickfurnace:blasting", "vanilla_blast_furnace"}
                    },
                    new String[][]{
                            {"net.minecraft.world.item.crafting.BlastingRecipe", "vanilla_blast_furnace"},
                            {"cech12.brickfurnace.crafting.BrickBlastingRecipe", "vanilla_blast_furnace"}
                    });
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_blast_furnace"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.BlastFurnaceBlock"),
                            "vanilla_blast_furnace"));

            // 閳光偓閳光偓 Smoker 閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓閳光偓
            BatchDelegateRegistry.register("vanilla_smoker",
                    new String[]{
                            "net.minecraft.world.item.crafting.SmokingRecipe",
                            "cech12.brickfurnace.crafting.BrickSmokingRecipe"
                    },
                    new String[]{"smoker"},
                    new String[]{"vanilla_smoker"},
                    BatchDelegateRegistry.delegateSupplier(cookingDelegateClass));
            ModType.configureJei("vanilla_smoker",
                    new String[][]{
                            {"minecraft:smoking", "vanilla_smoker"},
                            {"brickfurnace:smoking", "vanilla_smoker"}
                    },
                    new String[][]{
                            {"net.minecraft.world.item.crafting.SmokingRecipe", "vanilla_smoker"},
                            {"cech12.brickfurnace.crafting.BrickSmokingRecipe", "vanilla_smoker"}
                    });
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_smoker"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.SmokerBlock"),
                            "vanilla_smoker"));

            if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
                registerBdFurnaceBinding("vanilla_furnace", "NetFurnaceBlock");
                registerBdFurnaceBinding("vanilla_blast_furnace", "NetBlastFurnaceBlock");
                registerBdFurnaceBinding("vanilla_smoker", "NetSmokerBlock");
            }

            // 农夫乐事负责营火配方和绑定。若同时注册原版营火，同前缀的后注册类型会胜出，导致按错误类型查绑定。
            if (!ModList.get().isLoaded("farmersdelight")) {
                BatchDelegateRegistry.register("vanilla_campfire",
                        new String[]{"net.minecraft.world.item.crafting.CampfireCookingRecipe"},
                        new String[]{"campfire"},
                        new String[]{"vanilla_campfire"},
                        BatchDelegateRegistry.delegateSupplier(delegateClass));
                ModType.configureJei("vanilla_campfire",
                        new String[][]{{"minecraft:campfire_cooking", "vanilla_campfire"}},
                        new String[][]{{"net.minecraft.world.item.crafting.CampfireCookingRecipe", "vanilla_campfire"}});
                BindingEventHandler.registerTarget(
                        new BindingEventHandler.MachineBindingTarget(
                                "minecraft", ModType.byId("vanilla_campfire"),
                                RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                                List.of("net.minecraft.world.level.block.CampfireBlock"),
                                "vanilla_campfire", false));
            }

            BatchDelegateRegistry.register("vanilla_stonecutter",
                    new String[]{"net.minecraft.world.item.crafting.StonecutterRecipe"},
                    new String[]{"stonecutter"},
                    new String[]{"vanilla_stonecutter"},
                    BatchDelegateRegistry.delegateSupplier(delegateClass));
            ModType.configureJei("vanilla_stonecutter",
                    new String[][]{{"minecraft:stonecutting", "vanilla_stonecutter"}},
                    new String[][]{{"net.minecraft.world.item.crafting.StonecutterRecipe", "vanilla_stonecutter"}});
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_stonecutter"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.StonecutterBlock"),
                            "vanilla_stonecutter"));

            BatchDelegateRegistry.register("vanilla_brewing_stand",
                    new String[]{"com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeDefinition"},
                    new String[]{"brewing_stand"},
                    new String[]{"vanilla_brewing_stand"},
                    BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.vanilla.brewing.BrewingStandBatchDelegate"));
            ModType.configureJei("vanilla_brewing_stand",
                    new String[][]{{"minecraft:brewing", "vanilla_brewing_stand"}},
                    new String[][]{{"com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeDefinition",
                            "vanilla_brewing_stand"}});
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_brewing_stand"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.BrewingStandBlock"),
                            "vanilla_brewing_stand"));

            // 铁砧仅提供 JEI 远程打开入口。
            BatchDelegateRegistry.register("vanilla_anvil",
                    new String[0],
                    new String[]{"anvil"},
                    new String[]{"vanilla_anvil"},
                    BatchDelegateRegistry.delegateSupplier(delegateClass));
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("vanilla_anvil"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of("net.minecraft.world.level.block.AnvilBlock"),
                            "vanilla_anvil"));

            // 锻造台使用独立类型，避免沿用熔炉族的展示和绑定。
            BatchDelegateRegistry.register("smithing",
                    new String[]{
                            "net.minecraft.world.item.crafting.SmithingTransformRecipe",
                            "net.minecraft.world.item.crafting.SmithingTrimRecipe"
                    },
                    new String[]{"smithing_table"},
                    new String[]{"smithing"},
                    BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.vanilla.VanillaMachineBatchDelegate"));
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            "minecraft", ModType.byId("smithing"),
                            RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                            List.of(
                                    "net.minecraft.world.level.block.SmithingTableBlock"
                            ),
                            "smithing"
                    ));
        }

        // 附魔依赖玩家与种子，不是配方合成。仅注册可绑定、可远程打开的界面。
        BindingEventHandler.registerTarget(
                new BindingEventHandler.MachineBindingTarget(
                        "minecraft", ModType.CUSTOM_GUI,
                        RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                        List.of(), List.of("minecraft:enchanting_table"),
                        "custom_gui", true));

        if (ModList.get().isLoaded(ModIds.ENCHANTING_INFUSER)) {
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            ModIds.ENCHANTING_INFUSER, ModType.CUSTOM_GUI,
                            RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                            List.of(),
                            List.of("enchantinginfuser:enchanting_infuser",
                                    "enchantinginfuser:advanced_enchanting_infuser"),
                            "custom_gui", true));
        }

        // Tetra 加工台按方块 ID 精确绑定，只提供远程界面。
        if (ModList.get().isLoaded(ModIds.TETRA)) {
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            ModIds.TETRA, ModType.CUSTOM_GUI,
                            RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                            List.of(), List.of("tetra:basic_workbench", "tetra:forged_workbench"),
                            "custom_gui", true));
        }

        // Tetra 加工台按方块 ID 精确绑定，只提供远程界面。
        if (ModList.get().isLoaded(ModIds.TETRA)) {
            BindingEventHandler.registerTarget(
                    new BindingEventHandler.MachineBindingTarget(
                            ModIds.TETRA, ModType.CUSTOM_GUI,
                            RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                            List.of(), List.of("tetra:basic_workbench", "tetra:forged_workbench"),
                            "custom_gui", true));
        }

        if (RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC,
                RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER)
                && !StoreAllPacket.availableTargets().isEmpty()) {
            ContainerTransferNetworkHandler.register();
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> ContainerTransferClient::init);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> RSOptionalBootstrap::registerSidePanelClient);
            // 关闭侧栏时仍须注册共享 RS 通道。
            RSOptionalBootstrap.registerSidePanelCommon();
        }

        NearbyBindingRequestPacket.register();
        ExplicitMachineBindingPacket.register();
        MachineRenamePacket.register();
        // 统一注册机器交互与绑定同步包，RS 与 Beyond Dimensions 共用同一套协议。
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MachineNetworkHandler.registerPackets(NetworkHandler.CHANNEL);
            MachineNetworkHandler.registerEvents();
            MachineBindingSyncBridge.install(
                    player -> MachineNetworkHandler.sendCurrentState(player, true));
        }
        com.huanghuang.rsintegration.crafting.service.SupplementalPlanningCoordinator.installRuntimePorts();
        com.huanghuang.rsintegration.crafting.CraftFluidRecovery.registerDeliveryHook();
        com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints.registerRuntimeHooks();
        com.huanghuang.rsintegration.crafting.ExtractionLedger.registerBindingHook(
                new com.huanghuang.rsintegration.crafting.ExtractionLedger.BindingResolverHook() {
                    @Override public java.util.Optional<com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint> resolveBinding(
                            net.minecraft.server.level.ServerPlayer player,
                            @javax.annotation.Nullable net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                            @javax.annotation.Nullable net.minecraft.core.BlockPos pos) {
                        return com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints.resolveBinding(player, dim, pos);
                    }
                    @Override public net.minecraft.world.item.ItemStack tryExtractFromBindings(
                            net.minecraft.server.level.ServerPlayer player,
                            @javax.annotation.Nullable net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                            @javax.annotation.Nullable net.minecraft.core.BlockPos pos,
                            net.minecraft.world.item.crafting.Ingredient ingredient, int count) {
                        return com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.tryExtractFromBindings(player, dim, pos, ingredient, count);
                    }
                });
        com.huanghuang.rsintegration.crafting.service.CraftExecutionRequestService.registerFaModifierOpener(
                com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket::openSmithingForFaModifier);
        com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource.registerHook();
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.VanillaMachineRecipeHandler());
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler());
        com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler.registerTrimTargets();
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeHandler());
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipeHandler());
        com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.registerCompatibilityCheck(
                (recipe, type, blockKey) -> {
                    var handler = com.huanghuang.rsintegration.recipe.ModRecipeHandlers.claimFor(recipe).winner();
                    if (handler == null || handler.modType(recipe) == com.huanghuang.rsintegration.registry.ModType.GENERIC) {
                        handler = com.huanghuang.rsintegration.recipe.ModRecipeHandlers.handlerFor(type);
                    }
                    return handler == null || handler.isCompatibleBinding(recipe, blockKey);
                });
        com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBindingHandler.register();
        com.huanghuang.rsintegration.network.binding.BindingEventHandler.registerExcludedBlock(
                com.huanghuang.rsintegration.feature.goety.brewing.CauldronAccess::isTarget);
        com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport.registerBindingHook();
        com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime.registerBindingHook();
        com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog.registerHandlerValidator();
        com.huanghuang.rsintegration.network.binding.MachineBindingService.registerStorageDelegate();
        com.huanghuang.rsintegration.network.binding.BindingEventHandler.registerRootPosResolver();
        com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer.registerAuthenticatedMenuCheck();
        FluidContainerCatalogSyncPacket.register();
        com.huanghuang.rsintegration.crafting.wiring.CraftNetworkRegistry.register();
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            var ch = NetworkHandler.CHANNEL;
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.FTB_QUEST_SUBMISSION_REQUEST,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket.class,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket::encode,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket::decode,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.FTB_QUEST_MISSING_BOOKMARK,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket.class,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket::encode,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket::decode,
                    com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.FTB_QUEST_CONFIRM_CHECKMARKS,
                    com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmPacket.class,
                    com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmPacket::encode,
                    com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmPacket::decode,
                    com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(com.huanghuang.rsintegration.network.packet.NetworkPacketIds.FTB_QUEST_STORAGE_SCAN,
                    com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanPacket.class,
                    com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanPacket::encode,
                    com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanPacket::decode,
                    com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanPacket::handle,
                    java.util.Optional.of(net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER));
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            CraftingStationModePacket.register();
            StonecutterRecipeSelectPacket.register();
            CraftingStationJeiTransferPacket.register();
            AnvilNamePacket.register();
            UnifiedGridUpdatePacket.register();
            com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridActionPacket.register();
            com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridActionPacket.registerServerHandler((player, packet) -> {
                if (player.containerMenu instanceof com.refinedmods.refinedstorage.container.GridContainerMenu menu
                        && menu.containerId == packet.containerId()
                        && menu instanceof com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridMenuAccess access) {
                    var session = access.rsi$unifiedSession();
                    if (session != null) session.handle(packet);
                }
            });
            RSBulkTransferPacket.register();
        }
        // 共振存储由 RS 和更高维度共用，同步包独立于可选后端注册。
        ResonanceNetworkHandler.register();
        VillagerRestockNetworkHandler.register();
        EnchantingRestockNetworkHandler.register();
        VillagerTradeLockSnapshotPacket.register();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> VillagerRestockClient::init);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> EnchantingRestockClient::init);
        ReforgingRestockNetworkHandler.register();
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> ReforgingRestockClient::init);
        AnvilMemoryNetworkHandler.register();
        MinecraftForge.EVENT_BUS.register(AnvilMemoryEvents.class);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> AnvilMemoryClient::init);
        ConfigSyncPacket.register();
        JeiCheatDropPacket.register();
        JeiStoragePullPacket.register();
        StorageSearchTextPacket.register();
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.JEI_NETWORK_INVENTORY,
                JeiNetworkInventoryPacket.class,
                JeiNetworkInventoryPacket::encode,
                JeiNetworkInventoryPacket::decode,
                JeiNetworkInventoryPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.JEI_NETWORK_INVENTORY_RESYNC,
                JeiNetworkInventoryResyncRequestPacket.class,
                JeiNetworkInventoryResyncRequestPacket::encode,
                JeiNetworkInventoryResyncRequestPacket::decode,
                JeiNetworkInventoryResyncRequestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        MinecraftForge.EVENT_BUS.register(JeiNetworkInventorySyncManager.class);
        MinecraftForge.EVENT_BUS.register(PreviewInventorySyncManager.class);

        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MinecraftForge.EVENT_BUS.register(AltarBindingRegistry.class);
        }

        // 数据包重载时清理配方结果缓存，避免沿用旧配方的产物。
        MinecraftForge.EVENT_BUS.addListener((AddReloadListenerEvent e) -> {
            ModRecipeHandlers.clearResultCaches();
            RecipeOutputIdentity.clearHiddenOutputCache();
            CraftPlanningRevision.bump();
            RecipeIndex.invalidate();
        });

        MinecraftForge.EVENT_BUS.register(AsyncCraftManager.getInstance());
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> sp),
                        ConfigSyncPacket.fromServerConfig());
                MachineBindingSyncBridge.send(sp);
                sp.server.execute(() -> {
                    if (sp.hasDisconnected()) return;
                    int claimed = FluidRecoveryDelivery.claim(sp);
                    if (claimed > 0) {
                        CraftChatNotifier.sendInfo(sp, "rsi.fluid_recovery.claimed", claimed);
                    }
                });
            }
        });
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                AsyncCraftManager.getInstance().cancelAllForPlayer(sp.getUUID());
                AutoEatRateLimiter.onPlayerLogout(sp.getUUID());
                AutoEatEngine.onPlayerLogout(sp.getUUID());
                BindingSyncRequestRateLimiter.onPlayerLogout(sp.getUUID());
                MachineBindingSnapshotService.INSTANCE.forgetPlayer(sp.getUUID());
                CraftRequestCoordinator.onPlayerLogout(sp.getUUID());
                VillagerTradeLockService
                        .remove(sp.getUUID());
                RsiApiBootstrap.clearPlayer(
                        sp.getUUID());
            }
        });
        // 启动分片采集会话；完整配方扫描由后续 tick 逐步推进。
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {
            RsiApiBootstrap.resumeAfterStop();
            MaterialTransferAuditLedger.get(e.getServer()).replayRefunds(e.getServer());
            ExternalOperationRecoveryService.serverStarted(
                    e.getServer());
            RecipeIndex.warmUp(e.getServer().overworld());
        });
        // 重载事件在新配方生效后、发往客户端前触发，此时按新代际重建索引。
        MinecraftForge.EVENT_BUS.addListener((OnDatapackSyncEvent e) -> {
            if (e.getPlayer() == null) {
                CraftPlanningRevision.bump();
                RecipeIndex.invalidate();
                RecipeIndex.warmUp(e.getPlayerList().getServer().overworld());
            }
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) CraftRequestCoordinator.tickTypedPreviewRequests(e.getServer(), e.haveTime());
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) {
                RecipeIndex.tickWarmUp(e.getServer().overworld());
                if (RecipeIndex.isReady(e.getServer().overworld())) {
                    FluidContainerCatalog.publishStagedServerCatalog(e.getServer().overworld());
                } else if (RecipeIndex.generationBuildFailed()) {
                    FluidContainerCatalog.discardStagedServerCatalog();
                }
                RsiApiBootstrap.tick(
                        e.getServer().overworld());
                ExternalOperationRecoveryService.tick(
                        e.getServer());
                if ((e.getServer().getTickCount() & 3) == 0) {
                    MagicResourceTaskLedger.get(e.getServer()).tick(e.getServer());
                }
                AutoEatEngine.tick(e.getServer());
                CraftRequestCoordinator.tickWarmUpRequests(e.getServer());
            }
        });
        // 玩家跨维度时从旧网络注销存储监听，再注册到新网络。
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
                    RSOptionalBootstrap.onPlayerChangedDimension(sp);
                }
                MachineStatusCache.getInstance().clearDimension(e.getFrom().location());
            }
        });

        // 停服时中止活动合成链，退回已提交材料。
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> {
            CraftRequestCoordinator.cancelAllPlanning();
            RecipeIndex.invalidate();
            AsyncCraftManager.abortAll();
            CraftOutputInterceptor.clearAll();
            EreAlchemyLock.clearAll();
            if (ModList.get().isLoaded(ModIds.IRON_FURNACES)) {
                IronFurnacesBatchDelegate
                        .clearFactoryLeases();
            }
            RemoteGuiAuth.clearServerState();
            MachineBindingSnapshotService.INSTANCE.clear();
            if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
                RSOptionalBootstrap.clearServerState();
            }
            VillagerTradeLockService.clear();
        });

        // 远程界面通常持有区块票据；若机器区块仍被卸载（如其他模组强制卸载），关闭界面。
        MinecraftForge.EVENT_BUS.addListener(RemoteGuiAuth::onChunkUnload);

        AutoEatNetworkHandler.register();
        // 食物点单系统
        FoodOrderNetworkHandler.register();
        FoodOrderEvents.register();
        ExperienceWandNetwork.register();
        MinecraftForge.EVENT_BUS.register(ExperienceWandService.class);
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            ResonanceStorageResolvers.register(BDResonanceDiskAccess::resolve);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSOptionalBootstrap.registerCommon();
        } else if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MinecraftForge.EVENT_BUS.register(
                    PassiveEffectEngine.class);
        }

        ModType.confirmReviewedPureProjection(REVIEWED_PURE_PROJECTION_TYPES,
                "startup registry audit: standard machine lease, material transaction and output capture apply");
        ContractValidation.validateAll();

        LOGGER.info("{} initialized.", MOD_NAME);
    }

    private static void registerBdFurnaceBinding(String type, String blockClass) {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.BEYOND_DIMENSIONS, ModType.byId(type), RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                List.of("com.wintercogs.beyonddimensions.common.block." + blockClass), type));
    }

    private void onLoadComplete(final FMLLoadCompleteEvent event) {
        LOGGER.info("[RSI-API] freezing direct registrations");
        RSIIntegrationServices.freezeRegistration();
        LOGGER.info(
                "[RSI-API] registration accepted recipes={} machines={}",
                RSIIntegrationServices.recipeRegistrations().size(),
                RSIIntegrationServices.machineRegistrations().size());
        BatchDelegateRegistry.registerDelegate(ModType.EXTERNAL_INTEGRATION,
                com.huanghuang.rsintegration.crafting.external.ExternalIntegrationBatchDelegate::new);
        ExternalIntegrationRuntime.initialize();
    }

    private static boolean enabled(ForgeConfigSpec.BooleanValue config, String modId) {
        if (!ModList.get().isLoaded(modId)) return false;
        return config.get();
    }

    @SuppressWarnings("removal")
    private static void broadcastConfigSync() {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        var packet = ConfigSyncPacket.fromServerConfig();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }

}
