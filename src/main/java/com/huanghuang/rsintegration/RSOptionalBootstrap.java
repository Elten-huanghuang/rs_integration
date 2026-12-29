package com.huanghuang.rsintegration;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;



import com.huanghuang.rsintegration.network.binding.AltarBinding;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.RSBindingHook;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBindingHandler;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockEntities;
import com.huanghuang.rsintegration.feature.resonance.magic.client.ResonantMagicBindingHintOverlay;
import com.huanghuang.rsintegration.feature.resonance.magic.client.ResonantMagicHud;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridActionPacket;
import com.huanghuang.rsintegration.feature.unifiedgrid.UnifiedGridMenuAccess;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskFactory;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskWrapper;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskItem;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageResolvers;
import com.huanghuang.rsintegration.feature.resonance.bridge.RSResonanceDiskAccess;
import com.huanghuang.rsintegration.feature.resonance.passive.PassiveEffectEngine;
import com.huanghuang.rsintegration.feature.rsdrag.RSDragQueue;
import com.huanghuang.rsintegration.feature.rsdrag.RSGridSwipePacket;
import com.huanghuang.rsintegration.feature.sidepanel.client.RSSidePanelClient;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelModule;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelNetworkHandler;
import com.huanghuang.rsintegration.client.input.RSIKeyBindings;
import com.huanghuang.rsintegration.feature.voidupgrade.RSVoidUpgradeItem;
import com.huanghuang.rsintegration.feature.voidupgrade.network.VoidUpgradeNetworkHandler;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import com.huanghuang.rsintegration.mods.rs.RSGridSearchCache;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationServer;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorPackets;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskFactory;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskRoot;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskEvents;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskTooltipPackets;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskTooltipClient;
import com.huanghuang.rsintegration.storage.disk.rs.RSInfiniteDiskTooltip;
import com.huanghuang.rsintegration.storage.disk.rs.InfiniteDiskItem;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.StorageType;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.common.MinecraftForge;

/** All code in this class is linked only after Forge confirms RS is present. */
public final class RSOptionalBootstrap {
    private RSOptionalBootstrap() {}

    public static Item createInfiniteWaterDisk() {
        return new InfiniteDiskItem(StorageType.FLUID, new ResourceLocation("minecraft", "water"));
    }

    public static Item createInfiniteLavaDisk() {
        return new InfiniteDiskItem(StorageType.FLUID, new ResourceLocation("minecraft", "lava"));
    }

    public static void registerItems(IEventBus modBus) {
        ModItems.registerOptionalUnifiedDisk(UnifiedDiskItem::new);
        ModItems.registerOptionalResonance(modBus,
                () -> ResonanceDiskItem.INSTANCE);
        ModItems.registerOptionalVoidUpgrade(modBus,
                RSVoidUpgradeItem::new);
    }

    public static void registerBlocks(IEventBus modBus) {
        ModBlocks.init(modBus);
        ResonantMagicBlockEntities.init(modBus);
        ModItems.registerOptionalMagicBlocks();
    }

    public static void registerBindings() {
        AltarBindingRegistry.registerHook(AltarBinding.RS_NETWORK, RSBindingHook.INSTANCE);
        com.huanghuang.rsintegration.network.binding.RSAltarBindingResolver.registerFallback();
        RsiCore.LOGGER.info("[RSI-Magic] 已注册 RS NetworkItem 共振方块绑定支持");
    }

    public static void registerUnifiedGridServerHandler() {
        UnifiedGridActionPacket.registerServerHandler((player, packet) -> {
            if (player.containerMenu instanceof GridContainerMenu menu && menu.containerId == packet.containerId()
                    && menu instanceof UnifiedGridMenuAccess access) {
                var session = access.rsi$unifiedSession();
                if (session != null) session.handle(packet);
            }
        });
    }

    /** 由 RS 接入层装配共鸣菜单的磁盘范围，通用网络解析不依赖具体功能包。 */
    public static void registerResonanceMenuAccess() {
        RSIntegrationNetwork.registerAuthenticatedMenuCheck(
                menu -> menu instanceof ResonanceBackpackContainer backpack && backpack.usesBackend("refinedstorage"),
                (menu, network) -> !(menu instanceof ResonanceBackpackContainer backpack)
                        || backpack.displaysDisk(RSResonanceDiskAccess.find(network)));
    }

    public static void registerCommon() {
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST,
                (ServerStoppingEvent event) -> OwnedPatternTasks.beginNormalStop(event.getServer()));
        // 正常关闭凭据必须在普通归墟管理器完成最终保存、解除挂载之后消费。
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (ServerStoppedEvent event) ->
                OwnedPatternTasks.finishNormalStop(event.getServer()));
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                int count = OwnedPatternTasks.pendingNotice(player);
                if (count > 0) CraftChatNotifier.sendWarn(player, "rsi.async.pattern.recovery_pending", count);
            }
        });
        MinecraftForge.EVENT_BUS.register(RSDragQueue.class);
        RSGridSwipePacket.register();
        CraftStorageEndpoints.registerRefinedStorageHooks();
        ResonantMagicBindingHandler.register();
        registerResonanceMenuAccess();
        com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorServer.registerMenuExtractor();
        RsMonitorPackets.register(com.huanghuang.rsintegration.network.packet.NetworkHandler.CHANNEL);
        MonitorOpenPacket.registerBackendOpener(
                StorageBackendDescriptors.REFINED_STORAGE.backendId(),
                RsMonitorNavigationServer::openForTask);
        VoidUpgradeNetworkHandler.register();
        UnifiedDiskTooltipPackets.register();
        com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager.registerItemHooks();
        com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskInventoryInitialization.registerHook();
        ResonanceStorageResolvers.register(player -> {
            INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
            return network == null ? null : RSResonanceDiskAccess.find(network);
        });
        API.instance().getStorageDiskRegistry().add(
                ResonanceDiskWrapper.FACTORY_ID, new ResonanceDiskFactory());
        API.instance().getStorageDiskRegistry().add(UnifiedDiskRoot.FACTORY_ID, new UnifiedDiskFactory());
        MinecraftForge.EVENT_BUS.register(UnifiedDiskEvents.class);
        MinecraftForge.EVENT_BUS.register(PassiveEffectEngine.class);
    }

    public static void registerClientKeyMappings() {
        RSSidePanelClient.registerKeyMappings();
        RSIKeyBindings.registerKeyMappings();
    }

    public static void registerClientEventSubscribers() {
        // 公开方法签名包含 RS 类型，必须在确认 RS 存在后手动注册。
        MinecraftForge.EVENT_BUS.register(RsMonitorNavigationClient.class);
        MinecraftForge.EVENT_BUS.register(UnifiedDiskTooltipClient.class);
        MinecraftForge.EVENT_BUS.register(RSInfiniteDiskTooltip.class);
        MinecraftForge.EVENT_BUS.register(
                RSGridSearchCache.class);
        MinecraftForge.EVENT_BUS.register(ResonantMagicBindingHintOverlay.class);
        MinecraftForge.EVENT_BUS.register(ResonantMagicHud.class);
    }

    public static void registerSidePanelCommon() {
        RSSidePanelModule.initCommon();
    }

    public static void registerSidePanelClient() {
        // 外层已限定物理客户端且 RS 存在；运行时配置决定是否接受输入。
        RSSidePanelClient.init();
    }

    public static void onPlayerChangedDimension(ServerPlayer player) {
        RSIntegrationNetwork.invalidateNetworkResolution(player.getUUID());
        boolean open = RSSidePanelNetworkHandler.hasListener(player.getUUID());
        // 同时释放已关闭侧栏的短期缓存，只有仍在查看的玩家才重新订阅。
        RSSidePanelNetworkHandler.unregisterListener(player.getUUID(), false);
        if (open) {
            RSSidePanelNetworkHandler.startRefresh(player, true);
        }
    }

    public static void clearServerState() {
        VoidUpgradeNetworkHandler.clearServerState();
        RSSidePanelNetworkHandler.clearServerState();
    }

}
