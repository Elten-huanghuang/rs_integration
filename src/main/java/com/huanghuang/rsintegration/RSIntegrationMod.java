package com.huanghuang.rsintegration;

import com.huanghuang.rsintegration.api.RSIIntegrationServices;
import com.huanghuang.rsintegration.feature.machinebinding.NearbyBindingResultPacket;
import com.huanghuang.rsintegration.client.storage.StorageClientBootstrap;
import com.huanghuang.rsintegration.client.transfer.ContainerTransferClient;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationBatchDelegate;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.crafting.external.ExternalOperationRecoveryService;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalogSyncPacket;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipeHandler;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.recovery.delivery.FluidRecoveryDelivery;
import com.huanghuang.rsintegration.crafting.recovery.delivery.FluidVoucherRecovery;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionRequestService;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.crafting.service.SupplementalPlanningCoordinator;
import com.huanghuang.rsintegration.crafting.wiring.CraftNetworkRegistry;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryClient;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryEvents;
import com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryNetworkHandler;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatEngine;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatRateLimiter;
import com.huanghuang.rsintegration.feature.autoeat.network.AutoEatNetworkHandler;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.feature.deepaether.DeepAetherRSModule;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.enchanting.client.EnchantingRestockClient;
import com.huanghuang.rsintegration.feature.experience.ExperienceFluids;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork;
import com.huanghuang.rsintegration.feature.experience.ExperienceWandService;
import com.huanghuang.rsintegration.feature.foodorder.FoodOrderEvents;
import com.huanghuang.rsintegration.feature.foodorder.network.FoodOrderNetworkHandler;
import com.huanghuang.rsintegration.feature.ftbquests.*;
import com.huanghuang.rsintegration.feature.goety.GoetyCauldronFeature;
import com.huanghuang.rsintegration.feature.goety.brewing.CauldronAccess;
import com.huanghuang.rsintegration.feature.patchouli.PatchouliCompat;
import com.huanghuang.rsintegration.feature.reforging.ReforgingRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.reforging.client.ReforgingRestockClient;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageResolvers;
import com.huanghuang.rsintegration.feature.resonance.bd.BDResonanceDiskAccess;
import com.huanghuang.rsintegration.feature.resonance.bd.BDResonanceDiskItem;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.feature.resonance.network.ResonanceNetworkHandler;
import com.huanghuang.rsintegration.feature.resonance.passive.PassiveEffectEngine;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelNetworkHandler;
import com.huanghuang.rsintegration.feature.worldpick.WorldPickPacket;
import com.huanghuang.rsintegration.feature.worldpick.client.WorldPickClient;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridActionPacket;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridUpdatePacket;
import com.huanghuang.rsintegration.feature.update.UpdateCheckClient;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockNetworkHandler;
import com.huanghuang.rsintegration.feature.villager.client.VillagerRestockClient;
import com.huanghuang.rsintegration.feature.villager.tradelock.VillagerTradeLockService;
import com.huanghuang.rsintegration.feature.villager.tradelock.VillagerTradeLockSnapshotPacket;
import com.huanghuang.rsintegration.machine.client.MachineFavoritesClient;
import com.huanghuang.rsintegration.magic.MagicResourceTaskLedger;
import com.huanghuang.rsintegration.magic.route.AuthorityPolicy;
import com.huanghuang.rsintegration.magic.route.MagicResourceRouter;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackendHealth;
import com.huanghuang.rsintegration.magic.route.MagicStorageBackends;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.aether.AetherRSModule;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksRSModule;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisRSModule;
import com.huanghuang.rsintegration.mods.apprenticecodex.ApprenticeCodexRSModule;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsNouveauRSModule;
import com.huanghuang.rsintegration.mods.avaritia.AvaritiaRSModule;
import com.huanghuang.rsintegration.mods.biomancy.BiomancyRSModule;
import com.huanghuang.rsintegration.mods.bossesdelight.BossesDelightRSModule;
import com.huanghuang.rsintegration.mods.botania.BotaniaRSModule;
import com.huanghuang.rsintegration.mods.create.CreateRSModule;
import com.huanghuang.rsintegration.mods.casualnessdelight.CasualnessDelightRSModule;
import com.huanghuang.rsintegration.mods.confluence.ConfluenceRSModule;
import com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapRecipeResolver;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRSModule;
import com.huanghuang.rsintegration.mods.cthulhucreatures.CthulhuCreaturesRSModule;
import com.huanghuang.rsintegration.mods.distantworlds.DistantWorldsRSModule;
import com.huanghuang.rsintegration.mods.dungeonsdelight.DungeonsDelightRSModule;
import com.huanghuang.rsintegration.mods.eidolon.EidolonRSModule;
import com.huanghuang.rsintegration.mods.embers.EmbersMachinesRSModule;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyDelegateMode;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyLock;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRSModule;
import com.huanghuang.rsintegration.mods.enigmaticlegacy.EnigmaticLegacyPlanning;
import com.huanghuang.rsintegration.mods.farmandcharm.FarmAndCharmRSModule;
import com.huanghuang.rsintegration.mods.farmersdelight.FarmersDelightRSModule;
import com.huanghuang.rsintegration.mods.farmersrespite.FarmersRespiteRSModule;
import com.huanghuang.rsintegration.mods.farmingforblockheads.FarmingForBlockheadsRSModule;
import com.huanghuang.rsintegration.mods.forbidden.FARSModule;
import com.huanghuang.rsintegration.mods.goety.GoetyRSModule;
import com.huanghuang.rsintegration.mods.goety.magic.GoetySoulBackends;
import com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.mods.immortalersdelight.ImmortalersDelightRSModule;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceBinding;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceHook;
import com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesBatchDelegate;
import com.huanghuang.rsintegration.mods.ironfurnaces.IronFurnacesRSModule;
import com.huanghuang.rsintegration.mods.ironsspellbooks.AlchemistBottleSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkBottleFluidHandler;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRSModule;
import com.huanghuang.rsintegration.mods.isscsw.IssCswRSModule;
import com.huanghuang.rsintegration.mods.jei.support.JeiCheatDropPacket;
import com.huanghuang.rsintegration.mods.jei.support.JeiStoragePullPacket;
import com.huanghuang.rsintegration.mods.lychee.LycheeRSModule;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualCatalysts;
import com.huanghuang.rsintegration.mods.malum.MalumRSModule;
import com.huanghuang.rsintegration.mods.pmmo.PmmoRSModule;
import com.huanghuang.rsintegration.mods.quark.QuarkRSModule;
import com.huanghuang.rsintegration.mods.lightmanscurrency.LightmansCurrencyRSModule;
import com.huanghuang.rsintegration.mods.rs.RSBulkTransferPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorMenus;
import com.huanghuang.rsintegration.mods.rs.recentsearch.RecentSearchClient;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladeRSModule;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.SophisticatedBackpacksItems;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualsRSModule;
import com.huanghuang.rsintegration.mods.tacz.TaczRSModule;
import com.huanghuang.rsintegration.mods.touhoulittlemaid.TlmRSModule;
import com.huanghuang.rsintegration.mods.untileternity.UntilEternityRSModule;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.mods.vanilla.VanillaMachineRecipeHandler;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeHandler;
import com.huanghuang.rsintegration.mods.wishingfountain.WishingFountainRSModule;
import com.huanghuang.rsintegration.mods.wizardsreborn.WizardsRebornRSModule;
import com.huanghuang.rsintegration.mods.youkaishomecoming.YoukaisHomecomingRSModule;
import com.huanghuang.rsintegration.network.binding.*;
import com.huanghuang.rsintegration.network.binding.bd.BeyondDimensionsBindingHook;
import com.huanghuang.rsintegration.network.craftingstation.AnvilNamePacket;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationJeiTransferPacket;
import com.huanghuang.rsintegration.network.craftingstation.CraftingStationModePacket;
import com.huanghuang.rsintegration.network.craftingstation.StonecutterRecipeSelectPacket;
import com.huanghuang.rsintegration.network.gui.RemoteGuiAuth;
import com.huanghuang.rsintegration.network.machine.MachineNetworkHandler;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.packet.ConfigSyncPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryPacket;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventoryResyncRequestPacket;
import com.huanghuang.rsintegration.network.sync.JeiNetworkInventorySyncManager;
import com.huanghuang.rsintegration.network.sync.StorageSearchTextPacket;
import com.huanghuang.rsintegration.network.transfer.ContainerTransferNetworkHandler;
import com.huanghuang.rsintegration.network.transfer.StoreAllPacket;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputIdentity;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.reflection.ContractValidation;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendRuntime;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskEnabledCondition;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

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
            "deep_aether_poison",
            "distant_worlds_lithum_altar", "eidolon", "eidolon_worktable",
            "farmersdelight", "farmersdelight_cooking_pot", "miners_delight_copper_pot",
            "twilightdelight_fiery_cooking_pot", "farmersdelight_skillet",
            "farmersrespite", "farmersrespite_kettle",
            "farm_and_charm_cooking_pot", "farm_and_charm_roaster", "candlelight_cooking_pot",
            "bakery_cooking_pot", "bosses_delight_soul_cooking_pot", "casualness_delight_deep_frying_pan",
            "forbidden_arcanus", "forbidden_arcanus_clibano", "goety", "goety_brazier",
            "goety_cursed_infuser", "immortalers_delight", "immortalers_delight_hot_spring",
            "ironfurnaces_blast_furnace", "ironfurnaces_furnace", "ironfurnaces_smoker",
            "lychee_item_inside_virtual", "lychee_block_interacting",
            "malum", "malum_runic_workbench", "malum_spirit_crucible", "malum_void_favor_virtual",
            "slashblade", "smithing", "tacz",
            ModIds.THAUMCRAFT_ARCANE, ModIds.THAUMCRAFT_CRUCIBLE, ModIds.THAUMCRAFT_INFUSION,
            "touhou_little_maid", "until_eternity_end_crafting",
            "vanilla_anvil", "vanilla_blast_furnace", "vanilla_brewing_stand", "vanilla_campfire",
            "vanilla_furnace", "vanilla_smoker", "vanilla_stonecutter", "wizards_reborn",
            "irons_spellbooks_scroll_forge", "irons_spellbooks_arcane_anvil",
            "apprenticecodex_spellcaster_workbench", "iss_csw_spell_forge",
            "youkaishomecoming", "youkaishomecoming_cooking_large", "youkaishomecoming_cooking_short",
            "youkaishomecoming_cooking_small", "youkaishomecoming_cuisine", "youkaishomecoming_ferment",
            "youkaishomecoming_kettle", "youkaishomecoming_moka", "youkaishomecoming_steamer",
            "wishing_fountain");

    public static final String MOD_ID = RsiCore.MOD_ID;
    public static final String MOD_NAME = RsiCore.MOD_NAME;
    public static final Logger LOGGER = RsiCore.LOGGER;
    public static final int[] RS_FLOW_COLORS = RsiCore.RS_FLOW_COLORS;
    public static final StorageBackendRuntime STORAGE_BACKENDS = StorageBackendRuntime.global();
    public static final MagicResourceRouter MAGIC_ROUTER = MagicResourceRouter.global();

    public static void refreshConfigCache() { RsiCore.setVerboseLogging(RSIntegrationConfig.DIAGNOSTIC_VERBOSE_LOGGING.get()); }
    public static void debug(String format, Object... args) { RsiCore.debug(format, args); }
    public static boolean isDebugLoggingEnabled() { return RsiCore.isDebugLoggingEnabled(); }
    public static IEventBus modBus() { return RsiCore.modBus(); }

    private record ModuleEntry(String modId, ForgeConfigSpec.BooleanValue configFlag, Supplier<IModIntegration> supplier) {}
    private static ModuleEntry mod(String id, ForgeConfigSpec.BooleanValue flag, Supplier<IModIntegration> sup) {
        return new ModuleEntry(id, flag, sup);
    }

    private static final List<ModuleEntry> MODULES = List.of(
            mod(ModIds.GOETY, RSIntegrationConfig.ENABLE_GOETY, () -> GoetyRSModule.INSTANCE),
            mod(ModIds.MALUM, RSIntegrationConfig.ENABLE_MALUM, () -> MalumRSModule.INSTANCE),
            mod(ModIds.BOTANIA, RSIntegrationConfig.ENABLE_BOTANIA, () -> BotaniaRSModule.INSTANCE),
            mod(ModIds.EIDOLON, RSIntegrationConfig.ENABLE_EIDOLON, () -> EidolonRSModule.INSTANCE),
            mod(ModIds.FORBIDDEN_ARCANUS, RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS, () -> FARSModule.INSTANCE),
            mod(ModIds.WIZARDS_REBORN, RSIntegrationConfig.ENABLE_WIZARDS_REBORN, () -> WizardsRebornRSModule.INSTANCE),
            mod(ModIds.TOUHOU_LITTLE_MAID, RSIntegrationConfig.ENABLE_TOUHOU_LITTLE_MAID, () -> TlmRSModule.INSTANCE),
            mod(ModIds.SRFIX, RSIntegrationConfig.ENABLE_SRFIX, () -> SummoningRitualsRSModule.INSTANCE),
            mod(ModIds.EMBERS, RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY, () -> EreAlchemyRSModule.INSTANCE),
            mod(ModIds.EMBERS, RSIntegrationConfig.ENABLE_EMBERS_MACHINES, () -> EmbersMachinesRSModule.INSTANCE),
            mod(ModIds.CREATE, RSIntegrationConfig.ENABLE_CREATE, () -> CreateRSModule.INSTANCE),
            mod(ModIds.AETHERWORKS, RSIntegrationConfig.ENABLE_AETHERWORKS, () -> AetherworksRSModule.INSTANCE),
            mod(ModIds.AETHER, RSIntegrationConfig.ENABLE_AETHER, () -> AetherRSModule.INSTANCE),
            mod(ModIds.DEEP_AETHER, RSIntegrationConfig.ENABLE_DEEP_AETHER, () -> DeepAetherRSModule.INSTANCE),
            mod(ModIds.ARS_NOUVEAU, RSIntegrationConfig.ENABLE_ARS_NOUVEAU, () -> ArsNouveauRSModule.INSTANCE),
            mod(ModIds.APOTHEOSIS, RSIntegrationConfig.ENABLE_APOTHEOSIS, () -> ApotheosisRSModule.INSTANCE),
            mod(ModIds.IRONS_SPELLBOOKS, RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS, () -> IronSpellBooksRSModule.INSTANCE),
            mod(ModIds.APPRENTICE_CODEX, RSIntegrationConfig.ENABLE_APPRENTICE_CODEX, () -> ApprenticeCodexRSModule.INSTANCE),
            mod(ModIds.ISS_CSW, RSIntegrationConfig.ENABLE_ISS_CSW, () -> IssCswRSModule.INSTANCE),
            mod(ModIds.CROCKPOT, RSIntegrationConfig.ENABLE_CROCKPOT, () -> CrockPotRSModule.INSTANCE),
            mod(ModIds.FARM_AND_CHARM, RSIntegrationConfig.ENABLE_FARM_AND_CHARM, () -> FarmAndCharmRSModule.INSTANCE),
            mod(ModIds.BOSSES_DELIGHT, RSIntegrationConfig.ENABLE_BOSSES_DELIGHT, () -> BossesDelightRSModule.INSTANCE),
            mod(ModIds.CASUALNESS_DELIGHT, RSIntegrationConfig.ENABLE_CASUALNESS_DELIGHT, () -> CasualnessDelightRSModule.INSTANCE),
            mod(ModIds.TACZ, RSIntegrationConfig.ENABLE_TACZ, () -> TaczRSModule.INSTANCE),
            mod(ModIds.SLASHBLADE, RSIntegrationConfig.ENABLE_SLASHBLADE, () -> SlashBladeRSModule.INSTANCE),
            mod(ModIds.AVARITIA, RSIntegrationConfig.ENABLE_AVARITIA, () -> AvaritiaRSModule.INSTANCE),
            mod(ModIds.UNTIL_ETERNITY, RSIntegrationConfig.ENABLE_UNTIL_ETERNITY, () -> UntilEternityRSModule.INSTANCE),
            mod(ModIds.CONFLUENCE, RSIntegrationConfig.ENABLE_CONFLUENCE, () -> ConfluenceRSModule.INSTANCE),
            mod(ModIds.IMMORTERS_DELIGHT, RSIntegrationConfig.ENABLE_IMMORTERS_DELIGHT, () -> ImmortalersDelightRSModule.INSTANCE),
            mod(ModIds.FARMERSDELIGHT, RSIntegrationConfig.ENABLE_FARMERSDELIGHT, () -> FarmersDelightRSModule.INSTANCE),
            mod(ModIds.DUNGEONS_DELIGHT, RSIntegrationConfig.ENABLE_DUNGEONS_DELIGHT, () -> DungeonsDelightRSModule.INSTANCE),
            mod(ModIds.YOUKAISHOMECOMING, RSIntegrationConfig.ENABLE_YOUKAISHOMECOMING, () -> YoukaisHomecomingRSModule.INSTANCE),
            mod(ModIds.FARMERSRESPITE, RSIntegrationConfig.ENABLE_FARMERSRESPITE, () -> FarmersRespiteRSModule.INSTANCE),
            mod(ModIds.IRON_FURNACES, RSIntegrationConfig.ENABLE_IRON_FURNACES, () -> IronFurnacesRSModule.INSTANCE),
            mod(ModIds.DISTANT_WORLDS, RSIntegrationConfig.ENABLE_DISTANT_WORLDS, () -> DistantWorldsRSModule.INSTANCE),
            mod(ModIds.LYCHEE, RSIntegrationConfig.ENABLE_LYCHEE, () -> LycheeRSModule.INSTANCE),
            mod(ModIds.BIOMANCY, RSIntegrationConfig.ENABLE_BIOMANCY, () -> BiomancyRSModule.INSTANCE),
            mod(ModIds.CTHULHU_CREATURES, RSIntegrationConfig.ENABLE_CTHULHU_CREATURES, () -> CthulhuCreaturesRSModule.INSTANCE),
            mod(ModIds.PMMO, RSIntegrationConfig.ENABLE_PMMO, () -> PmmoRSModule.INSTANCE),
            mod(ModIds.WISHING_FOUNTAIN, RSIntegrationConfig.ENABLE_WISHING_FOUNTAIN, () -> WishingFountainRSModule.INSTANCE),
            mod(ModIds.QUARK, RSIntegrationConfig.ENABLE_QUARK, () -> QuarkRSModule.INSTANCE),
            mod(ModIds.LIGHTMANS_CURRENCY, RSIntegrationConfig.ENABLE_LIGHTMANS_CURRENCY,
                    () -> LightmansCurrencyRSModule.INSTANCE));

    private static boolean loaded(String modId) { return ModList.get().isLoaded(modId); }
    private static boolean hasStorageMod() { return loaded(ModIds.REFINED_STORAGE) || loaded(ModIds.BEYOND_DIMENSIONS); }
    private static void onClient(Supplier<Runnable> task) { DistExecutor.unsafeRunWhenOn(Dist.CLIENT, task); }

    public RSIntegrationMod() {
        IEventBus bus = modBus();
        if (loaded(ModIds.FARMERSRESPITE)) ForgeMod.enableMilkFluid();
        RsiApiBootstrap.initialize();
        if (loaded(ModIds.GOETY)) GoetyCauldronFeature.initialize(bus);
        RSIntegrationConfig.register();
        RSStorageConfig.register();
        ModType.setCustomGuiModsSupplier(RSIntegrationConfig.CUSTOM_GUI_MACHINE_MODS::get);

        bus.addListener((ModConfigEvent.Loading e) -> {
            RSIntegrationConfig.migratePlanningHudLayout(e.getConfig());
            if (e.getConfig().getSpec() == RSIntegrationConfig.COMMON_SPEC) {
                migrateCommonConfig(e.getConfig());
                refreshConfigCache();
            }
            if (e.getConfig().getType() == ModConfig.Type.SERVER) {
                if (PatternRequest.configChanged()) CraftPlanningRevision.bump();
                migrateServerConfig(e.getConfig());
                CraftRequestCoordinator.reloadPlanningConfig();
            }
            PatchouliCompat.syncConfigFlags();
        });
        bus.addListener((ModConfigEvent.Reloading e) -> {
            if (e.getConfig().getSpec() == RSIntegrationConfig.COMMON_SPEC) {
                refreshConfigCache();
                if (loaded(ModIds.REFINED_STORAGE)) RSSidePanelNetworkHandler.onSidePanelConfigReload();
            }
            if (e.getConfig().getType() == ModConfig.Type.SERVER) {
                if (PatternRequest.configChanged()) CraftPlanningRevision.bump();
                CraftRequestCoordinator.reloadPlanningConfig();
            }
            ExternalItemProgressBridge.refreshEnabled();
            PatchouliCompat.syncConfigFlags();
            broadcastConfigSync();
        });
        ForgeChunkManager.setForcedChunkLoadingCallback(MOD_ID, (level, ticketHelper) -> {});

        if (loaded(ModIds.SOPHISTICATED_BACKPACKS)) SophisticatedBackpacksItems.init(bus);
        if (loaded(ModIds.REFINED_STORAGE)) {
            ModItems.setInfiniteDiskFactories(RSOptionalBootstrap::createInfiniteWaterDisk, RSOptionalBootstrap::createInfiniteLavaDisk);
        }
        ModItems.init(bus);
        DollRegistry.register(bus);
        ExperienceFluids.register(bus);
        if (loaded(ModIds.REFINED_STORAGE)) {
            RSOptionalBootstrap.registerBlocks(bus);
            RSOptionalBootstrap.registerItems(bus);
            RSOptionalBootstrap.registerBindings();
            RsMonitorMenus.register(bus);
        }
        if (loaded(ModIds.BEYOND_DIMENSIONS)) ModItems.registerOptionalBeyondDimensions(bus, BDResonanceDiskItem::new);

        onClient(() -> () -> MinecraftForge.EVENT_BUS.addListener(UpdateCheckClient::onClientTick));
        onClient(() -> () -> DollClientSetup.register(bus));
        if (hasStorageMod()) {
            onClient(() -> ContainerTransferClient::registerKeyMappings);
            onClient(() -> WorldPickClient::init);
            onClient(() -> ClientEventBootstrap::register);
            onClient(() -> StorageClientBootstrap::register);
        }
        if (loaded(ModIds.REFINED_STORAGE)) {
            onClient(() -> RSOptionalBootstrap::registerClientKeyMappings);
            onClient(() -> RecentSearchClient::init);
            onClient(() -> RSOptionalBootstrap::registerClientEventSubscribers);
            onClient(() -> MachineFavoritesClient::init);
        }
        onClient(() -> ClientEventBootstrap::registerClientSetup);

        bus.addListener(this::onLoadComplete);
        bus.addListener(this::onCommonSetup);
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> {
            ExternalOperationRecoveryService.serverStopping(e.getServer());
            RsiApiBootstrap.stop();
        });
        MinecraftForge.EVENT_BUS.register(ExternalItemProgressBridge.class);
        if (loaded(ModIds.FTB_QUESTS)) {
            MinecraftForge.EVENT_BUS.register(CheckmarkConfirmService.class);
            MinecraftForge.EVENT_BUS.register(ClaimAllChainService.class);
            MinecraftForge.EVENT_BUS.register(StorageQuestScanService.class);
            if (loaded(ModIds.CURIOS)) MinecraftForge.EVENT_BUS.register(FtbQuestCuriosScanEvents.class);
        }
    }

    private static void migrateCommonConfig(ModConfig config) {
        var cur = RSIntegrationConfig.PASSIVE_TICK_ITEMS.get();
        var next = RSIntegrationConfig.migratePassiveTickItems(cur);
        if (next.equals(cur)) return;
        RSIntegrationConfig.PASSIVE_TICK_ITEMS.set(next);
        LOGGER.info("[RSI-Config] 已更新共振磁盘背包被动效果默认列表");
        config.save();
    }

    private static <T> void migrateValue(ForgeConfigSpec.ConfigValue<T> cv, T migrated, String logMsg) {
        if (!migrated.equals(cv.get())) { cv.set(migrated); LOGGER.info(logMsg, migrated); }
    }

    private static void migrateServerConfig(ModConfig config) {
        int schema = RSIntegrationConfig.SERVER_CONFIG_SCHEMA_VERSION.get();
        if (schema >= RSIntegrationConfig.SERVER_CONFIG_SCHEMA) return;
        migrateValue(RSIntegrationConfig.FREE_WATER_MACHINES,
                RSIntegrationConfig.migrateFreeWaterMachines(schema, RSIntegrationConfig.FREE_WATER_MACHINES.get()),
                "[RSI-Config] 已更新机器免费补水默认列表");
        int curMax = RSIntegrationConfig.REPEAT_COUNT_MAX.get(), nextMax = RSIntegrationConfig.migrateRepeatCountMax(schema, curMax);
        if (nextMax != curMax) {
            RSIntegrationConfig.REPEAT_COUNT_MAX.set(nextMax);
            LOGGER.info("[RSI-Config] 已迁移制作次数上限 repeatCountMax：{} -> {}", curMax, nextMax);
        }
        migrateValue(RSIntegrationConfig.ANVIL_MEMORY_ADAPTERS,
                RSIntegrationConfig.migrateAnvilMemoryAdapters(schema, RSIntegrationConfig.ANVIL_MEMORY_ADAPTERS.get()),
                "[RSI-Config] Enabled new anvil memory adapters: {}");
        migrateValue(RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS,
                RSIntegrationConfig.migrateTypedPreviewTimeoutMs(schema, RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.get()),
                "[RSI-Config] Migrated craftingTypedPreviewTimeoutMs from 50 to {}");
        migrateValue(RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS,
                RSIntegrationConfig.migratePurePlanningTimeoutMs(schema, RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS.get()),
                "[RSI-Config] Migrated craftingPurePlanningTimeoutMs from 500 to {}");
        migrateValue(RSIntegrationConfig.CRAFTING_PLAN_CACHE_TTL_MS,
                RSIntegrationConfig.migratePlanCacheTtlMs(schema, RSIntegrationConfig.CRAFTING_PLAN_CACHE_TTL_MS.get()),
                "[RSI-Config] Migrated craftingPlanCacheTtlMs from 500 to {}");
        RSIntegrationConfig.SERVER_CONFIG_SCHEMA_VERSION.set(RSIntegrationConfig.SERVER_CONFIG_SCHEMA);
        config.save();
    }

    private static void invokeOptionalStatic(String className, String method, String warnPrefix, boolean error) {
        try { Class.forName(className).getMethod(method).invoke(null); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (error) LOGGER.error(warnPrefix, e.toString()); else LOGGER.warn(warnPrefix, e.toString());
        }
    }

    private static void registerOptionalModule(String modId, ForgeConfigSpec.BooleanValue configFlag, String className) {
        if (!configFlag.get() || !loaded(modId)) return;
        try {
            Object raw = Class.forName(className).getField("INSTANCE").get(null);
            if (!(raw instanceof IModIntegration module)) return;
            if (module.modIds().stream().noneMatch(RSIntegrationMod::loaded)) return;
            module.registerModType();
            module.registerBindingTargets();
            module.registerRecipeHandler();
            module.registerNetworkPackets();
            module.initCommon();
            Supplier<DistExecutor.SafeRunnable> clientInit = module.clientInitSupplier();
            if (clientInit != null) onClient(() -> clientInit.get()::run);
        } catch (ClassNotFoundException ignored) {
            LOGGER.debug("[RSI] Optional integration class {} not compiled into this artifact.", className);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[RSI] Optional integration {} failed to initialize: {}", className, e.toString());
        }
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        VirtualRecipeCatalogs.registerCatalogProjector(RecipeIndex::projectCatalogRecipe);
        event.enqueueWork(() -> CraftingHelper.register(new UnifiedDiskEnabledCondition.Serializer()));
        InkBottleFluidHandler.register();
        AlchemistBottleSupport.register();
        LycheeVirtualCatalysts.register();
        EreAlchemyDelegateMode.register();
        FluidVoucherRecovery.install();
        VanillaBrewingCatalog.registerCatalog(VirtualRecipeCatalogs.server());
        FluidContainerCatalog.registerCatalog(VirtualRecipeCatalogs.server());

        var rsBackend = STORAGE_BACKENDS.load(StorageBackendDescriptors.REFINED_STORAGE);
        if (rsBackend.loaded()) LOGGER.info("[RSI-Storage] Registered backend {}", rsBackend.backendId());
        else LOGGER.warn("[RSI-Storage] Backend {} was not registered: {}", rsBackend.backendId(), rsBackend.status());

        var bdBackend = STORAGE_BACKENDS.load(StorageBackendDescriptors.BEYOND_DIMENSIONS);
        if (bdBackend.loaded()) {
            LOGGER.info("[RSI-Storage] Registered backend {}", bdBackend.backendId());
            AltarBindingRegistry.registerHook(AltarBinding.BD_NETWORK, BeyondDimensionsBindingHook.INSTANCE);
        } else {
            LOGGER.info("[RSI-Storage] Optional backend {} was not registered: {}", bdBackend.backendId(), bdBackend.status());
        }
        if (loaded(ModIds.BEYOND_DIMENSIONS)) {
            invokeOptionalStatic("com.huanghuang.rsintegration.api.magic.BdMagicApi", "installHandlers",
                    "[RSI-BD] BD Key 别名 handler 安装失败: {}", false);
        }
        if (loaded(ModIds.PROFOUND_CURSE)) {
            invokeOptionalStatic("com.huanghuang.rsintegration.mods.profoundcurse.ProfoundCurseApiIntegration", "register",
                    "[RSI-ProfoundCurse] 公共 API 兼容注册失败: {}", true);
        }
        if (!loaded(ModIds.REFINED_STORAGE)) {
            LOGGER.info("[RSI-Storage] Refined Storage is absent; storage operations stay disabled, but cross-mod recipe and JEI metadata remain registered.");
        }

        GoetySoulBackends.register();
        MagicStorageBackends.registerBuiltIns(MAGIC_ROUTER);
        MAGIC_ROUTER.logRouteTable();
        MagicStorageBackendHealth.warnOnMissingBackend(MAGIC_ROUTER);
        MAGIC_ROUTER.setPolicy(AuthorityPolicy.pinned(RSIntegrationConfig.magicResourcePinnedBackend()));
        ExternalItemProgressBridge.initialize();
        PatchouliCompat.syncConfigFlags();
        EnigmaticLegacyPlanning.register();
        HistoryStagesCompat.registerRecipeGate();

        for (ModuleEntry entry : MODULES) {
            if (!entry.configFlag().get()) continue;
            IModIntegration module = entry.supplier().get();
            if (module.modIds().stream().noneMatch(RSIntegrationMod::loaded)) continue;
            module.registerModType();
            module.registerBindingTargets();
            module.registerRecipeHandler();
            module.registerNetworkPackets();
            module.initCommon();
            Supplier<DistExecutor.SafeRunnable> clientInit = module.clientInitSupplier();
            if (clientInit != null) onClient(() -> clientInit.get()::run);
        }
        registerOptionalModule(ModIds.THAUMCRAFT, RSIntegrationConfig.ENABLE_THAUMCRAFT,
                "com.huanghuang.rsintegration.mods.thaumcraft.ThaumcraftRSModule");
        if (enabled(RSIntegrationConfig.ENABLE_FARMINGFORBLOCKHEADS, ModIds.FARMINGFORBLOCKHEADS)) FarmingForBlockheadsRSModule.initCommon();
        if (loaded(ModIds.CONFLUENCE) || loaded(ModIds.TERRA_CURIO)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.CONFLUENCE, ModType.byId("confluence"), RSIntegrationConfig.ENABLE_CONFLUENCE,
                    List.of("org.confluence.mod.block.WorkshopBlock", "org.confluence.terra_curio.block.WorkshopBlock"), "confluence", true));
        }
        if (loaded("crabbersdelight")) {
            CrabTrapRecipeResolver.registerLookup(VirtualRecipeCatalogs.server());
            BatchDelegateRegistry.register("crabbersdelight",
                    new String[]{"com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapLootWrapper"},
                    new String[]{"crab_trap", "crabbersdelight"}, new String[]{"crabbersdelight"},
                    BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.crabbersdelight.CrabTrapBatchDelegate"));
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    "crabbersdelight", ModType.byId("crabbersdelight"), RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                    List.of("alabaster.crabbersdelight.common.block.CrabTrapBlock"), "crabbersdelight", true));
        }
        if (RSIntegrationConfig.ENABLE_VANILLA_MACHINES.get()) registerVanillaMachines();

        registerCustomGuiTarget("minecraft", List.of("minecraft:enchanting_table"));
        if (loaded(ModIds.ENCHANTING_INFUSER)) {
            registerCustomGuiTarget(ModIds.ENCHANTING_INFUSER,
                    List.of("enchantinginfuser:enchanting_infuser", "enchantinginfuser:advanced_enchanting_infuser"));
        }
        if (loaded(ModIds.TETRA)) {
            registerCustomGuiTarget(ModIds.TETRA, List.of("tetra:basic_workbench", "tetra:forged_workbench"));
        }

        registerNetworkAndHooks();
        registerForgeEvents();

        ModType.confirmReviewedPureProjection(REVIEWED_PURE_PROJECTION_TYPES,
                "startup registry audit: standard machine lease, material transaction and output capture apply");
        ContractValidation.validateAll();
        LOGGER.info("{} initialized.", MOD_NAME);
    }

    private static void registerVanillaMachines() {
        String stdDel = "com.huanghuang.rsintegration.mods.vanilla.VanillaMachineBatchDelegate";
        String cookDel = "com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate";
        registerVanillaMachine("vanilla_furnace",
                new String[]{"net.minecraft.world.item.crafting.SmeltingRecipe", "cech12.brickfurnace.crafting.BrickSmeltingRecipe"},
                "furnace", cookDel, new String[]{"minecraft:smelting", "brickfurnace:smelting"}, "net.minecraft.world.level.block.FurnaceBlock", true);
        registerVanillaMachine("vanilla_blast_furnace",
                new String[]{"net.minecraft.world.item.crafting.BlastingRecipe", "cech12.brickfurnace.crafting.BrickBlastingRecipe"},
                "blast_furnace", cookDel, new String[]{"minecraft:blasting", "brickfurnace:blasting"}, "net.minecraft.world.level.block.BlastFurnaceBlock", true);
        registerVanillaMachine("vanilla_smoker",
                new String[]{"net.minecraft.world.item.crafting.SmokingRecipe", "cech12.brickfurnace.crafting.BrickSmokingRecipe"},
                "smoker", cookDel, new String[]{"minecraft:smoking", "brickfurnace:smoking"}, "net.minecraft.world.level.block.SmokerBlock", true);
        if (loaded(ModIds.BETTER_FURNACES)) {
            BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                    ModIds.BETTER_FURNACES, ModType.byId("vanilla_furnace"), RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                    List.of("wily.betterfurnaces.blocks.SmeltingBlock"), "vanilla_furnace", true)
                    .withModePrefix(be -> be instanceof BetterFurnaceHook hook
                            ? BetterFurnaceBinding.prefix(hook.getUpdatedType()) : "custom_gui"));
        }
        if (loaded(ModIds.BEYOND_DIMENSIONS)) {
            registerBdFurnaceBinding("vanilla_furnace", "NetFurnaceBlock");
            registerBdFurnaceBinding("vanilla_blast_furnace", "NetBlastFurnaceBlock");
            registerBdFurnaceBinding("vanilla_smoker", "NetSmokerBlock");
        }
        if (!loaded("farmersdelight")) {
            registerVanillaMachine("vanilla_campfire", new String[]{"net.minecraft.world.item.crafting.CampfireCookingRecipe"},
                    "campfire", stdDel, new String[]{"minecraft:campfire_cooking"}, "net.minecraft.world.level.block.CampfireBlock", false);
        }
        registerVanillaMachine("vanilla_stonecutter", new String[]{"net.minecraft.world.item.crafting.StonecutterRecipe"},
                "stonecutter", stdDel, new String[]{"minecraft:stonecutting"}, "net.minecraft.world.level.block.StonecutterBlock", true);
        registerVanillaMachine("vanilla_brewing_stand",
                new String[]{"com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeDefinition"},
                "brewing_stand", "com.huanghuang.rsintegration.mods.vanilla.brewing.BrewingStandBatchDelegate",
                new String[]{"minecraft:brewing"}, "net.minecraft.world.level.block.BrewingStandBlock", true);
        registerVanillaMachine("vanilla_anvil", new String[0], "anvil", stdDel, null, "net.minecraft.world.level.block.AnvilBlock", true);
        registerVanillaMachine("smithing",
                new String[]{"net.minecraft.world.item.crafting.SmithingTransformRecipe", "net.minecraft.world.item.crafting.SmithingTrimRecipe"},
                "smithing_table", stdDel, null, "net.minecraft.world.level.block.SmithingTableBlock", true);
    }

    private static void registerVanillaMachine(String type, String[] recipeClasses, String keyword, String delegateClass,
                                               @Nullable String[] jeiCategories, String blockClass, boolean requireBe) {
        BatchDelegateRegistry.register(type, recipeClasses, new String[]{keyword}, new String[]{type},
                BatchDelegateRegistry.delegateSupplier(delegateClass));
        if (jeiCategories != null) {
            String[][] cats = new String[jeiCategories.length][2];
            for (int i = 0; i < jeiCategories.length; i++) cats[i] = new String[]{jeiCategories[i], type};
            String[][] classes = new String[recipeClasses.length][2];
            for (int i = 0; i < recipeClasses.length; i++) classes[i] = new String[]{recipeClasses[i], type};
            ModType.configureJei(type, cats, classes);
        }
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "minecraft", ModType.byId(type), RSIntegrationConfig.ENABLE_VANILLA_MACHINES, List.of(blockClass), type, requireBe));
    }

    private static void registerCustomGuiTarget(String modId, List<String> blockIds) {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                modId, ModType.CUSTOM_GUI, RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS, List.of(), blockIds, "custom_gui", true));
    }

    private static void registerNetworkAndHooks() {
        if (RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER)
                && !StoreAllPacket.availableTargets().isEmpty()) {
            ContainerTransferNetworkHandler.register();
            onClient(() -> ContainerTransferClient::init);
        }
        if (loaded(ModIds.REFINED_STORAGE)) {
            onClient(() -> RSOptionalBootstrap::registerSidePanelClient);
            RSOptionalBootstrap.registerSidePanelCommon();
        }
        NearbyBindingRequestPacket.register();
        NearbyBindingResultPacket.register();
        ExplicitMachineBindingPacket.register();
        MachineRenamePacket.register();
        if (hasStorageMod()) {
            MachineNetworkHandler.registerPackets(NetworkHandler.CHANNEL);
            MachineNetworkHandler.registerEvents();
            MachineBindingSyncBridge.install(player -> MachineNetworkHandler.sendCurrentState(player, true));
        }
        SupplementalPlanningCoordinator.installRuntimePorts();
        CraftFluidRecovery.registerDeliveryHook();
        CraftStorageEndpoints.registerRuntimeHooks();
        ExtractionLedger.registerBindingHook(new ExtractionLedger.BindingResolverHook() {
            @Override public Optional<CraftStorageEndpoint> resolveBinding(ServerPlayer player, @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos) {
                return CraftStorageEndpoints.resolveBinding(player, dim, pos);
            }
            @Override public ItemStack tryExtractFromBindings(ServerPlayer player, @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos, Ingredient ingredient, int count) {
                return AltarBindingRegistry.tryExtractFromBindings(player, dim, pos, ingredient, count);
            }
        });
        CraftExecutionRequestService.registerFaModifierOpener(OpenBoundMachineGuiPacket::openSmithingForFaModifier);
        ResonanceCraftingSource.registerHook();
        ModRecipeHandlers.registerIfAbsent(new VanillaMachineRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new SmithingRecipeHandler());
        SmithingRecipeHandler.registerTrimTargets();
        ModRecipeHandlers.registerIfAbsent(new VanillaBrewingRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new FluidContainerRecipeHandler());
        AltarBindingRegistry.registerCompatibilityCheck((recipe, type, blockKey) -> {
            var handler = ModRecipeHandlers.claimFor(recipe).winner();
            if (handler == null || handler.modType(recipe) == ModType.GENERIC) handler = ModRecipeHandlers.handlerFor(type);
            return handler == null || handler.isCompatibleBinding(recipe, blockKey);
        });
        BindingEventHandler.registerExcludedBlock(CauldronAccess::isTarget);
        GoetyDelightCookingPotSupport.registerBindingHook();
        ExternalIntegrationRuntime.registerBindingHook();
        FluidContainerCatalog.registerHandlerValidator();
        MachineBindingService.registerStorageDelegate();
        BindingEventHandler.registerRootPosResolver();
        FluidContainerCatalogSyncPacket.register();
        CraftNetworkRegistry.register();

        if (loaded(ModIds.FTB_QUESTS)) {
            PacketRegistrar.register(NetworkPacketIds.FTB_QUEST_SUBMISSION_REQUEST, QuestSubmissionRequestPacket.class,
                    QuestSubmissionRequestPacket::encode, QuestSubmissionRequestPacket::decode, QuestSubmissionRequestPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.register(NetworkPacketIds.FTB_QUEST_MISSING_BOOKMARK, QuestMissingBookmarkPacket.class,
                    QuestMissingBookmarkPacket::encode, QuestMissingBookmarkPacket::decode, QuestMissingBookmarkPacket::handle, NetworkDirection.PLAY_TO_CLIENT);
            PacketRegistrar.register(NetworkPacketIds.FTB_QUEST_CONFIRM_CHECKMARKS, CheckmarkConfirmPacket.class,
                    CheckmarkConfirmPacket::encode, CheckmarkConfirmPacket::decode, CheckmarkConfirmPacket::handle, NetworkDirection.PLAY_TO_SERVER);
            PacketRegistrar.register(NetworkPacketIds.FTB_QUEST_STORAGE_SCAN, StorageQuestScanPacket.class,
                    StorageQuestScanPacket::encode, StorageQuestScanPacket::decode, StorageQuestScanPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        }
        if (loaded(ModIds.REFINED_STORAGE)) {
            CraftingStationModePacket.register();
            StonecutterRecipeSelectPacket.register();
            CraftingStationJeiTransferPacket.register();
            AnvilNamePacket.register();
            UnifiedGridUpdatePacket.register();
            UnifiedGridActionPacket.register();
            RSOptionalBootstrap.registerUnifiedGridServerHandler();
            RSBulkTransferPacket.register();
        }
        ResonanceNetworkHandler.register();
        VillagerRestockNetworkHandler.register();
        EnchantingRestockNetworkHandler.register();
        VillagerTradeLockSnapshotPacket.register();
        onClient(() -> VillagerRestockClient::init);
        onClient(() -> EnchantingRestockClient::init);
        ReforgingRestockNetworkHandler.register();
        onClient(() -> ReforgingRestockClient::init);
        AnvilMemoryNetworkHandler.register();
        MinecraftForge.EVENT_BUS.register(AnvilMemoryEvents.class);
        onClient(() -> AnvilMemoryClient::init);
        ConfigSyncPacket.register();
        JeiCheatDropPacket.register();
        JeiStoragePullPacket.register();
        WorldPickPacket.register();
        StorageSearchTextPacket.register();
        PacketRegistrar.registerS2C(NetworkPacketIds.JEI_NETWORK_INVENTORY, JeiNetworkInventoryPacket.class,
                JeiNetworkInventoryPacket::encode, JeiNetworkInventoryPacket::decode);
        PacketRegistrar.register(NetworkPacketIds.JEI_NETWORK_INVENTORY_RESYNC, JeiNetworkInventoryResyncRequestPacket.class,
                JeiNetworkInventoryResyncRequestPacket::encode, JeiNetworkInventoryResyncRequestPacket::decode, JeiNetworkInventoryResyncRequestPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        AutoEatNetworkHandler.register();
        FoodOrderNetworkHandler.register();
        FoodOrderEvents.register();
        ExperienceWandNetwork.register();
        MinecraftForge.EVENT_BUS.register(ExperienceWandService.class);
        if (loaded(ModIds.BEYOND_DIMENSIONS)) ResonanceStorageResolvers.register(BDResonanceDiskAccess::resolve);
        if (loaded(ModIds.REFINED_STORAGE)) RSOptionalBootstrap.registerCommon();
        else if (loaded(ModIds.BEYOND_DIMENSIONS)) MinecraftForge.EVENT_BUS.register(PassiveEffectEngine.class);
    }

    private static void registerForgeEvents() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.register(JeiNetworkInventorySyncManager.class);
        bus.register(PreviewInventorySyncManager.class);
        if (hasStorageMod()) bus.register(AltarBindingRegistry.class);
        bus.addListener((AddReloadListenerEvent e) -> {
            ModRecipeHandlers.clearResultCaches();
            RecipeOutputIdentity.clearHiddenOutputCache();
            CraftPlanningRevision.bump();
            RecipeIndex.invalidate();
        });
        bus.register(AsyncCraftManager.getInstance());
        bus.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> sp), ConfigSyncPacket.fromServerConfig());
                MachineBindingSyncBridge.send(sp);
                sp.server.execute(() -> {
                    if (sp.hasDisconnected()) return;
                    int claimed = FluidRecoveryDelivery.claim(sp);
                    if (claimed > 0) CraftChatNotifier.sendInfo(sp, "rsi.fluid_recovery.claimed", claimed);
                });
            }
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                var id = sp.getUUID();
                AsyncCraftManager.getInstance().cancelAllForPlayer(id);
                AutoEatRateLimiter.onPlayerLogout(id);
                AutoEatEngine.onPlayerLogout(id);
                BindingSyncRequestRateLimiter.onPlayerLogout(id);
                MachineBindingSnapshotService.INSTANCE.forgetPlayer(id);
                CraftRequestCoordinator.onPlayerLogout(id);
                VillagerTradeLockService.remove(id);
                RsiApiBootstrap.clearPlayer(id);
            }
        });
        bus.addListener((ServerStartedEvent e) -> {
            RsiApiBootstrap.resumeAfterStop();
            MaterialTransferAuditLedger.get(e.getServer()).replayRefunds(e.getServer());
            ExternalOperationRecoveryService.serverStarted(e.getServer());
            RecipeIndex.warmUp(e.getServer().overworld());
        });
        bus.addListener((OnDatapackSyncEvent e) -> {
            if (e.getPlayer() == null) {
                CraftPlanningRevision.bump();
                RecipeIndex.invalidate();
                RecipeIndex.warmUp(e.getPlayerList().getServer().overworld());
            }
        });
        bus.addListener(EventPriority.LOWEST, (TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) CraftRequestCoordinator.tickTypedPreviewRequests(e.getServer(), e.haveTime());
        });
        bus.addListener((TickEvent.ServerTickEvent e) -> {
            if (e.phase != TickEvent.Phase.END) return;
            var srv = e.getServer();
            var ow = srv.overworld();
            RecipeIndex.tickWarmUp(ow);
            if (RecipeIndex.isReady(ow)) FluidContainerCatalog.publishStagedServerCatalog(ow);
            else if (RecipeIndex.generationBuildFailed()) FluidContainerCatalog.discardStagedServerCatalog();
            RsiApiBootstrap.tick(ow);
            ExternalOperationRecoveryService.tick(srv);
            if ((srv.getTickCount() & 3) == 0) MagicResourceTaskLedger.get(srv).tick(srv);
            AutoEatEngine.tick(srv);
            CraftRequestCoordinator.tickWarmUpRequests(srv);
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer sp) {
                if (loaded(ModIds.REFINED_STORAGE)) RSOptionalBootstrap.onPlayerChangedDimension(sp);
            }
        });
        bus.addListener((ServerStoppingEvent e) -> {
            CraftRequestCoordinator.cancelAllPlanning();
            RecipeIndex.invalidate();
            AsyncCraftManager.abortAll();
            CraftOutputInterceptor.clearAll();
            EreAlchemyLock.clearAll();
            if (loaded(ModIds.IRON_FURNACES)) IronFurnacesBatchDelegate.clearFactoryLeases();
            RemoteGuiAuth.clearServerState();
            MachineBindingSnapshotService.INSTANCE.clear();
            if (loaded(ModIds.REFINED_STORAGE)) RSOptionalBootstrap.clearServerState();
            VillagerTradeLockService.clear();
        });
        bus.addListener(RemoteGuiAuth::onChunkUnload);
    }

    private static void registerBdFurnaceBinding(String type, String blockClass) {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.BEYOND_DIMENSIONS, ModType.byId(type), RSIntegrationConfig.ENABLE_VANILLA_MACHINES,
                List.of("com.wintercogs.beyonddimensions.common.block." + blockClass), type));
    }

    private void onLoadComplete(final FMLLoadCompleteEvent event) {
        LOGGER.info("[RSI-API] freezing direct registrations");
        RSIIntegrationServices.freezeRegistration();
        LOGGER.info("[RSI-API] registration accepted recipes={} machines={}",
                RSIIntegrationServices.recipeRegistrations().size(), RSIIntegrationServices.machineRegistrations().size());
        BatchDelegateRegistry.registerDelegate(ModType.EXTERNAL_INTEGRATION, ExternalIntegrationBatchDelegate::new);
        ExternalIntegrationRuntime.initialize();
    }

    private static boolean enabled(ForgeConfigSpec.BooleanValue config, String modId) {
        return loaded(modId) && config.get();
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
