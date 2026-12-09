package com.huanghuang.rsintegration.client;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.client.recipe.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.client.recipe.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.client.recipe.FluidContainerClientCatalog;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressClientEvents;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressKeybind;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressOverlay;
import com.huanghuang.rsintegration.crafting.progress.client.CraftPacketClientHandlers;
import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalogSyncPacket;
import com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket;
import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestMissingBookmarkClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorMaterialsPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorScopePacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorClient;
import com.huanghuang.rsintegration.client.storage.DiskTooltipBackground;
import com.huanghuang.rsintegration.client.storage.EquipmentTooltipClient;
import com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackScreen;
import com.huanghuang.rsintegration.machine.client.MachineHubPage;
import com.huanghuang.rsintegration.mods.aetherworks.client.AetherworksClientSetup;
import com.huanghuang.rsintegration.mods.distantworlds.client.DistantWorldsClientSetup;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationClient;
import com.huanghuang.rsintegration.mods.tetra.client.TetraWorkbenchMaterialState;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.feature.ftbquests.client.FtbQuestJeiRuntime;
import com.huanghuang.rsintegration.crafting.progress.CraftFailureClientCommands;
import com.huanghuang.rsintegration.crafting.tree.RecipeBrowserSlowCallDiagnostics;
import com.huanghuang.rsintegration.machine.client.BeyondDimensionsMachineHubClient;
import com.huanghuang.rsintegration.feature.resonance.bridge.ClientDiskData;
import com.huanghuang.rsintegration.feature.relics.client.RelicsRerollClient;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.villager.tradelock.client.VillagerTradeLockClient;
import com.huanghuang.rsintegration.feature.transmutation.client.TransmutationTableClient;

/** Owns client-only listener references so the common mod class remains dedicated-server safe. */
@OnlyIn(Dist.CLIENT)
public final class ClientEventBootstrap {
    private ClientEventBootstrap() {}

    public static void registerClientSetup() {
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
        RSIntegrationMod.modBus().addListener(ClientEventBootstrap::onClientSetup);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void onClientSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            event.enqueueWork(RsMonitorNavigationClient::registerScreen);
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded("beyonddimensions")) {
            MenuScreens.register(
                    (MenuType) ModItems.RESONANCE_BACKPACK.get(),
                    ResonanceBackpackScreen::new);
        }
        // 超越维度 0.8 起终端改用页面系统，机器中心要注册成侧边栏页签。
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS)) {
            MachineHubPage.install();
        }
    }

    public static void register() {
        RSIntegrationMod.modBus().addListener(AetherworksClientSetup::onRegisterOverlays);
        RSIntegrationMod.modBus().addListener(DistantWorldsClientSetup::onRegisterOverlays);
        CraftProgressKeybind.register();
        MinecraftForge.EVENT_BUS.register(CraftProgressOverlay.class);
        MinecraftForge.EVENT_BUS.register(CraftFailureClientCommands.class);
        MinecraftForge.EVENT_BUS.register(DiskTooltipBackground.class);
        MinecraftForge.EVENT_BUS.register(EquipmentTooltipClient.class);
        MinecraftForge.EVENT_BUS.register(
                VillagerTradeLockClient.class);
        if (ModList.get().isLoaded("alexsmobs")) {
            MinecraftForge.EVENT_BUS.register(TransmutationTableClient.class);
        }
        if (ModList.get().isLoaded("relics")) {
            MinecraftForge.EVENT_BUS.register(RelicsRerollClient.class);
        }
        // The auto-eat UI supports both RS Grid and the BD terminal. The
        // listener uses class-name checks, so it remains safe in BD-only
        // installations where RS client classes are absent.
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)
                || ModList.get().isLoaded("beyonddimensions")) {
            MinecraftForge.EVENT_BUS.register(
                    AutoEatClientEvents.class);
            MinecraftForge.EVENT_BUS.addListener(
                    AutoEatClientEvents::onScreenRender);
        }
        if (ModList.get().isLoaded("beyonddimensions")) {
            MinecraftForge.EVENT_BUS.register(
                    BeyondDimensionsMachineHubClient.class);
        }
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            MinecraftForge.EVENT_BUS.register(
                    FtbQuestJeiRuntime.class);
        }
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientLogin);
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientLogout);
        MinecraftForge.EVENT_BUS.addListener(CraftProgressClientEvents::onClientTick);
        MinecraftForge.EVENT_BUS.addListener(ClientEventBootstrap::onClientLogout);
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
        ClientDiskData.clear();
    }
}
