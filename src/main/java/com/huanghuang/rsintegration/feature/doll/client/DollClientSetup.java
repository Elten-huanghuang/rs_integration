package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.DollFlight;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.feature.doll.DollTitles;
import com.huanghuang.rsintegration.feature.doll.DollVisionSync;
import com.huanghuang.rsintegration.feature.doll.GooseBook;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.huanghuang.rsintegration.feature.doll.mob.client.MobModelDollBlockEntityRenderer;
import com.huanghuang.rsintegration.feature.doll.mob.client.MobModelDollClient;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/** 彩蛋玩偶客户端渲染器、Tooltip 与可选 Curios 饰品联动注册入口（仅在客户端加载）。 */
@OnlyIn(Dist.CLIENT)
public final class DollClientSetup {

    private static final String CURIOS_CLIENT_CLASS =
            "com.huanghuang.rsintegration.feature.doll.client.DollCuriosClient";

    private DollClientSetup() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(DollClientSetup::onRegisterRenderers);
        modBus.addListener(DollClientSetup::onClientSetup);
        modBus.addListener(DollTooltipClient::registerFactory);
        modBus.addListener(MobModelDollClient::registerReloadListener);
        LovinClient.register();
        GooseClient.register();
        ClientPacketBridge.bind(GooseBook.class, GooseBookScreen::accept);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> GooseBookScreen.clear());
        MobModelDollItem.registerClientExtensionInitializer(MobModelDollClient::initialize);
        MinecraftForge.EVENT_BUS.register(DollTooltipClient.class);
        MinecraftForge.EVENT_BUS.register(DollFlightClient.class);
        MinecraftForge.EVENT_BUS.register(DollVisionClient.class);
        MinecraftForge.EVENT_BUS.register(DollTitleClient.class);
        ClientPacketBridge.bind(DollTitles.Update.class, DollTitleClient::accept);
        DollFlightSync.bindClient(DollFlightClient::accept);
        DollFlight.bindClientActiveFlightCheck(DollFlightClient::hasActiveFlight);
        DollVisionSync.bindClient(DollVisionClient::accept);
    }

    private static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(
                DollRegistry.DOLL_BLOCK_ENTITY.get(),
                DollBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(
                DollRegistry.MOB_MODEL_DOLL_BLOCK_ENTITY.get(),
                MobModelDollBlockEntityRenderer::new);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        if (!ModList.get().isLoaded(ModIds.CURIOS)) {
            return;
        }
        event.enqueueWork(() -> {
            try {
                Class<?> curiosClient = Class.forName(
                        CURIOS_CLIENT_CLASS, true, DollClientSetup.class.getClassLoader());
                curiosClient.getMethod("register").invoke(null);
            } catch (ReflectiveOperationException | LinkageError exception) {
                RsiCore.LOGGER.debug(
                        "[RSI-Doll] Curios 头部饰品渲染器注册跳过", exception);
            }
        });
    }
}
