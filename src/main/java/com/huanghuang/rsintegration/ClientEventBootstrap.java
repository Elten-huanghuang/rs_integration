package com.huanghuang.rsintegration;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.machinebinding.client.NearbyBindingChat;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.client.recipe.FluidContainerClientCatalog;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressClientEvents;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressKeybind;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressOverlay;
import com.huanghuang.rsintegration.crafting.ui.PlanSmoothText;
import com.huanghuang.rsintegration.crafting.wiring.CraftPacketClientHandlers;
import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalogSyncPacket;
import com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket;
import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestMissingBookmarkClient;
import com.huanghuang.rsintegration.feature.ftbquests.client.QuestRecipeRefreshState;
import com.huanghuang.rsintegration.mods.emi.EmiFtbQuestSupport;
import com.huanghuang.rsintegration.mods.emi.EmiStorageShortcuts;
import com.huanghuang.rsintegration.mods.emi.EmiCustomCategories;
import com.huanghuang.rsintegration.mods.emi.EmiClientBridge;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorMaterialsPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorScopePacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorClient;
import com.huanghuang.rsintegration.client.storage.DiskTooltipBackground;
import com.huanghuang.rsintegration.client.storage.EquipmentTooltipClient;
import com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackScreen;
import com.huanghuang.rsintegration.machine.client.MachineHubPage;
import com.huanghuang.rsintegration.network.machine.client.MachineStatusDeltaClientPacketHandler;
import com.huanghuang.rsintegration.mods.aetherworks.client.AetherworksClientSetup;
import com.huanghuang.rsintegration.mods.distantworlds.client.DistantWorldsClientSetup;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationClient;
import com.huanghuang.rsintegration.mods.tetra.client.TetraWorkbenchMaterialState;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.SpecialItemTooltip;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestJeiRuntime;
import com.huanghuang.rsintegration.crafting.progress.client.CraftFailureClientCommands;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserSlowCallDiagnostics;
import com.huanghuang.rsintegration.machine.client.BeyondDimensionsMachineHubClient;
import com.huanghuang.rsintegration.feature.resonance.bridge.ClientDiskData;
import com.huanghuang.rsintegration.feature.relics.client.RelicsRerollClient;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.villager.tradelock.client.VillagerTradeLockClient;
import com.huanghuang.rsintegration.feature.transmutation.client.TransmutationTableClient;

/** 持有客户端专属监听引用，避免公共模组类在专用服务端加载客户端类。 */
@OnlyIn(Dist.CLIENT)
public final class ClientEventBootstrap {
    private ClientEventBootstrap() {}

    public static void registerClientSetup() {
        registerCommonPacketHandlers();
        CraftPacketClientHandlers.bind();
        CraftClientPacketBridge.bind(FluidContainerCatalogSyncPacket.class, FluidContainerClientCatalog::acceptSnapshot);
        if (ModList.get().isLoaded(ModIds.TETRA)) {
            MinecraftForge.EVENT_BUS.register(TetraWorkbenchMaterialState.class);
        }
        FluidTokenRenderer.bindForgeIcons();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            CraftClientPacketBridge.bind(RsMonitorMaterialsPacket.class, RsMonitorClient::accept);
            CraftClientPacketBridge.bind(RsMonitorScopePacket.class, RsMonitorClient::accept);
        }
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            CraftClientPacketBridge.bind(QuestMissingBookmarkPacket.class, FtbQuestMissingBookmarkClient::accept);
        }
        MinecraftForge.EVENT_BUS.addListener(ClientEventBootstrap::onClientLogout);
        RsiCore.modBus().addListener(ClientEventBootstrap::onClientSetup);
    }

    /**
     * 注册不依赖 RS/BD 的客户端数据包处理器。
     *
     * <p>这些功能只依赖本模组自身或 JEI，必须与存储后端是否存在解耦。</p>
     */
    private static void registerCommonPacketHandlers() {
        com.huanghuang.rsintegration.client.input.RSIKeyBindings.registerKeyMappings();
        com.huanghuang.rsintegration.client.storage.StorageSearchClient.register();
        com.huanghuang.rsintegration.network.sync.client.ConfigSyncClientPacketHandler.register();
        com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientPacketHandler.register();
        NearbyBindingChat.register();
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.enchanting.EnchantingRestockResultPacket.class,
                com.huanghuang.rsintegration.feature.enchanting.client.EnchantingRestockClient::accept);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.reforging.ReforgingRestockResultPacket.class,
                com.huanghuang.rsintegration.feature.reforging.client.ReforgingRestockClient::accept);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket.class,
                com.huanghuang.rsintegration.feature.villager.client.VillagerRestockClient::accept);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemorySyncPacket.class,
                com.huanghuang.rsintegration.feature.anvilmemory.AnvilMemoryClient::accept);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderListPacket.class,
                com.huanghuang.rsintegration.feature.foodorder.client.FoodOrderClient::acceptList);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderResultPacket.class,
                com.huanghuang.rsintegration.feature.foodorder.client.FoodOrderClient::acceptResult);
        com.huanghuang.rsintegration.feature.foodorder.FoodOrderTerminalItem.registerClientOpener(
                com.huanghuang.rsintegration.feature.foodorder.client.FoodOrderClient::openScreen);
        SpecialItemTooltip.registerShiftDown(Screen::hasShiftDown);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.feature.experience.ExperienceWandNetwork.StatePacket.class,
                com.huanghuang.rsintegration.feature.experience.client.ResonantExperienceWandClient::accept);
        com.huanghuang.rsintegration.feature.experience.ExperienceFluids.registerClientExtensionInitializer(
                com.huanghuang.rsintegration.feature.experience.client.ExperienceFluidClient::initialize);
        com.huanghuang.rsintegration.feature.experience.ResonantExperienceWandItem.registerClientExtensionInitializer(
                com.huanghuang.rsintegration.feature.experience.client.ResonantExperienceWandClient::initialize);
        com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                com.huanghuang.rsintegration.network.sync.StorageSearchTextPacket.class,
                pkt -> com.huanghuang.rsintegration.network.sync.client.StorageSearchClientPacketHandler.apply(
                        pkt.containerId(), pkt.text()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void onClientSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            event.enqueueWork(RsMonitorNavigationClient::registerScreen);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MenuScreens.register(
                    (MenuType) RsiItems.RESONANCE_BACKPACK.get(),
                    ResonanceBackpackScreen::new);
        }
        // 超越维度 0.8 起终端改用页面系统，机器中心要注册成侧边栏页签。
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MachineHubPage.install();
        }
    }

    public static void register() {
        RsiCore.modBus().addListener(AetherworksClientSetup::onRegisterOverlays);
        RsiCore.modBus().addListener(DistantWorldsClientSetup::onRegisterOverlays);
        CraftProgressKeybind.register();
        PlanSmoothText.warmUp();
        com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen.registerNavigation();
        com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen.registerNavigation();
        com.huanghuang.rsintegration.crafting.client.MachineManagementScreen.registerNavigation();
        com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient.registerNavigation();
        com.huanghuang.rsintegration.crafting.progress.client.CraftProgressScreen.registerNavigation();
        com.huanghuang.rsintegration.machine.client.MachineHubRenderer.registerGridOverlay();
        com.huanghuang.rsintegration.machine.client.MachineEntryPolicy.registerFilter();
        com.huanghuang.rsintegration.network.machine.client.RSBindingSyncClientPacketHandler.register();
        com.huanghuang.rsintegration.network.machine.client.MachineFavoritesSyncClientPacketHandler.register();
        MachineStatusDeltaClientPacketHandler.register();
        com.huanghuang.rsintegration.network.sync.client.JeiNetworkInventoryClientPacketHandler.register();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                    com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridUpdatePacket.class,
                    com.huanghuang.rsintegration.feature.unifiedgrid.client.UnifiedGridClientPacketHandler::handle);
            com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                    com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskTooltipResponsePacket.class,
                    com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskTooltipClientPacketHandler::handle);
            com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem.registerTooltipViewProvider(
                    com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskTooltipClient::view);
            com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClientPacketHandler.register();
        }
        if (ModList.get().isLoaded(ModIds.APOTHEOSIS)) {
            com.huanghuang.rsintegration.mods.apotheosis.client.ApotheosisClientPacketHandler.register();
        }
        if (ModList.get().isLoaded(ModIds.EMI)) {
            EmiClientBridge.registerProvider();
            MinecraftForge.EVENT_BUS.addListener(EmiClientBridge::onClientTick);
            EmiStorageShortcuts.register();
            if (!ModList.get().isLoaded(ModIds.JEI)) {
                MinecraftForge.EVENT_BUS.register(EmiCustomCategories.class);
            }
        }
        MinecraftForge.EVENT_BUS.register(CraftProgressOverlay.class);
        MinecraftForge.EVENT_BUS.register(CraftFailureClientCommands.class);
        MinecraftForge.EVENT_BUS.register(DiskTooltipBackground.class);
        MinecraftForge.EVENT_BUS.register(EquipmentTooltipClient.class);
        MinecraftForge.EVENT_BUS.register(
                VillagerTradeLockClient.class);
        if (ModList.get().isLoaded(ModIds.ALEXS_MOBS)) {
            MinecraftForge.EVENT_BUS.register(TransmutationTableClient.class);
        }
        if (ModList.get().isLoaded(ModIds.RELICS)) {
            MinecraftForge.EVENT_BUS.register(RelicsRerollClient.class);
        }
        // 自动进食界面同时支持 RS Grid 与 BD 终端；监听器按类名判断，
        // 仅安装 BD 时也不会链接 RS 客户端类。
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            AutoEatClientEvents.registerPageControls();
            MinecraftForge.EVENT_BUS.register(
                    AutoEatClientEvents.class);
            MinecraftForge.EVENT_BUS.addListener(
                    AutoEatClientEvents::onScreenRender);
        }
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MinecraftForge.EVENT_BUS.register(
                    BeyondDimensionsMachineHubClient.class);
        }
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            if (ModList.get().isLoaded(ModIds.JEI)) {
                QuestRecipeRefreshState.bindRefresh(FtbQuestJeiRuntime::requestRefresh);
                MinecraftForge.EVENT_BUS.register(FtbQuestJeiRuntime.class);
            } else if (ModList.get().isLoaded(ModIds.EMI)) {
                QuestRecipeRefreshState.bindRefresh(EmiFtbQuestSupport::requestRefresh);
            }
        }
        com.huanghuang.rsintegration.feature.voidupgrade.RSVoidUpgradeItem.registerClientOpener(
                com.huanghuang.rsintegration.feature.voidupgrade.client.VoidUpgradeClient::open);
        if (ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) {
            com.huanghuang.rsintegration.network.packet.ClientPacketBridge.bind(
                    com.huanghuang.rsintegration.mods.distantworlds.LithumAltarStatusPacket.class,
                    pkt -> com.huanghuang.rsintegration.mods.distantworlds.client.LithumAltarClientPacketHandler.handle(
                            pkt.snapshot()));
        }
        com.huanghuang.rsintegration.machine.client.MachineHubPage.registerMonitorOpener(
                com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient::openBeyondDimensionsTerminal);
        com.huanghuang.rsintegration.crafting.plan.client.PlanResponseClientPacketHandler.registerPlanInterceptor(
                (plan, requestId) -> {
                    if (com.huanghuang.rsintegration.feature.goety.integration.BrewMaterialPlan.isTarget(plan.recipeId())) {
                        com.huanghuang.rsintegration.feature.goety.client.GoetyRsiClient.acceptPlan(plan, requestId);
                        return true;
                    }
                    return false;
                });
        if (ModList.get().isLoaded(ModIds.APOTHEOSIS)) {
            com.huanghuang.rsintegration.mods.apotheosis.client.ApotheosisLibraryClientEvents.registerClientHooks();
            MinecraftForge.EVENT_BUS.register(
                    com.huanghuang.rsintegration.mods.apotheosis.client.ApotheosisLibraryClientEvents.class);
        }
        if (ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) {
            com.huanghuang.rsintegration.mods.distantworlds.client.DistantWorldsClientSetup.initClient();
        }
        if (ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) {
            com.huanghuang.rsintegration.mods.ironsspellbooks.client.IronSpellBooksPreviewHooks.register();
        }
        if (ModList.get().isLoaded(ModIds.PMMO)) {
            com.huanghuang.rsintegration.mods.pmmo.client.PmmoPreviewHooks.register();
        }
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientLogin);
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientLogout);
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientTick);
    }

    private static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        FluidContainerClientCatalog.clear();
        UnifiedDiskVisibility.disconnect();
        RecipeAvailabilityClient.clear();
        JeiNetworkItemCache.INSTANCE.clear();
        JeiCraftingPlanContext.INSTANCE.clear();
        RecipeBrowserSlowCallDiagnostics.reset();
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RSSidePanelClient.clearOnLogout();
        }
        if (ModList.get().isLoaded(ModIds.EMI)) {
            EmiClientBridge.clearSession();
            EmiCustomCategories.clearSessionState();
        }
        ClientDiskData.clear();
    }
}
