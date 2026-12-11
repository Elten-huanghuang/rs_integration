package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer;
import com.huanghuang.rsintegration.feature.restock.client.RestockToastRenderer.BannerStyle;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockRequestPacket;
import com.huanghuang.rsintegration.feature.villager.VillagerRestockResultPacket;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.MerchantScreenAccessor;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public final class VillagerRestockClient {
    private static VillagerRestockResultPacket last;
    private static long visibleUntil;
    private static boolean initialized;
    private static final Set<MerchantScreen> SELECTED_SCREENS = Collections.newSetFromMap(new WeakHashMap<>());

    private VillagerRestockClient() {}

    public static void init() {
        if (!initialized) {
            initialized = true;
            MinecraftForge.EVENT_BUS.register(VillagerRestockClient.class);
        }
    }

    public static void accept(VillagerRestockResultPacket result) {
        last = result;
        visibleUntil = System.currentTimeMillis() + 4500L;
        for (var missing : result.missing()) RestockToastRenderer.bookmarkIfMissing(missing.stack());
        RestockToastRenderer.playFeedbackSound(result.missing().isEmpty());
    }

    public static void markTradeSelected(MerchantScreen screen) { SELECTED_SCREENS.add(screen); }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof MerchantScreen screen)
                || event.getKeyCode() != GLFW.GLFW_KEY_SPACE || event.getModifiers() != 0
                || !SELECTED_SCREENS.contains(screen)) return;
        PacketRegistrar.sendToServer(new VillagerRestockRequestPacket(((MerchantScreenAccessor) screen).rsIntegration$getShopItem()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(ScreenEvent.Render.Post event) {
        if (last == null || System.currentTimeMillis() >= visibleUntil || !(event.getScreen() instanceof MerchantScreen)) return;
        var icons = last.missing().stream()
                .map(m -> new RestockToastRenderer.Icon(m.stack(), "-" + m.count())).toList();
        RestockToastRenderer.renderBanner(event.getGuiGraphics(), event.getScreen(), message(last),
                last.missing().isEmpty(), icons, BannerStyle.VILLAGER);
    }

    private static Component message(VillagerRestockResultPacket r) {
        return switch (r.status()) {
            case COMPLETE -> Component.translatable("rsi.villager.restock.complete", r.inventoryCount(), r.rsCount());
            case PARTIAL -> Component.translatable("rsi.villager.restock.partial");
            case NO_NETWORK -> Component.translatable("rsi.villager.restock.no_network");
            case NO_PERMISSION -> Component.translatable("rsi.villager.restock.no_permission");
            case INVALID -> Component.translatable("rsi.villager.restock.invalid");
        };
    }
}
