package com.huanghuang.rsintegration.feature.doll.mob.client;

import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.common.MinecraftForge;

import java.util.function.Consumer;

/** Client-only indirection keeps renderer classes out of dedicated-server class loading. */
public final class MobModelDollClient {
    private static boolean logoutListenerRegistered;

    private MobModelDollClient() {}

    public static void registerReloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> MobModelDollRenderer.clearCache());
        if (!logoutListenerRegistered) {
            logoutListenerRegistered = true;
            MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> MobModelDollRenderer.clearCache());
        }
    }

    public static void initialize(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            private MobModelDollRenderer renderer;

            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer == null) renderer = new MobModelDollRenderer();
                return renderer;
            }
        });
    }
}
